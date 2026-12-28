package com.yg.comboreader.plugin.update

import android.content.Context
import android.util.Log
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.sp
import com.combo.core.runtime.PluginManager
import com.yg.comboreader.ui.api.HostUiContext
import com.yg.comboreader.ui.api.PredictiveBackAlertDialog
import com.yg.comboreader.ui.api.SettingsPanelRequests
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

internal sealed interface StartupUpdateState {
    data object Idle : StartupUpdateState
    data object Checking : StartupUpdateState
    data object UpToDate : StartupUpdateState
    data object Dismissed : StartupUpdateState
    data class Failed(val message: String) : StartupUpdateState
    data class Available(
        val release: RemoteRelease,
        val hostUpdate: Boolean,
        val pluginUpdates: List<RemotePlugin>,
    ) : StartupUpdateState
}

/**
 * 每个进程启动后自动查一次 GitHub Release。
 *
 * 只检查「已安装插件有更高 versionCode」和「宿主 versionCode 更高」；未安装的插件
 * 不在这里提醒，留给「检查更新」面板里的安装入口。检查结果只存在内存里，
 * 用户点「稍后」后本次进程不再弹，下次冷启动还会再查。
 */
internal object StartupUpdateController {

    private const val TAG = "UpdateStartup"
    private val repository = UpdateRepository()
    private val started = AtomicBoolean(false)
    private val _state = MutableStateFlow<StartupUpdateState>(StartupUpdateState.Idle)
    val state: StateFlow<StartupUpdateState> = _state.asStateFlow()

    suspend fun checkOnce(context: Context) {
        if (!started.compareAndSet(false, true)) return
        _state.value = StartupUpdateState.Checking
        try {
            _state.value = withContext(Dispatchers.IO) {
                val release = repository.fetchLatestRelease()
                val installed = PluginManager.getAllInstallPlugins().associateBy { it.id }
                val currentHostCode = hostVersionCode(context)
                val hostUpdate = release.host?.let { it.versionCode > currentHostCode } == true
                val pluginUpdates = release.plugins.filter { remote ->
                    val local = installed[remote.id]
                    local != null && remote.versionCode > local.versionCode
                }
                if (hostUpdate || pluginUpdates.isNotEmpty()) {
                    StartupUpdateState.Available(
                        release = release,
                        hostUpdate = hostUpdate,
                        pluginUpdates = pluginUpdates,
                    )
                } else {
                    StartupUpdateState.UpToDate
                }
            }
        } catch (e: CancellationException) {
            // 界面还没画完就被销毁时允许下次进入前台再查；进程还在、只是重组则不受影响。
            started.set(false)
            _state.value = StartupUpdateState.Idle
            throw e
        } catch (t: Throwable) {
            // 启动后的自动检查失败就安静跳过，不打扰启动；面板里手动检查会给出完整错误。
            Log.w(TAG, "启动检查更新失败", t)
            _state.value = StartupUpdateState.Failed(t.message ?: "检查更新失败")
        }
    }

    fun dismiss() {
        if (_state.value is StartupUpdateState.Available) {
            _state.value = StartupUpdateState.Dismissed
        }
    }
}

@Composable
internal fun StartupUpdateOverlay(host: HostUiContext) {
    val context = host.appContext
    val state by StartupUpdateController.state.collectAsState()

    LaunchedEffect(Unit) {
        StartupUpdateController.checkOnce(context)
    }

    val available = state as? StartupUpdateState.Available ?: return
    val hostUpdate = available.hostUpdate
    val pluginUpdates = available.pluginUpdates
    val total = (if (hostUpdate) 1 else 0) + pluginUpdates.size
    val remoteHost = available.release.host
    val currentHostVersion = hostVersionName(context).ifBlank { "?" }
    val summary = buildString {
        if (hostUpdate && remoteHost != null) {
            append("宿主：v$currentHostVersion → v${remoteHost.versionName.ifBlank { "?" }}")
        }
        if (pluginUpdates.isNotEmpty()) {
            if (isNotEmpty()) append("\n")
            val names = pluginUpdates.take(3).joinToString("、") { plugin ->
                "${plugin.name} v${plugin.versionName.ifBlank { "?" }}"
            }
            append("插件：$names")
            if (pluginUpdates.size > 3) append(" 等 ${pluginUpdates.size} 个")
        }
        append("\n\n")
        if (pluginUpdates.isNotEmpty()) {
            append("只更新插件不会下载宿主大包。")
        }
        append("点「查看更新」选择要更新的项目。")
    }

    PredictiveBackAlertDialog(
        onDismissRequest = { StartupUpdateController.dismiss() },
        title = { Text("发现 $total 项更新") },
        text = {
            Text(
                text = summary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    StartupUpdateController.dismiss()
                    SettingsPanelRequests.open("update.panel")
                },
            ) { Text("查看更新") }
        },
        dismissButton = {
            TextButton(onClick = { StartupUpdateController.dismiss() }) { Text("稍后") }
        },
    )
}
