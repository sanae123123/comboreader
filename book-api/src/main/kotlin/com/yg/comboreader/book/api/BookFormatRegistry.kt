package com.yg.comboreader.book.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 格式解析器注册表。
 *
 * 和 ReaderRegistry / TtsEngineRegistry 同一个套路：运行时可变，装了解析器插件就多一种格式。
 * 宿主和界面都只认接口，不认任何具体格式。
 */
object BookFormatRegistry {

    private val parsers = LinkedHashMap<String, BookFormatParser>()

    private val _flow = MutableStateFlow<List<BookFormatParser>>(emptyList())
    val flow: StateFlow<List<BookFormatParser>> = _flow.asStateFlow()

    @Synchronized
    fun register(parser: BookFormatParser) {
        parsers[parser.id] = parser
        publish()
    }

    @Synchronized
    fun unregister(id: String) {
        parsers.remove(id)
        publish()
    }

    @Synchronized
    fun unregisterAll() {
        parsers.clear()
        publish()
    }

    @Synchronized
    fun snapshot(): List<BookFormatParser> = parsers.values.toList()

    /** 按格式挑一个能解析它的解析器，同一格式有多个时取优先级最高的。 */
    @Synchronized
    fun find(format: String): BookFormatParser? =
        parsers.values
            .filter { runCatching { it.accepts(format) }.getOrDefault(false) }
            .maxByOrNull { it.priority }

    fun supports(format: String): Boolean = find(format) != null

    /** 当前所有解析器支持的扩展名（小写）。 */
    fun supportedFormats(): Set<String> =
        snapshot().flatMap { parser -> parser.formats.map { it.trim().lowercase() } }.toSet()

    private fun publish() {
        _flow.value = parsers.values.sortedByDescending { it.priority }
    }
}
