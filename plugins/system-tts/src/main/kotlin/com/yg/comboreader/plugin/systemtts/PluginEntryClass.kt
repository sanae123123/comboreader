package com.yg.comboreader.plugin.systemtts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.combo.core.api.IPluginEntryClass
import com.combo.core.model.PluginContext
import com.yg.comboreader.tts.api.TtsEngineRegistry
import org.koin.core.module.Module

/** 系统 TTS 的插件入口 */
class PluginEntryClass : IPluginEntryClass {

    override val pluginModule: List<Module> = emptyList()

    private var engine: SystemTtsEngine? = null

    override fun onLoad(context: PluginContext) {
        val e = SystemTtsEngine()
        engine = e
        TtsEngineRegistry.register(e)
    }

    override fun onUnload() {
        TtsEngineRegistry.unregister(SystemTtsEngine.ID)
        engine = null
    }

    @Composable
    override fun Content() {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("系统 TTS")
            Text("引擎 id：${SystemTtsEngine.ID}")
        }
    }
}