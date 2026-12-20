package com.yg.comboreader.plugin.reader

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
import com.yg.comboreader.book.api.Book
import com.yg.comboreader.ui.api.ReaderProvider
import com.yg.comboreader.ui.api.ReaderRegistry
import org.koin.core.module.Module

/**
 * 阅读器插件：只往宿主的 [ReaderRegistry] 里塞一个 [ReaderProvider]。
 *
 * 它不知道主界面长什么样，主界面也只需要 `ReaderRegistry.pick(book)?.Reader(book) {}`。
 */
class ReaderPluginEntry : IPluginEntryClass {

    override val pluginModule: List<Module> = emptyList()

    private val reader = object : ReaderProvider {
        override val id: String = "reader"
        override val title: String = "阅读器"
        override val priority: Int = 100

        override fun accepts(book: Book): Boolean =
            book.format.lowercase() in setOf("epub", "txt")

        @Composable
        override fun Reader(book: Book, onExit: () -> Unit) {
            ReaderScreen(book = book, onExit = onExit)
        }
    }

    override fun onLoad(context: PluginContext) {
        ReaderRegistry.register(reader)
        android.util.Log.i("ReaderPlugin", "阅读器已注册")
    }

    override fun onUnload() {
        ReaderRegistry.unregister(reader.id)
        android.util.Log.i("ReaderPlugin", "阅读器已注销")
    }

    /** 插件详情页里预览用：阅读器本身要在「书内」打开，这里只放个说明。 */
    @Composable
    override fun Content() {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "阅读器",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "这个插件没有独立主页：在书架里点开一本书就能读。\n支持 epub 的章节与目录、txt 的自动切章，读到哪儿会回写到书架进度。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
