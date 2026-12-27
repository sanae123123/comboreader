package com.yg.comboreader.book.api

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/**
 * 内嵌的阅读页服务。
 *
 * 为什么不让 WebView 直接吃 `loadDataWithBaseURL` 的字符串：那样每张图都得内联成 base64，
 * 一本 120MB 的画册式 epub 单章就能把内存顶爆，字体 / 相对路径 / 懒加载也都不好使。
 *
 * 这里起一个只监听 `127.0.0.1` 的 HTTP 服务，端口交给系统随机分配（bind 0），
 * WebView 像访问普通网站一样来取：
 *
 * - `/reader/index.html`、`/reader/reader.css`、`/reader/reader.js`
 *   阅读页的静态外壳，文件在阅读器插件的 `assets/reader/` 里；插件 onLoad 时把读取器
 *   注册给这里（[registerPageAssets]），宿主不占这份资源
 * - `/book/{id}/chapter/{index}?fs=17&lh=1.8&bg=..&fg=..`
 *   同一份静态 HTML，地址里的查询参数带着阅读设置和落点，脚本自己读
 * - `/book/{id}/chapter/{index}/data?...`
 *   这一话的 JSON：正文 HTML 片段、原书样式表、阅读设置、留白、落点和章节位置
 * - `/book/{id}/res?p=<zip 内路径>`
 *   插图 / 字体 / 原书 css 原始字节，边读边给，不占内存
 *
 * 解析、路由、MIME 判断在 Kotlin 这边；排版由页面脚本渲染，页面只拿数据和样式。
 */
object BookServer {

    private const val LOOPBACK = "127.0.0.1"

    /** 只接受系统内置的三个通用字体族，别把任意字符串塞进 <style>。 */
    private val READER_FONT_FAMILIES = setOf("sans-serif", "serif", "monospace")

    private var server: ReadingServer? = null
    private var port: Int = 0
    private val books = LinkedHashMap<String, Book>()

    /**
     * 阅读页静态文件的读取器：文件名（index.html 等）→ 内容，没有这个文件就返回 null。
     * 由阅读器插件从自己的 APK 里读，插件卸载时注销。
     */
    fun interface PageAssets {
        fun read(name: String): ByteArray?
    }

    @Volatile
    private var pageAssets: PageAssets? = null

    /** 插件 onLoad 时注册自己的阅读页静态资源。 */
    @Synchronized
    fun registerPageAssets(assets: PageAssets) {
        pageAssets = assets
    }

    /** 只注销自己注册的那一份，避免误清掉后来者的资源。 */
    @Synchronized
    fun unregisterPageAssets(assets: PageAssets) {
        if (pageAssets === assets) pageAssets = null
    }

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
            append("&ff=").append(enc(style.fontFamily))
            append("&ph=").append(style.horizontalPadding)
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
            append("&ff=").append(enc(style.fontFamily))
            append("&ph=").append(style.horizontalPadding)
            append("&ti=").append(if (style.textIndent) 1 else 0)
            append("&eb=").append(style.endBlankVh)
            append("&tb=").append(style.topBlankVh)
            append("&ink=").append(if (style.textColoring) 1 else 0)
            if (style.textColoring) {
                append("&ic=").append(style.textColoringColor.trimStart('#'))
            }
            append("&qk=").append(if (style.textQuoteColoring) 1 else 0)
            if (style.textQuoteColoring) {
                append("&qc=").append(style.textQuoteColoringColor.trimStart('#'))
            }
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
            // /book/{id}/chapter/{index}/data
            // /book/{id}/res?p=..
            // /reader/index.html 等静态文件
            val parts = uri.trim('/').split('/')
            if (parts.firstOrNull() == "reader") {
                return staticResponse(parts.drop(1).joinToString("/"))
            }
            if (parts.size < 3 || parts[0] != "book") return plain(Response.Status.NOT_FOUND, "not found")
            val bookId = dec(parts[1])
            val book = synchronized(BookServer) { books[bookId] }
                ?: return plain(Response.Status.NOT_FOUND, "book not registered")

