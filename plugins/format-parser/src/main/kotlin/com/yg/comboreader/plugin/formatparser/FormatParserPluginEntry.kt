package com.yg.comboreader.plugin.formatparser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.combo.core.api.IPluginEntryClass
import com.combo.core.model.PluginContext
import com.yg.comboreader.book.api.BookFormatRegistry
import org.koin.core.module.Module

/**
 * 格式解析插件：把自己的解析器注册进 [BookFormatRegistry]。
 *
 * 一个 [BookContent] 同时声明了 epub 和 txt 两个格式；以后要加新格式，
 * 单独写一个插件实现 BookFormatParser 并注册即可，宿主和阅读器都不用改。
 */
class FormatParserPluginEntry : IPluginEntryClass {

    override val pluginModule: List<Module> = emptyList()

    override fun onLoad(context: PluginContext) {
        BookFormatRegistry.register(BookContent)
        android.util.Log.i("FormatParser", "格式解析器已注册: ${BookContent.formats.joinToString()}")
    }

    override fun onUnload() {
        BookFormatRegistry.unregister(BookContent.id)
        android.util.Log.i("FormatParser", "格式解析器已注销")
    }

    @Composable
    override fun Content() {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "格式解析",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "这个插件没有独立主页：它为书架和阅读器提供格式解析。\n" +
                        "当前负责：${BookContent.formats.joinToString(" / ").uppercase()}。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
