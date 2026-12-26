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
     * 某一章的完整 HTML，直接喂给 WebView。
     *
     * @param resourceUrl 图片 / 字体 / 样式等资源转成可访问 URL 的回调；返回 null 时解析器自己内联。
     * @param anchorBottom true：停在这一章末尾（从下一章翻回来时用）。
     * @param startFraction 0..1：重进时停在这一章的哪个位置，<0 表示默认落点。
     */
    suspend fun chapterHtml(
        context: Context,
        book: Book,
        chapter: Chapter,
        style: ReaderStyle,
        resourceUrl: ((String) -> String)? = null,
        anchorBottom: Boolean = false,
        startFraction: Float = -1f,
    ): String

    /** 读取 [chapterHtml] 中交给 [resourceUrl] 的资源。 */
    suspend fun resource(context: Context, book: Book, path: String): BookResource? = null
}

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
