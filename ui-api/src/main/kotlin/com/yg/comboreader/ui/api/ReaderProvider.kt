package com.yg.comboreader.ui.api

import androidx.compose.runtime.Composable
import com.yg.comboreader.book.api.Book
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 阅读器契约。
 *
 * 主界面插件自己不画正文：它只拿着 [Book] 来问注册表要一个 [ReaderProvider]，
 * 然后把这块 Composable 摆进自己的叠层里。所以阅读器换实现（epub / txt / pdf / 漫画）
 * 只是换一个插件，主界面一行都不用改。
 *
 * 返回按钮由阅读器自己画（它要能收顶栏），退出的时机通过 [onExit] 交给调用方。
 */
interface ReaderProvider {

    /** 唯一标识，注销时用 */
    val id: String

    val title: String get() = id

    /** 同一本书有多个阅读器时，数值大的优先 */
    val priority: Int get() = 100

    /** 这本书能不能读。默认都能。 */
    fun accepts(book: Book): Boolean = true

    /**
     * @param initialChapter 从详情页的章节行点进来时，指定从哪一章开始（章节列表下标）。
     * 传 null 表示按 [Book.progress] 续读。
     *
     * 注意：这个 `@Composable` 接口方法不要带默认参数。Compose 编译器会给接口签名和
     * 实现类签名生成不同的 `$default` 参数，运行时直接 `AbstractMethodError`。
     */
    @Composable
    fun Reader(book: Book, onExit: () -> Unit, initialChapter: Int?)
}

/**
 * 阅读器注册表。和 ScreenRegistry / TtsEngineRegistry 一个套路：运行时可变，
 * 装什么阅读器插件就能读什么，卸载后主界面立刻提示「没有可用的阅读器」。
 */
object ReaderRegistry {

    private val readers = LinkedHashMap<String, ReaderProvider>()

    private val _flow = MutableStateFlow<List<ReaderProvider>>(emptyList())
    val flow: StateFlow<List<ReaderProvider>> = _flow.asStateFlow()

    @Synchronized
    fun register(reader: ReaderProvider) {
        readers[reader.id] = reader
        publish()
    }

    @Synchronized
    fun unregister(id: String) {
        readers.remove(id)
        publish()
    }

    @Synchronized
    fun unregisterAll() {
        readers.clear()
        publish()
    }

    @Synchronized
    fun snapshot(): List<ReaderProvider> = readers.values.toList()

    /** 给这本书挑一个能读的阅读器 */
    @Synchronized
    fun pick(book: Book): ReaderProvider? =
        readers.values.filter { runCatching { it.accepts(book) }.getOrDefault(false) }
            .maxByOrNull { it.priority }

    private fun publish() {
        _flow.value = readers.values.sortedByDescending { it.priority }
    }
}
