package com.yg.comboreader.plugin.debug

import android.app.Application
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.combo.core.api.IPluginEntryClass
import com.combo.core.model.PluginContext
import com.combo.core.runtime.PluginManager
import com.yg.comboreader.patch.api.PatchHost
import com.yg.comboreader.patch.api.PluginPatchRuntime
import com.yg.comboreader.ui.api.HostUiContext
import com.yg.comboreader.ui.api.PageScaffold
import com.yg.comboreader.ui.api.PageTopBar
import com.yg.comboreader.ui.api.SettingsPanelIconProvider
import com.yg.comboreader.ui.api.SettingsPanelIcons
import com.yg.comboreader.ui.api.SettingsPanelProvider
import com.yg.comboreader.ui.api.SettingsPanelRegistry
import org.koin.core.module.Module

private const val TARGET_PLUGIN_ID = "com.yg.comboreader.plugin.systemtts"

/**
 * 调试插件。
 *
 * 它同时测试两条运行时 mixin 路径：
 *  - 宿主 hook：PluginLifecycleManager.instantiatePlugin（需要重启后生效）；
 *  - 插件间 hook：system-tts.PluginEntryClass.onLoad（源插件优先级高于目标）。
 *
 * 默认停用；启用并加载后在设置首页注册「调试面板」。以后其他调试能力也往这个插件里加。
 */
class PluginEntryClass : IPluginEntryClass {

    override val pluginModule: List<Module> = emptyList()

    @Volatile
    private var mixinState: String = "未注册"

    private val panel = object : SettingsPanelProvider, SettingsPanelIconProvider {
        override val id: String = "debug.panel"
        override val title: String = "调试面板"
        override val subtitle: String = "运行时动态 mixin 测试与补丁状态"
        override val priority: Int = 100
        override val icon = SettingsPanelIcons.debug

        @Composable
        override fun Content(host: HostUiContext, onBack: () -> Unit) {
            DebugPanel(
                host = host,
                onBack = onBack,
                mixinState = mixinState,
            )
        }
    }

    override fun onLoad(context: PluginContext) {
        SettingsPanelRegistry.register(panel)
        mixinState = PatchHost.ensure(
            app = context.application,
            pluginId = context.pluginInfo.id,
            pluginVersion = context.pluginInfo.versionName,
            pluginVersionCode = context.pluginInfo.versionCode,
            pluginApkPath = context.pluginInfo.path,
        )
        Log.i(TAG, "调试插件已加载；宿主 mixin 状态: $mixinState")
    }

    override fun onUnload() {
        SettingsPanelRegistry.unregister(panel.id)
        Log.i(TAG, "调试插件已卸载")
    }

    @Composable
    override fun Content() {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("调试", fontWeight = FontWeight.SemiBold)
            Text(
                "运行时动态 mixin 测试插件。启用后，设置首页会出现「调试面板」。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    private companion object {
        const val TAG = "DebugPlugin"
    }
}

@Composable
private fun DebugPanel(
    host: HostUiContext,
    onBack: () -> Unit,
    mixinState: String,
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var refresh by remember { mutableIntStateOf(0) }

    val crossPatch = remember(refresh) { PluginPatchRuntime.patchOf(TARGET_PLUGIN_ID) }
    val targetRunning = remember(refresh) {
        runCatching { PluginManager.getAllPluginInstances().containsKey(TARGET_PLUGIN_ID) }
            .getOrDefault(false)
    }

    PageScaffold(
        state = listState,
        header = {
            PageTopBar(
                title = "调试面板",
                subtitle = "运行时动态 mixin 与补丁状态",
                onBack = onBack,
            )
        },
    ) { pad ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = pad,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "调试插件",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "宿主：${host.appContext.packageName}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "宿主 mixin 状态：$mixinState",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "宿主 hook：PluginLifecycleManager.instantiatePlugin",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "插件间 hook：调试 → system-tts.PluginEntryClass.onLoad",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "目标插件 system-tts：${if (targetRunning) "运行中" else "未运行"}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (crossPatch != null) {
                                "插件间补丁：已应用（源 ${crossPatch.sourcePluginIds.joinToString()}，${crossPatch.dexFile.name}）"
                            } else {
                                "插件间补丁：尚未应用（需要重启，并让调试插件先于 system-tts 加载）"
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { refresh++ }) { Text("刷新状态") }
                    OutlinedButton(
                        onClick = {
                            val app = context.applicationContext as? Application
                            if (app != null) {
                                PatchHost.relaunch(app)
                            }
                        },
                    ) { Text("立即重启应用") }
                }
            }
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Text(
                        text = "宿主 hook 需要重启应用后生效；插件间 hook 需要调试插件排在 system-tts 之前，所以首次启用也建议重启。logcat 搜索 DebugPluginMixin 可看到两条 hook 的输出。",
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(14.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
