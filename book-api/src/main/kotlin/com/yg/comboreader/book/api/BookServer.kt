package com.yg.comboreader.book.api

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 内嵌的阅读页服务。
 *
 * 为什么不让 WebView 直接吃 `loadDataWithBaseURL` 的字符串：那样每张图都得内联成 base64，
 * 一本 120MB 的画册式 epub 单章就能把内存顶爆，字体 / 相对路径 / 懒加载也都不好使。
 *
 * 这里起一个只监听 `127.0.0.1` 的 HTTP 服务，端口交给系统随机分配（bind 0），
 * WebView 像访问普通网站一样来取：
 *
 * - `/book/{id}/chapter/{index}?fs=17&lh=1.8&bg=..&fg=..`
 *   由 Kotlin 解析 zip 现场拼出来的正文 HTML
 * - `/book/{id}/res?p=<zip 内路径>`
 *   插图 / 字体 / 原书 css 原始字节，边读边给，不占内存
 *
 * 解析、路由、MIME 判断全在 Kotlin 这边，网页只管画。
 */
object BookServer {

    private const val LOOPBACK = "127.0.0.1"

    private var server: ReadingServer? = null
    private var port: Int = 0
    private val books = LinkedHashMap<String, Book>()

    /** 起服务（幂等），返回当前端口。 */
    @Synchronized
    fun ensureStarted(context: Context): Int {
        server?.let { if (it.isAlive) return port }
        val impl = ReadingServer(context.applicationContext)
        return runCatching {
            impl.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            server = impl
            port = impl.listeningPort
            port
        }.getOrElse {
            port = 0
            0
        }
    }

    /** 让服务器知道这本书的文件在哪。打开一本书就登记一次。 */
    @Synchronized
    fun register(book: Book) {
        books[book.id] = book
    }

    @Synchronized
    fun unregister(bookId: String) {
        books.remove(bookId)
    }

    @Synchronized
    fun stop() {
        runCatching { server?.stop() }
        server = null
        port = 0
        books.clear()
    }

    /** 阅读页地址。`v` 用来戳破 WebView 的缓存，换章 / 换主题都能立刻生效。 */
    fun pageUrl(book: Book, chapter: Chapter, style: ReaderStyle, port: Int): String {
        val q = buildString {
            append("fs=").append(style.fontSizeSp)
            append("&lh=").append(style.lineHeight)
            append("&bg=").append(style.background.trimStart('#'))
            append("&fg=").append(style.foreground.trimStart('#'))
            append("&ti=").append(if (style.textIndent) 1 else 0)
            append("&v=").append(System.currentTimeMillis())
        }
        return "http://$LOOPBACK:$port/book/${enc(book.id)}/chapter/${chapter.index}?$q"
    }

    /** 某一话的阅读地址。`v` 用来戳破 WebView 缓存，换话 / 换主题立刻生效。 */
    fun chapterUrl(
        book: Book,
        chapter: Chapter,
        style: ReaderStyle,
        port: Int,
        landAtBottom: Boolean = false,
        startFraction: Float = -1f,
    ): String {
        val q = buildString {
            append("fs=").append(style.fontSizeSp)
            append("&lh=").append(style.lineHeight)
            append("&bg=").append(style.background.trimStart('#'))
            append("&fg=").append(style.foreground.trimStart('#'))
            append("&ti=").append(if (style.textIndent) 1 else 0)
            append("&eb=").append(style.endBlankVh)
            append("&tb=").append(style.topBlankVh)
            if (landAtBottom) append("&lb=1")
            if (startFraction >= 0f) append("&pos=").append(startFraction)
            append("&v=").append(System.currentTimeMillis())
        }
        return "http://$LOOPBACK:$port/book/${enc(book.id)}/chapter/${chapter.index}?$q"
    }

    private fun resourceUrl(bookId: String, path: String): String =
        "http://$LOOPBACK:$port/book/${enc(bookId)}/res?p=${enc(path)}"

    private fun enc(raw: String): String = URLEncoder.encode(raw, "UTF-8")

