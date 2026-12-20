package com.yg.comboreader.plugin.mainui

import androidx.compose.runtime.Composable
import com.combo.core.api.IPluginEntryClass
import com.combo.core.model.PluginContext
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