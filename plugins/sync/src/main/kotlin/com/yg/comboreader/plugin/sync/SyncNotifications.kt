package com.yg.comboreader.plugin.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import com.combo.core.component.service.BasePluginService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/** 一次同步在通知栏里的状态；percent 只表示当前文件上传进度，null 时显示不确定进度条。 */
internal data class SyncNotificationState(
    val runId: Long,
    val text: String,
    val percent: Int? = null,
    val finished: Boolean = false,
    val failed: Boolean = false,
)

/**
 * 同步引擎和通知服务在同一个进程里，用这份内存状态对话。
 * 引擎只负责写状态，前台服务负责把它变成通知栏里的进度通知。
 */
internal object SyncNotificationHub {
    private val nextRunId = AtomicLong(0)
    private val _state = MutableStateFlow<SyncNotificationState?>(null)
    val state: StateFlow<SyncNotificationState?> = _state.asStateFlow()

    fun begin(text: String): Long {
        val runId = nextRunId.incrementAndGet()
        _state.value = SyncNotificationState(runId = runId, text = text)
        return runId
    }

    fun update(runId: Long, text: String, percent: Int? = null) {
        synchronized(this) {
            val current = _state.value ?: return
            if (current.runId != runId || current.finished) return
            if (current.text == text && current.percent == percent) return
            _state.value = current.copy(text = text, percent = percent)
        }
    }

    fun finish(runId: Long, text: String, failed: Boolean) {
        synchronized(this) {
            val current = _state.value ?: return
            if (current.runId != runId) return
            _state.value = current.copy(
                text = text,
                percent = null,
                finished = true,
                failed = failed,
            )
        }
    }

    fun clear() {
        _state.value = null
    }
}

/**
 * 同步进度前台服务（插件 Service，宿主里通过 HostPluginService 代理启动）。
 *
 * 它不做同步本身，只负责三件事：
 * - 在同步期间保持前台，切到后台 / 锁屏时进程不被冻结，大文件上传不会断在半路；
 * - 把当前步骤和上传百分比显示在通知栏；
 * - 同步结束后把进行中的进度通知换成可点击进入 App 的结果通知；
 *   只要这一轮有目标同步成功，就算成功，成功通知显示几秒后自动收起，失败通知留着等人点。
 */
class SyncService : BasePluginService() {

    companion object {
        const val INSTANCE_ID = "sync"
        private const val CHANNEL_ID = "book_sync_progress"
        private const val NOTIFICATION_ID = 4201
        private const val FINISHED_NOTIFICATION_MS = 2_500L
    }

    private var scope: CoroutineScope? = null
    private var foreground = false
    private var stopJob: Job? = null
    private var lastStartId = 0

    override fun onCreate() {
        super.onCreate()
        val app = proxyService?.applicationContext ?: return
        ensureChannel(app)
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = s
        s.launch {
            SyncNotificationHub.state.collect { state -> render(state) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val svc = proxyService ?: return Service.START_NOT_STICKY
        lastStartId = startId
        val state = SyncNotificationHub.state.value
        if (state == null) {
            svc.stopSelf()
            return Service.START_NOT_STICKY
        }
        // 先立刻把前台开起来，不等收集协程跑下一帧
        render(state)
        return Service.START_NOT_STICKY
    }

    private fun render(state: SyncNotificationState?) {
        val svc = proxyService ?: return
        val app = svc.applicationContext
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (state == null) {
            stopJob?.cancel()
            stopJob = null
            // 插件卸载 / 引擎清了状态：结果通知也别留在通知栏里
            runCatching { manager.cancel(NOTIFICATION_ID) }
            if (foreground) {
                runCatching { svc.stopForeground(Service.STOP_FOREGROUND_REMOVE) }
                foreground = false
            }
            svc.stopSelf()
            return
        }

        if (state.finished) {
            stopJob?.cancel()
            stopJob = null
            if (foreground) {
                // 把正在进行的进度通知留下来，改成可点击的结果通知
                runCatching { svc.stopForeground(Service.STOP_FOREGROUND_DETACH) }
                foreground = false
            }
            runCatching { manager.notify(NOTIFICATION_ID, buildNotification(app, state)) }
            scheduleStop(state.runId)
            return
        }

        stopJob?.cancel()
        stopJob = null
        val notification = buildNotification(app, state)
        if (!foreground) {
            val started = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    svc.startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                    )
                } else {
                    svc.startForeground(NOTIFICATION_ID, notification)
                }
            }.isSuccess
            if (started) {
                foreground = true
            } else {
                // 前台服务启动被系统拒绝（比如后台启动限制），至少把普通通知发出去
                runCatching { manager.notify(NOTIFICATION_ID, notification) }
            }
        } else {
            runCatching { manager.notify(NOTIFICATION_ID, notification) }
        }
    }

    private fun scheduleStop(runId: Long) {
        val svc = proxyService ?: return
        stopJob?.cancel()
        val startIdAtFinish = lastStartId
        val s = scope ?: return
        stopJob = s.launch {
            delay(2_500)
            val now = SyncNotificationHub.state.value
            if (now != null && now.runId == runId && now.finished) {
                // 同步成功的通知自动收起；失败的通知留着，点开能回到 App 看原因。
                // Android 8+ 用 setTimeoutAfter 让系统按时间清掉，不会和下一轮同步抢通知；
                // 更老的系统没有这个 API，才在这里主动 cancel。
                if (!now.failed && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                    val app = svc.applicationContext
                    val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    runCatching { manager?.cancel(NOTIFICATION_ID) }
                }
                // 用启动号停：期间如果有新的同步把服务又拉起来，旧启动号不会把它停掉
                svc.stopSelf(startIdAtFinish)
            }
        }
    }

    private fun ensureChannel(app: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "书架同步",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "同步书库时的进度和结果"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(app: Context, state: SyncNotificationState): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(app, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(app)
        }

        val title = if (state.finished) {
            if (state.failed) "同步失败" else "同步成功"
        } else {
            "书架同步"
        }

        builder
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(state.text)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(!state.finished)
            .setAutoCancel(state.finished)

        app.packageManager.getLaunchIntentForPackage(app.packageName)?.let { launch ->
            val pending = PendingIntent.getActivity(
                app,
                0,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setContentIntent(pending)
        }

        if (state.finished) {
            builder.setStyle(Notification.BigTextStyle().bigText(state.text))
            if (!state.failed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // 进程在自动收起前被杀掉时，系统也会按这个时间把成功通知收走
                builder.setTimeoutAfter(FINISHED_NOTIFICATION_MS)
            }
        } else {
            val percent = state.percent
            if (percent != null) {
                builder.setProgress(100, percent.coerceIn(0, 100), false)
            } else {
                builder.setProgress(0, 0, true)
            }
        }
        return builder.build()
    }

    override fun onDestroy() {
        stopJob?.cancel()
        stopJob = null
        scope?.cancel()
        scope = null
        if (foreground) {
            runCatching { proxyService?.stopForeground(Service.STOP_FOREGROUND_REMOVE) }
            foreground = false
        }
        super.onDestroy()
    }
}
