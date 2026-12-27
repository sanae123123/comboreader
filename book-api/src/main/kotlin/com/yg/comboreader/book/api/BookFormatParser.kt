package com.yg.comboreader.book.api

import android.content.Context
import java.io.File

/**
 * 一种书籍格式解析器。
 *
 * 一个解析器可以同时管多个格式（[formats]），比如内置解析器同时负责 epub 和 txt。
 * 新增格式只需要写一个实现并注册到 [BookFormatRegistry]，宿主、书架和阅读器都不用改。
 */
interface BookFormatParser {

    /** 唯一标识，注销时用 */
    val id: String

    val title: String get() = id

    /** 同一格式有多个解析器时，数值大的优先 */
    val priority: Int get() = 100

    /** 负责的扩展名，小写、不带点；一个解析器可以声明多个 */
    val formats: Set<String>

    fun accepts(format: String): Boolean = format.trim().lowercase() in formats

    /**
     * 导入时从文件里取书名 / 作者 / 封面；解析不了就返回 null，
     * 宿主会退回文件名。解析失败不应该打断导入流程。
     */
    suspend fun metadata(context: Context, file: File, format: String): BookMetadata? = null

    /** 章节表。解析失败返回空表，由界面提示。 */
    suspend fun chapters(context: Context, book: Book): List<Chapter>

    /** 某一章的纯文本正文（不打标签）。 */
    suspend fun load(context: Context, book: Book, chapter: Chapter): String = ""

    /**
     * 某一章的正文数据：可以直接塞进页面 `#yg-text` 的 HTML 片段，加上原书样式表。
     *
     * 阅读页的外壳（HTML / CSS / JS）是内嵌 HTTP 服务的静态文件，页面脚本再通过 JSON
     * 接口来取这里交出来的数据。解析器不再自己拼整页，也不关心 WebView 怎么落点。
     *
     * @param resourceUrl 图片 / 字体等资源转成可访问 URL 的回调；返回 null 时解析器自己内联。
     */
    suspend fun chapterContent(
        context: Context,
        book: Book,
        chapter: Chapter,
        resourceUrl: ((String) -> String)? = null,
    ): BookChapterContent = BookChapterContent()

    /** 读取 [chapterContent] 里交给 [resourceUrl] 的资源。 */
    suspend fun resource(context: Context, book: Book, path: String): BookResource? = null
}

/**
 * 一话的正文数据。
 *
 * @param html 可以直接放进 `#yg-text` 的正文片段（多文件章节已经按顺序拼好）
 * @param css 原书样式表，保持原顺序；由阅读页脚本插进 `<head>`
 */
data class BookChapterContent(
    val html: String = "",
    val css: List<String> = emptyList(),
)

/** 解析器能提供的书籍元信息。 */
data class BookMetadata(
    val title: String? = null,
    val author: String? = null,
    val coverBytes: ByteArray? = null,
)

/** 解析器从书里取出来的一份资源。 */
class BookResource(
    val bytes: ByteArray,
    val mimeType: String,
)
