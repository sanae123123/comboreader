package com.yg.comboreader.plugin.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.combo.core.api.IPluginEntryClass
import com.combo.core.model.PluginContext
import com.yg.comboreader.ui.api.HostUiContext
import com.yg.comboreader.ui.api.SettingsPanelIconProvider
import com.yg.comboreader.ui.api.SettingsPanelIcons
import com.yg.comboreader.ui.api.SettingsPanelProvider
import com.yg.comboreader.ui.api.SettingsPanelRegistry
import com.yg.comboreader.ui.api.StartupOverlayProvider
import com.yg.comboreader.ui.api.StartupOverlayRegistry
import org.koin.core.module.Module

/**
 * 检查更新插件：在设置首页提供「检查更新」面板，从 GitHub 最新 Release 读取
 * plugin-updates.json，宿主和每个插件都按独立附件下载安装。
 */
class PluginEntryClass : IPluginEntryClass {

    override val pluginModule: List<Module> = emptyList()

    private var panel: SettingsPanelProvider? = null
    private var startupOverlay: StartupOverlayProvider? = null

    override fun onLoad(context: PluginContext) {
        val provider = object : SettingsPanelProvider, SettingsPanelIconProvider {
            override val id: String = "update.panel"
            override val title: String = "检查更新"
            override val subtitle: String = "GitHub Release · 宿主和插件分开更新，不用重下大包"
            override val priority: Int = 110
            override val icon = SettingsPanelIcons.update

            @Composable
            override fun Content(host: HostUiContext, onBack: () -> Unit) {
                UpdatePanel(host = host, onBack = onBack)
            }
        }
        panel = provider
        SettingsPanelRegistry.register(provider)

        val overlay = object : StartupOverlayProvider {
            override val id: String = "update.startup"
            override val priority: Int = 100

            @Composable
            override fun Overlay(host: HostUiContext) {
                StartupUpdateOverlay(host)
            }
        }
        startupOverlay = overlay
        StartupOverlayRegistry.register(overlay)
    }

    override fun onUnload() {
        startupOverlay?.let { StartupOverlayRegistry.unregister(it.id) }
        startupOverlay = null
        panel?.let { SettingsPanelRegistry.unregister(it.id) }
        panel = null
    }

    @Composable
    override fun Content() {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("检查更新")
            Text("在设置首页的「检查更新」里检查 GitHub Release；每个插件都是独立 APK，按需单独更新。")
        }
    }
}