    private fun dec(raw: String): String = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)

    // ---------- 真正的 HTTP 实现 ----------

    private class ReadingServer(private val appContext: Context) : NanoHTTPD(LOOPBACK, 0) {

        private val chapterCache = HashMap<String, List<Chapter>>()

        override fun serve(session: IHTTPSession): Response {
            val uri = session.uri.orEmpty()
            return runCatching { route(session, uri) }
                .getOrElse { e ->
                    plain(Response.Status.INTERNAL_ERROR, e.message ?: "内部错误")
                }
        }

        private fun route(session: IHTTPSession, uri: String): Response {
            // /book/{id}/chapter/{index}
            // /book/{id}/res?p=..
            val parts = uri.trim('/').split('/')
            if (parts.size < 3 || parts[0] != "book") return plain(Response.Status.NOT_FOUND, "not found")
            val bookId = dec(parts[1])
            val book = synchronized(BookServer) { books[bookId] }
                ?: return plain(Response.Status.NOT_FOUND, "book not registered")

            return when (parts[2]) {
                "chapter" -> chapterResponse(session, book, parts.getOrNull(3)?.toIntOrNull())
                "res" -> resourceResponse(book, session.parameters["p"]?.firstOrNull())
                else -> plain(Response.Status.NOT_FOUND, "not found")
            }
        }

        private fun chapterResponse(session: IHTTPSession, book: Book, index: Int?): Response {
            val file = File(book.filePath)
            if (!file.exists()) return plain(Response.Status.NOT_FOUND, "book file missing")
            val chapters = chaptersOf(book, file)
            val chapter = index?.let { chapters.getOrNull(it) }
                ?: return plain(Response.Status.NOT_FOUND, "chapter missing")

            val html = kotlinx.coroutines.runBlocking {
                BookContent.chapterHtml(
                    context = appContext,
                    book = book,
                    chapter = chapter,
                    style = styleOf(session),
                    resourceUrl = { path -> resourceUrl(book.id, path) },
                    anchorBottom = param(session, "lb") == "1",
                    startFraction = param(session, "pos")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: -1f,
                )
            }
            return htmlResponse(html)
        }

        private fun htmlResponse(html: String) =
            newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html).apply {
                addHeader("Cache-Control", "no-store")
            }

        private fun styleOf(session: IHTTPSession) = ReaderStyle(
            fontSizeSp = param(session, "fs")?.toIntOrNull() ?: 17,
            lineHeight = param(session, "lh")?.toFloatOrNull() ?: 1.8f,
            background = param(session, "bg")?.let { "#$it" } ?: "#FFFBFE",
            foreground = param(session, "fg")?.let { "#$it" } ?: "#1C1B1F",
            textIndent = param(session, "ti") != "0",
            endBlankVh = param(session, "eb")?.toIntOrNull()?.coerceIn(0, 200) ?: 70,
            topBlankVh = param(session, "tb")?.toIntOrNull()?.coerceIn(0, 200) ?: 75,
        )

        private fun resourceResponse(book: Book, rawPath: String?): Response {
            val path = rawPath?.let { dec(it) } ?: return plain(Response.Status.BAD_REQUEST, "p missing")
            val resource = kotlinx.coroutines.runBlocking { BookContent.resource(appContext, book, path) }
                ?: return plain(Response.Status.NOT_FOUND, "resource missing")
            return newFixedLengthResponse(
                Response.Status.OK,
                resource.mimeType,
                ByteArrayInputStream(resource.bytes),
                resource.bytes.size.toLong(),
            ).apply {
                addHeader("Cache-Control", "public, max-age=86400")
            }
        }

        private fun chaptersOf(book: Book, file: File): List<Chapter> {
            synchronized(chapterCache) { chapterCache[book.id] }?.let { return it }
            val list = kotlinx.coroutines.runBlocking { BookContent.chapters(appContext, book) }
            synchronized(chapterCache) { chapterCache[book.id] = list }
            return list
        }

        private fun param(session: IHTTPSession, key: String): String? =
            session.parameters[key]?.firstOrNull()

        private fun plain(status: Response.Status, text: String): Response =
            newFixedLengthResponse(status, "text/plain; charset=utf-8", text)
    }
}