            return when (parts[2]) {
                "chapter" -> {
                    val index = parts.getOrNull(3)?.toIntOrNull()
                    if (parts.getOrNull(4) == "data") {
                        chapterDataResponse(session, book, index)
                    } else {
                        chapterPageResponse(book, index)
                    }
                }
                "res" -> resourceResponse(book, session.parameters["p"]?.firstOrNull())
                else -> plain(Response.Status.NOT_FOUND, "not found")
            }
        }

        /** 章节地址只交静态外壳；正文由脚本再取 `/data`，页面脚本和样式都在 assets 里。 */
        private fun chapterPageResponse(book: Book, index: Int?): Response {
            val file = File(book.filePath)
            if (!file.exists()) return plain(Response.Status.NOT_FOUND, "book file missing")
            val chapters = chaptersOf(book, file)
            if (index == null || chapters.getOrNull(index) == null) {
                return plain(Response.Status.NOT_FOUND, "chapter missing")
            }
            val bytes = pageAsset("index.html") ?: return plain(Response.Status.NOT_FOUND, "reader page missing")
            return newFixedLengthResponse(
                Response.Status.OK,
                "text/html; charset=utf-8",
                ByteArrayInputStream(bytes),
                bytes.size.toLong(),
            ).apply {
                addHeader("Cache-Control", "no-store")
            }
        }

        /** 这一话的数据接口：正文片段、原书 CSS、阅读设置、留白和落点，全是 JSON。 */
        private fun chapterDataResponse(session: IHTTPSession, book: Book, index: Int?): Response {
            val file = File(book.filePath)
            if (!file.exists()) return plain(Response.Status.NOT_FOUND, "book file missing")
            val chapters = chaptersOf(book, file)
            val chapter = index?.let { chapters.getOrNull(it) }
                ?: return plain(Response.Status.NOT_FOUND, "chapter missing")
            val style = styleOf(session)
            val content = kotlinx.coroutines.runBlocking {
                BookContent.chapterContent(
                    context = appContext,
                    book = book,
                    chapter = chapter,
                    resourceUrl = { path -> resourceUrl(book.id, path) },
                )
            }
            val startFraction = param(session, "pos")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: -1f
            val payload = JSONObject().apply {
                put("html", content.html)
                put("css", JSONArray(content.css))
                put(
                    "style",
                    JSONObject().apply {
                        put("fontSizePx", style.fontSizeSp)
                        put("lineHeight", style.lineHeight.toDouble())
                        put("fontFamily", style.fontFamily)
                        put("backgroundColor", style.background)
                        put("color", style.foreground)
                        put("textIndent", style.textIndent)
                        put("paddingH", style.horizontalPadding)
                    },
                )
                put("topBlankVh", style.topBlankVh)
                put("endBlankVh", style.endBlankVh)
                put("chapterIndex", chapter.index)
                put("chapterCount", chapters.size)
                put("anchorBottom", param(session, "lb") == "1")
                put("startFraction", startFraction.toDouble())
            }
            // 用字节流返回：正文里全是中文，别让按字符数算长度的重载把 JSON 截断
            val bytes = payload.toString().toByteArray(Charsets.UTF_8)
            return newFixedLengthResponse(
                Response.Status.OK,
                "application/json; charset=utf-8",
                ByteArrayInputStream(bytes),
                bytes.size.toLong(),
            ).apply {
                addHeader("Cache-Control", "no-store")
            }
        }

        /** 阅读器插件提供的静态文件；只认文件名，不让 `..` 之类的东西溜出去。 */
        private fun staticResponse(relative: String): Response {
            if (relative.isEmpty() || relative.contains("..") || relative.count { it == '/' } > 1) {
                return plain(Response.Status.NOT_FOUND, "not found")
            }
            val bytes = pageAsset(relative) ?: return plain(Response.Status.NOT_FOUND, "not found")
            val mime = when (relative.substringAfterLast('.', "").lowercase()) {
                "html" -> "text/html; charset=utf-8"
                "css" -> "text/css; charset=utf-8"
                "js" -> "application/javascript; charset=utf-8"
                "svg" -> "image/svg+xml"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "woff" -> "font/woff"
                "woff2" -> "font/woff2"
                "ttf" -> "font/ttf"
                "otf" -> "font/otf"
                else -> "application/octet-stream"
            }
            return newFixedLengthResponse(
                Response.Status.OK,
                mime,
                ByteArrayInputStream(bytes),
                bytes.size.toLong(),
            ).apply {
                // 脚本和样式跟着宿主 APK 走：换了包内容就变，别让 WebView 缓存吃旧文件
                addHeader("Cache-Control", "no-cache")
            }
        }

        /** 静态文件由阅读器插件提供；插件没加载 / 没注册资源时这里就是空。 */
        private fun pageAsset(name: String): ByteArray? = pageAssets?.read(name)

        private fun styleOf(session: IHTTPSession) = ReaderStyle(
            fontSizeSp = param(session, "fs")?.toIntOrNull() ?: 17,
            lineHeight = param(session, "lh")?.toFloatOrNull() ?: 1.8f,
            background = param(session, "bg")?.let { "#$it" } ?: "#FFFBFE",
            foreground = param(session, "fg")?.let { "#$it" } ?: "#1C1B1F",
            fontFamily = param(session, "ff")?.takeIf { it in READER_FONT_FAMILIES } ?: "sans-serif",
            horizontalPadding = param(session, "ph")?.toIntOrNull()?.coerceIn(0, 1000) ?: 18,
            textIndent = param(session, "ti") != "0",
            endBlankVh = param(session, "eb")?.toIntOrNull()?.coerceIn(0, 200) ?: 70,
            topBlankVh = param(session, "tb")?.toIntOrNull()?.coerceIn(0, 200) ?: 75,
            textColoring = param(session, "ink") == "1",
            textColoringColor = param(session, "ic")
                ?.takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }
                ?.let { "#$it" }
                .orEmpty(),
            textQuoteColoring = param(session, "qk") == "1",
            textQuoteColoringColor = param(session, "qc")
                ?.takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }
                ?.let { "#$it" }
                .orEmpty(),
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
