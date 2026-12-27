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
import com.yg.comboreader.book.api.BookContent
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

        // 有没有解析器决定能读哪些格式；装一个新的格式解析器插件，阅读器自动支持它。
        override fun accepts(book: Book): Boolean = BookContent.supports(book.format)

        @Composable
        override fun Reader(book: Book, onExit: () -> Unit, initialChapter: Int?) {
            ReaderScreen(book = book, onExit = onExit, initialChapter = initialChapter)
        }
    }

    override fun onLoad(context: PluginContext) {
        // 阅读页的 html / css / js 在插件自己的 APK 里，注册给宿主的 HTTP 服务去读
        ReaderPageAssets.install(context.pluginInfo.path)
        ReaderRegistry.register(reader)
        android.util.Log.i("ReaderPlugin", "阅读器已注册")
    }

    override fun onUnload() {
        ReaderRegistry.unregister(reader.id)
        ReaderTtsHub.peek()?.stop()
        ReaderPageAssets.uninstall()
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
                    text = "这个插件没有独立主页：在书架里点开一本书就能读。\n章节与正文来自格式解析插件，读到哪儿会回写到书架进度。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
