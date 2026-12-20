package com.yg.comboreader.plugin.qwentp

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

/**
 * 插件入口。
 *
 * onLoad 里做的唯一一件正事：把引擎注册进宿主的 [TtsEngineRegistry]。
 * 宿主对“有哪些引擎”一无所知，所以新增引擎永远不需要动宿主代码。
 */
class PluginEntryClass : IPluginEntryClass {

    override val pluginModule: List<Module> = emptyList()

    private var engine: QwenTpEngine? = null

    override fun onLoad(context: PluginContext) {
        val e = QwenTpEngine()
        engine = e
        TtsEngineRegistry.register(e)
        android.util.Log.i("QwenTp", "已注册引擎 ${e.id}")
    }

    override fun onUnload() {
        TtsEngineRegistry.unregister(QwenTpEngine.ID)
        engine = null
        android.util.Log.i("QwenTp", "已注销引擎 ${QwenTpEngine.ID}")
    }

    @Composable
    override fun Content() {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("千问 Token Plan")
            Text("引擎 id：${QwenTpEngine.ID}")
            Text("音色：龙嬛 / 陆风")
        }
    }
}