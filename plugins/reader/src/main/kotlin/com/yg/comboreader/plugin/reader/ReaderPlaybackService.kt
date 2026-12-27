package com.yg.comboreader.plugin.reader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import com.combo.core.component.service.BasePluginService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 朗读的前台播放服务（插件 Service，宿主里由 HostPluginService 代理）。
 *
 * 它不参与 TTS 合成，只把正在进行的朗读登记成系统媒体会话：
 * - 通知栏 / 锁屏 / 系统媒体控制里显示书名、话名和播放 / 暂停 / 停止；
 * - 耳机线控、蓝牙按键通过 MediaSession 回调到同一个 [ReaderTts]；
 * - 朗读时保持前台，切到后台 / 锁屏也能继续。
 *
 * 播放状态全部来自进程里共享的 [ReaderTts]（[ReaderTtsHub]），界面和本服务观察同一份
 * StateFlow，所以面板里的按钮和系统媒体控制不会各说各话。
 */
class ReaderPlaybackService : BasePluginService() {

    companion object {
        const val INSTANCE_ID = "reader-tts"
        private const val CHANNEL_ID = "reader_tts_playback"
        private const val NOTIFICATION_ID = 4101
        private const val ACTION_TOGGLE = "com.yg.comboreader.plugin.reader.tts.TOGGLE"
        private const val ACTION_STOP = "com.yg.comboreader.plugin.reader.tts.STOP"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: MediaSession? = null
    private var observeJob: Job? = null
    private var progressJob: Job? = null
    private var actionReceiver: BroadcastReceiver? = null
    private var tts: ReaderTts? = null
    private var foregroundStarted = false
    private var metadataNow: ReaderNowPlaying? = null
    private var metadataDurationMs = -1L

    override fun onCreate() {
        super.onCreate()
        val service = proxyService ?: return
        val app = service.applicationContext
        tts = ReaderTtsHub.get(app)
        createChannel(app)
        createSession(service, app)
        registerActions(service)
        observeJob = scope.launch {
            val engine = tts ?: return@launch
            combine(engine.nowPlaying, engine.speaking) { now, speaking -> now to speaking }
                .collect { (now, speaking) ->
                    if (now == null) {
                        shutdown(service, app)
                    } else {
                        updateSession(now, speaking, engine.sentenceProgress.value)
                        showNotification(service, app, now, speaking)
                    }
                }
        }
        // 每句话的播放进度单独更新媒体会话（进度条按当前这一句走），不重刷通知
        progressJob = scope.launch {
            val engine = tts ?: return@launch
            engine.sentenceProgress.collect { progress ->
                val now = engine.nowPlaying.value ?: return@collect
                updateSession(now, engine.speaking.value, progress)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val service = proxyService ?: return Service.START_NOT_STICKY
        val now = tts?.nowPlaying?.value
        if (now == null) {
            service.stopSelf()
            return Service.START_NOT_STICKY
        }
        // 先把前台开起来，不等观察协程的下一帧
        updateSession(now, tts?.speaking?.value == true, tts?.sentenceProgress?.value ?: ReaderSentenceProgress(0L, 0L))
        showNotification(service, service.applicationContext, now, tts?.speaking?.value == true)
        return Service.START_NOT_STICKY
    }

    override fun onDestroy() {
        observeJob?.cancel()
        progressJob?.cancel()
        scope.cancel()
        actionReceiver?.let { receiver ->
            runCatching { proxyService?.unregisterReceiver(receiver) }
        }
        actionReceiver = null
        if (foregroundStarted) {
            runCatching { proxyService?.stopForeground(Service.STOP_FOREGROUND_REMOVE) }
            foregroundStarted = false
        }
        session?.let { session ->
            session.isActive = false
            runCatching { session.release() }
        }
        session = null
        tts = null
        super.onDestroy()
    }

    private fun createChannel(app: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "朗读播放",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "朗读时的媒体播放控制"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun createSession(service: Service, app: Context) {
        val mediaSession = MediaSession(service, "ReaderTts")
        mediaSession.setCallback(
            object : MediaSession.Callback() {
                override fun onPlay() {
                    tts?.resume()
                }

                override fun onPause() {
                    tts?.pause()
                }

                override fun onStop() {
                    tts?.stop()
                }
            },
        )
        app.packageManager.getLaunchIntentForPackage(app.packageName)?.let { launch ->
            val pending = PendingIntent.getActivity(
                app,
                0,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            mediaSession.setSessionActivity(pending)
        }
        session = mediaSession
    }

    private fun updateSession(now: ReaderNowPlaying, speaking: Boolean, progress: ReaderSentenceProgress) {
        val mediaSession = session ?: return
        if (metadataNow != now || metadataDurationMs != progress.durationMs) {
            val builder = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, now.bookTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, now.chapterTitle)
            if (progress.durationMs > 0) {
                builder.putLong(MediaMetadata.METADATA_KEY_DURATION, progress.durationMs)
            }
            mediaSession.setMetadata(builder.build())
            metadataNow = now
            metadataDurationMs = progress.durationMs
        }
        val position = if (progress.durationMs > 0) {
            progress.positionMs.coerceIn(0L, progress.durationMs)
        } else {
            0L
        }
        val state = if (speaking) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        mediaSession.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or
                        PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_STOP,
                )
                .setState(state, position, if (speaking) 1f else 0f)
                .build(),
        )
        mediaSession.isActive = true
    }

    private fun showNotification(
        service: Service,
        app: Context,
        now: ReaderNowPlaying,
        speaking: Boolean,
    ) {
        val notification = buildNotification(service, app, now, speaking)
        if (!foregroundStarted) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                service.startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
            } else {
                service.startForeground(NOTIFICATION_ID, notification)
            }
            foregroundStarted = true
        } else {
            (app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                ?.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(
        service: Service,
        app: Context,
        now: ReaderNowPlaying,
        speaking: Boolean,
    ): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(app, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(app)
        }

        val toggleIcon = if (speaking) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val style = Notification.MediaStyle().setShowActionsInCompactView(0)
        session?.sessionToken?.let { style.setMediaSession(it) }

        builder
            .setSmallIcon(smallIcon(service))
            .setContentTitle(now.bookTitle)
            .setContentText("${now.chapterTitle} · 朗读")
            .setStyle(style)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(speaking)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(app, toggleIcon),
                    if (speaking) "暂停" else "播放",
                    actionIntent(app, ACTION_TOGGLE, 1),
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(app, android.R.drawable.ic_menu_close_clear_cancel),
                    "停止",
                    actionIntent(app, ACTION_STOP, 2),
                ).build(),
            )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        app.packageManager.getLaunchIntentForPackage(app.packageName)?.let { launch ->
            builder.setContentIntent(
                PendingIntent.getActivity(
                    app,
                    0,
                    launch,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        return builder.build()
    }

    private fun actionIntent(app: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(action).setPackage(app.packageName)
        return PendingIntent.getBroadcast(
            app,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun registerActions(service: Service) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    ACTION_TOGGLE -> {
                        val engine = tts ?: return
                        if (engine.speaking.value) engine.pause() else engine.resume()
                    }

                    ACTION_STOP -> tts?.stop()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_TOGGLE)
            addAction(ACTION_STOP)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            service.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            service.registerReceiver(receiver, filter)
        }
        actionReceiver = receiver
    }

    /** 通知小图标用位图，避免 SystemUI 去宿主资源表里找不到插件的资源 id。 */
    private fun smallIcon(service: Service): Icon {
        val drawable = service.getDrawable(R.drawable.ic_stat_tts)
        if (drawable != null) {
            val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: 48
            val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: 48
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, width, height)
            drawable.draw(canvas)
            return Icon.createWithBitmap(bitmap)
        }
        return Icon.createWithResource(service, android.R.drawable.ic_media_play)
    }

    private fun shutdown(service: Service, app: Context) {
        if (foregroundStarted) {
            service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        (app.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
            ?.cancel(NOTIFICATION_ID)
        session?.isActive = false
        service.stopSelf()
    }
}
