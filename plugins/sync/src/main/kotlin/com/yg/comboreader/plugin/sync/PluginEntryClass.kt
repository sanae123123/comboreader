package com.yg.comboreader.plugin.sync

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.combo.core.api.IPluginEntryClass
import com.combo.core.model.PluginContext
import com.combo.core.utils.startPluginService
import com.yg.comboreader.ui.api.HostUiContext
import com.yg.comboreader.ui.api.ShelfSyncProvider
import com.yg.comboreader.ui.api.ShelfSyncRegistry
import com.yg.comboreader.ui.api.SettingsPanelIconProvider
import com.yg.comboreader.ui.api.SettingsPanelIcons
import com.yg.comboreader.ui.api.SettingsPanelProvider
import com.yg.comboreader.ui.api.SettingsPanelRegistry
import org.koin.core.module.Module

/**
 * 书架同步插件：提供「书架同步」设置面板，通过 WebDAV / FTP / SFTP 在多个备份目标之间同步书库。
 * 启动时如果已经配置过且打开了自动同步，会在后台跑一次；设置面板里也能手动同步。
 */
class PluginEntryClass : IPluginEntryClass {

    override val pluginModule: List<Module> = emptyList()

    private var engine: SyncEngine? = null
    private var panel: SettingsPanelProvider? = null
    private var shelfSync: ShelfSyncProvider? = null

    override fun onLoad(context: PluginContext) {
        val app = context.application
        val e = SyncEngine(app)
        engine = e
        e.onSyncStart = {
            app.startPluginService(SyncService::class.java, instanceId = SyncService.INSTANCE_ID)
        }
        val provider = object : SettingsPanelProvider, SettingsPanelIconProvider {
            override val id: String = "sync.panel"
            override val title: String = "书架同步"
            override val subtitle: String = "WebDAV / FTP / SFTP 跨设备同步书籍、进度、收藏、阅读设置和朗读断点"
            override val priority: Int = 90
            override val icon = SettingsPanelIcons.sync

            @Composable
            override fun Content(host: HostUiContext, onBack: () -> Unit) {
                SyncPanel(host = host, engine = e, onBack = onBack)
            }
        }
        panel = provider
        SettingsPanelRegistry.register(provider)

        val sync = object : ShelfSyncProvider {
            override val id: String = "sync.shelf"
            override val priority: Int = 100
            override val isConfigured: Boolean
                get() = SyncConfigStore.load(app).isConfigured
            override val settingsPanelId: String = "sync.panel"
            override fun syncNow() = e.syncNow()
        }
        shelfSync = sync
        ShelfSyncRegistry.register(sync)

        val config = SyncConfigStore.load(app)
        if (config.autoSync && config.isConfigured) e.syncNow()
    }

    override fun onUnload() {
        shelfSync?.let { ShelfSyncRegistry.unregister(it.id) }
        shelfSync = null
        panel?.let { SettingsPanelRegistry.unregister(it.id) }
        panel = null
        engine?.close()
        engine = null
        SyncNotificationHub.clear()
    }

    @Composable
    override fun Content() {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("书架同步")
            Text("通过 WebDAV / FTP / SFTP 跨设备同步书籍、封面、阅读进度、收藏、阅读设置和朗读断点；配置在设置首页的「书架同步」里。")
        }
    }
}
