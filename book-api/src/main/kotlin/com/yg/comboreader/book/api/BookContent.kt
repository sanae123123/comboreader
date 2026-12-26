package com.yg.comboreader.book.api

import android.content.Context
import java.io.File

/**
 * 一本书的一章。`href` 只有 epub 才有（zip 里的路径），txt 用 [offset] 定位。
 */
data class Chapter(
    val index: Int,
    val title: String,
    val href: String? = null,
    /** 这一话实际覆盖的 zip 内文件（目录一跳常常跨好几页，中间夹着插图页） */
    val hrefs: List<String> = emptyList(),
    val offset: Int = 0,
    val length: Int = 0,
    /** 目录层级：0 = 卷，1 = 话，2 = 更细的节 */
    val depth: Int = 0,
    /** 正文字数，目录里当参考用 */
    val chars: Int = 0,
)

/**
 * 正文读取门面。宿主自己不认识 epub / txt / 未来的任何格式。
 *
 * 真正的解析在格式解析插件里，通过 [BookFormatRegistry] 按文件格式查找并转发；
 * 没装对应解析器时返回空结果，界面按「没有章节」处理。
 */
object BookContent {

    fun supports(format: String): Boolean = BookFormatRegistry.supports(format)

    /** 导入时取书名 / 作者 / 封面。 */
    suspend fun metadata(context: Context, file: File, format: String): BookMetadata? =
        BookFormatRegistry.find(format)?.metadata(context, file, format)

    /** 章节表。 */
    suspend fun chapters(context: Context, book: Book): List<Chapter> =
        BookFormatRegistry.find(book.format)?.chapters(context, book) ?: emptyList()

    /** 取某一章的正文，纯文本。 */
    suspend fun load(context: Context, book: Book, chapter: Chapter): String =
        BookFormatRegistry.find(book.format)?.load(context, book, chapter) ?: ""

    /** 取某一章的完整 HTML，直接喂给 WebView。 */
    suspend fun chapterHtml(
        context: Context,
        book: Book,
        chapter: Chapter,
        style: ReaderStyle = ReaderStyle(),
        resourceUrl: ((String) -> String)? = null,
        anchorBottom: Boolean = false,
        startFraction: Float = -1f,
    ): String = BookFormatRegistry.find(book.format)?.chapterHtml(
        context = context,
        book = book,
        chapter = chapter,
        style = style,
        resourceUrl = resourceUrl,
        anchorBottom = anchorBottom,
        startFraction = startFraction,
    ) ?: ""

    /** 读取正文 HTML 里交给资源回调的那个路径。 */
    suspend fun resource(context: Context, book: Book, path: String): BookResource? =
        BookFormatRegistry.find(book.format)?.resource(context, book, path)
}
