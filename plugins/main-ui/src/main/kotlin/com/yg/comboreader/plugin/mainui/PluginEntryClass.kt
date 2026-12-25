package com.yg.comboreader.plugin.mainui

import androidx.compose.runtime.Composable
import com.combo.core.api.IPluginEntryClass
import com.combo.core.model.PluginContext
import com.yg.comboreader.patch.api.PatchHost
import com.yg.comboreader.ui.api.HostUiContext
import com.yg.comboreader.ui.api.ScreenProvider
import com.yg.comboreader.ui.api.ScreenRegistry
import org.koin.core.module.Module

/** 主界面插件：把整块界面注册进宿主的 ScreenRegistry */
class PluginEntryClass : IPluginEntryClass {

    override val pluginModule: List<Module> = emptyList()

    private var hostApp: android.app.Application? = null

    private val screen = object : ScreenProvider {
        override val id: String = "main-ui"
        override val priority: Int = 100
        override val title: String = "主界面"

        @Composable
        override fun Screen(host: HostUiContext) {
            MainScreen()
        }
    }

    override fun onLoad(context: PluginContext) {
        hostApp = context.application
        ScreenRegistry.register(screen)
        android.util.Log.i("MainUi", "主界面已注册")
        // 插件的运行时 mixin：宿主检查版本/内容是否已经注册并生效，
        // 没有或不匹配就复制到 files/mixins，下次启动由 RuntimeMixinEngine 应用。
        val mixinState = PatchHost.ensure(
            app = context.application,
            pluginId = context.pluginInfo.id,
            pluginVersion = context.pluginInfo.versionName,
            pluginVersionCode = context.pluginInfo.versionCode,
            pluginApkPath = context.pluginInfo.path,
        )
        android.util.Log.i("MainUi", "插件 mixin 状态: $mixinState")
    }

    override fun onUnload() {
        ScreenRegistry.unregister(screen.id)
        hostApp = null
        android.util.Log.i("MainUi", "主界面已注销")
    }

    @Composable
    override fun Content() {
        MainScreen()
    }
}
