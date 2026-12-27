package com.yg.comboreader.plugin.formatparser

import android.content.Context
import com.yg.comboreader.book.api.Book
import com.yg.comboreader.book.api.BookChapterContent
import com.yg.comboreader.book.api.BookFormatParser
import com.yg.comboreader.book.api.BookMetadata
import com.yg.comboreader.book.api.BookResource
import com.yg.comboreader.book.api.Chapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipFile

/**
 * 内置格式解析器：一个插件同时负责 epub 和 txt。
 *
 * epub：container.xml → opf → manifest/spine → 逐章 xhtml 去标签；目录名尽量从 ncx / nav 里取，
 * 取不到就用「第 N 章」。
 * txt：整篇按编码解出来，用中文章节标题切段；切不出来就按字数硬切。
 *
 * 解析失败不抛异常：返回空章节表 / 空字符串，让界面自己提示。
 */
internal object BookContent : BookFormatParser {

    override val id: String = "builtin-formats"
    override val title: String = "内置格式解析"
    override val formats: Set<String> = setOf("epub", "txt")

    private const val TXT_CHUNK = 4000

    /** 一页正文少于这个字数、又没有图，就当它是空白页，不算一章 */
    private const val MIN_CHAPTER_CHARS = 40

    private val HAS_IMAGE = Regex("<img\\b|<image\\b", RegexOption.IGNORE_CASE)

    /** 章节表缓存，按「书 + 文件修改时间」失效。 */
    private val cache = HashMap<String, List<Chapter>>()

    override suspend fun metadata(
        context: Context,
        file: File,
        format: String,
    ): BookMetadata? = withContext(Dispatchers.IO) {
        when (format.trim().lowercase()) {
            "epub" -> EpubMeta.read(file).let { meta ->
                BookMetadata(
                    title = meta.title,
                    author = meta.author,
                    coverBytes = meta.coverBytes,
                )
            }
            else -> null
        }
    }

    override suspend fun chapters(context: Context, book: Book): List<Chapter> = withContext(Dispatchers.IO) {
        val file = File(book.filePath)
        if (!file.exists()) return@withContext emptyList()
        val key = "${book.id}:${file.lastModified()}"
        cache[key]?.let { return@withContext it }

        val list = runCatching {
            when (book.format.lowercase()) {
                "epub" -> epubChapters(file)
                "txt" -> txtChapters(file)
                else -> emptyList()
            }
        }.getOrDefault(emptyList())

        cache[key] = list
        list
    }

    /** 取某一章的正文，纯文本，段落之间是一个空行。 */
    override suspend fun load(context: Context, book: Book, chapter: Chapter): String = withContext(Dispatchers.IO) {
        val file = File(book.filePath)
        if (!file.exists()) return@withContext ""
        runCatching {
            val href = chapter.href
            when {
                href != null -> readZipEntry(file, href).let(::htmlToText)
                book.format.lowercase() == "txt" -> {
                    val text = readTextFile(file)
                    val start = chapter.offset.coerceIn(0, text.length)
                    val end = (start + chapter.length).coerceIn(start, text.length)
                    text.substring(start, end).trim()
                }
                else -> ""
            }
        }.getOrDefault("")
    }

    /**
     * 取某一章的正文数据，交给阅读页的 JSON 接口。
     *
     * 这里只做内容层面的处理：正文提出来、脚本剥掉、`<link rel=stylesheet>` 的内容收成
     * CSS 列表、css 里的 url() 和 `<img src>` 换成可访问地址（没有服务时退回 data URI）。
     * 页面外壳、样式和脚本都在阅读器插件的 assets/reader 里，解析器不再拼整页 HTML。
     */
    override suspend fun chapterContent(
        context: Context,
        book: Book,
        chapter: Chapter,
        /** zip 内路径 → 可访问 URL。给了就走 HTTP 取资源，没给就把资源内联成 data URI。 */
        resourceUrl: ((String) -> String)?,
    ): BookChapterContent = withContext(Dispatchers.IO) {
        val file = File(book.filePath)
        if (!file.exists()) return@withContext BookChapterContent()
        runCatching {
            val bodies = ArrayList<String>()
            val css = ArrayList<String>()
            val hrefs = chapter.hrefs.ifEmpty { listOfNotNull(chapter.href) }
            if (hrefs.isNotEmpty()) {
                ZipFile(file).use { zip ->
                    hrefs.forEach { href ->
                        if (href.isBlank()) return@forEach
                        val parts = epubChapterParts(zip, href, resourceUrl)
                        if (parts.body.isNotBlank()) bodies.add(parts.body)
                        // 一章可能横跨多个 xhtml，各自带的样式表都要留着
                        css.addAll(parts.css)
                    }
                }
            } else {
                val parts = txtChapterParts(file, chapter, null)
                if (parts.body.isNotBlank()) bodies.add(parts.body)
                css.addAll(parts.css)
            }
            BookChapterContent(
                html = bodies.joinToString("") { body -> "<div class=\"chapter-body\">$body</div>" },
                css = css,
            )
        }.getOrElse { BookChapterContent() }
    }

    // ---------- epub ----------

    private fun epubChapters(file: File): List<Chapter> {
        ZipFile(file).use { zip ->
            val opfPath = zip.getEntry("META-INF/container.xml")?.let { entry ->
                val xml = readZipEntry(zip, entry.name)
                Regex("full-path\\s*=\\s*\"([^\"]+)\"").find(xml)?.groupValues?.getOrNull(1)
            } ?: return emptyList()

            val opf = readZipEntry(zip, opfPath)
            val baseDir = opfPath.substringBeforeLast('/', "")

            // manifest: id -> zip 内完整路径（只留正文类文件）
            val manifest = LinkedHashMap<String, String>()
            Regex("<item\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opf).forEach { m ->
                val tag = m.value
                val id = attr(tag, "id") ?: return@forEach
                val href = attr(tag, "href") ?: return@forEach
                val mediaType = attr(tag, "media-type") ?: ""
                if (mediaType.contains("html") || href.endsWith(".xhtml") || href.endsWith(".html")) {
                    manifest[id] = joinPath(baseDir, href)
                }
            }

            // spine 顺序
            val spine = Regex("<itemref\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opf)
                .mapNotNull { attr(it.value, "idref")?.let { id -> manifest[id] } }
                .toList()
                .ifEmpty { manifest.values.toList() }
            if (spine.isEmpty()) return emptyList()

            val spinePos = HashMap<String, Int>(spine.size)
            spine.forEachIndexed { i, href -> spinePos[href] = i }

            // 目录是章节表的唯一依据：名称、顺序、层级都从 toc.ncx / nav.xhtml 来
            val toc = runCatching { readTocEntries(zip, baseDir) }.getOrDefault(emptyList())
            val entries = toc
                .mapNotNull { e ->
                    val pos = spinePos[e.href] ?: return@mapNotNull null
                    e.copy(pos = pos)
                }
                .sortedBy { it.pos }

            // 没有可用目录就退回 spine（此时标题只能用「第 N 章」）
            if (entries.isEmpty()) return spineChapters(zip, spine)

            val out = ArrayList<Chapter>(entries.size)
            entries.forEachIndexed { i, entry ->
                val end = entries.getOrNull(i + 1)?.pos?.takeIf { it > entry.pos } ?: spine.size
                val hrefs = spine.subList(entry.pos, end.coerceAtMost(spine.size))
                if (hrefs.isEmpty()) return@forEachIndexed

                var chars = 0
                var hasImage = false
                hrefs.forEach { href ->
                    val raw = readZipEntry(zip, href)
                    if (raw.isEmpty()) return@forEach
                    chars += htmlToText(raw).trim().length
                    if (HAS_IMAGE.containsMatchIn(raw)) hasImage = true
                }

                // 目录里指向的是空白页 + 纯插图页时，留着（卷封面），但一个字都没有的条目丢掉
                if (chars < MIN_CHAPTER_CHARS && !hasImage) return@forEachIndexed

                out.add(
                    Chapter(
                        index = out.size,
                        title = entry.title,
                        href = hrefs.first(),
                        hrefs = hrefs,
                        depth = entry.depth,
                        chars = chars,
                    ),
                )
            }
            return if (out.isEmpty()) spineChapters(zip, spine) else out
        }
    }

    /** 没有目录时的兜底：按 spine 一页一话。 */
    private fun spineChapters(zip: ZipFile, spine: List<String>): List<Chapter> {
        val out = ArrayList<Chapter>(spine.size)
        spine.forEach { href ->
            val raw = runCatching { readZipEntry(zip, href) }.getOrNull() ?: return@forEach
            val text = htmlToText(raw).trim()
            if (text.length < MIN_CHAPTER_CHARS && !HAS_IMAGE.containsMatchIn(raw)) return@forEach
            out.add(
                Chapter(
                    index = out.size,
                    title = "第 ${out.size + 1} 章",
                    href = href,
                    hrefs = listOf(href),
                    chars = text.length,
                ),
            )
        }
        return out
    }

    private data class TocEntry(val title: String, val href: String, val depth: Int, val pos: Int = -1)

    /**
     * 读目录条目，保持原有顺序和层级。
     *
     * toc.ncx：按 `<navPoint>` 的开合算层级；nav.xhtml：按 `<ol>` 的开合算层级。
     * 两者都没有就返回空表，由调用方退回 spine。
     */
    private fun readTocEntries(zip: ZipFile, baseDir: String): List<TocEntry> {
        val names = zip.entries().toList().map { it.name }

        names.firstOrNull { it.endsWith(".ncx", true) }?.let { ncxPath ->
            val ncx = readZipEntry(zip, ncxPath)
            if (ncx.isNotBlank()) {
                val parsed = parseNcx(ncx, baseDir)
                if (parsed.isNotEmpty()) return parsed
            }
        }

        val navPath = names.firstOrNull {
            it.contains("nav", true) && (it.endsWith(".xhtml", true) || it.endsWith(".html", true))
        } ?: names.firstOrNull { it.contains("toc", true) && it.endsWith(".html", true) }
        if (navPath != null) {
            val nav = readZipEntry(zip, navPath)
            if (nav.isNotBlank()) return parseNav(nav, navPath.substringBeforeLast('/', baseDir))
        }
        return emptyList()
    }

    private fun parseNcx(ncx: String, baseDir: String): List<TocEntry> {
        val out = ArrayList<TocEntry>()
        val tag = Regex("</?navPoint\\b[^>]*>", RegexOption.IGNORE_CASE)
        var depth = 0
        tag.findAll(ncx).forEach { m ->
            if (m.value.startsWith("</")) {
                if (depth > 0) depth--
                return@forEach
            }
            depth++
            // 这个 navPoint 自身那一段：到下一个 navPoint 标签之前
            val segEnd = tag.find(ncx, m.range.last + 1)?.range?.first ?: ncx.length
            val seg = ncx.substring(m.range.last + 1, segEnd)
            val src = Regex("<content\\b[^>]*src\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                .find(seg)?.groupValues?.getOrNull(1)?.substringBefore('#')
            val title = Regex("<text[^>]*>(.*?)</text>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(seg)?.groupValues?.getOrNull(1)?.let { htmlToText(it) }?.trim()
            if (!src.isNullOrBlank() && !title.isNullOrBlank()) {
                out.add(TocEntry(title, joinPath(baseDir, src), (depth - 1).coerceAtLeast(0)))
            }
        }
        return out
    }

    private fun parseNav(nav: String, baseDir: String): List<TocEntry> {
        val out = ArrayList<TocEntry>()
        val tag = Regex("<(/?)(ol|a)\\b([^>]*)>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        var depth = 0
        tag.findAll(nav).forEach { m ->
            val closing = m.groupValues[1] == "/"
            when (m.groupValues[2].lowercase()) {
                "ol" -> if (closing) {
                    if (depth > 0) depth--
                } else {
                    depth++
                }

                "a" -> {
                    if (closing) return@forEach
                    val attrs = m.groupValues[3]
                    val href = attr(attrs, "href") ?: return@forEach
                    val end = nav.indexOf("</a>", m.range.last + 1).takeIf { it > 0 } ?: nav.length
                    val title = htmlToText(nav.substring(m.range.last + 1, end)).trim()
                    if (title.isNotEmpty()) {
                        out.add(
                            TocEntry(
                                title = title,
                                href = joinPath(baseDir, href.substringBefore('#')),
                                depth = (depth - 1).coerceAtLeast(0),
                            ),
                        )
                    }
                }
            }
        }
        return out
    }

    // ---------- txt ----------

    private fun txtChapters(file: File): List<Chapter> {
        val text = readTextFile(file)
        if (text.isBlank()) return emptyList()

        val heading = Regex(
            "(?m)^[ \\t　]*((?:第\\s*[0-9０-９零〇一二三四五六七八九十百千]+\\s*[章节節回卷部篇]|Chapter\\s+\\d+|CHAPTER\\s+\\d+)[^\\n]{0,40})$",
        )
        val matches = heading.findAll(text).toList()

        if (matches.size < 2) {
            // 没有章节标题：按字数硬切，别让一本 50 万字的 txt 变成一个巨型章节
            return (0 until text.length step TXT_CHUNK).mapIndexed { i, start ->
                Chapter(
                    index = i,
                    title = "第 ${i + 1} 节",
                    offset = start,
                    length = TXT_CHUNK,
                )
            }
        }

        return matches.mapIndexed { i, m ->
            val start = m.range.first
            val end = if (i + 1 < matches.size) matches[i + 1].range.first else text.length
            Chapter(
                index = i,
                title = m.value.trim().take(40),
                offset = start,
                length = end - start,
            )
        }
    }

    // ---------- 文本工具 ----------

    private fun readTextFile(file: File): String {
        val bytes = file.readBytes()
        val utf8 = String(bytes, Charsets.UTF_8)
        // UTF-8 解出来一堆替换符，基本就是 GBK 的简体/繁体 txt
        val broken = utf8.count { it == '\uFFFD' }
        return if (broken > 8 && broken * 100 > utf8.length) {
            runCatching { String(bytes, Charset.forName("GBK")) }.getOrDefault(utf8)
        } else {
            utf8
        }
    }

    private fun readZipEntry(file: File, path: String): String = ZipFile(file).use { readZipEntry(it, path) }

    private fun readZipEntry(zip: ZipFile, path: String): String {
        val entry = zip.getEntry(path) ?: zip.getEntry(path.removePrefix("/")) ?: return ""
        val bytes = zip.getInputStream(entry).use { it.readBytes() }
        val utf8 = String(bytes, Charsets.UTF_8)
        return if (utf8.count { it == '\uFFFD' } > 8) {
            runCatching { String(bytes, Charset.forName("GBK")) }.getOrDefault(utf8)
        } else {
            utf8
        }
    }

        // ---------- HTML 渲染数据 ----------

    /** 一章拆成「原书样式表」+「正文片段」，多章共用一个文档时要拆开拼。 */
    private class ChapterParts(val css: List<String>, val body: String)

    private fun epubChapterParts(
        zip: ZipFile,
        href: String,
        resourceUrl: ((String) -> String)?,
    ): ChapterParts {
        val raw = readZipEntry(zip, href)
        val baseDir = href.substringBeforeLast('/', "")
        val headCss = ArrayList<String>()

        // 原书样式表整份内联，图床引用换成可访问地址
        Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(raw).forEach { m ->
            val tag = m.value
            if (!tag.contains("stylesheet", ignoreCase = true)) return@forEach
            val cssHref = attr(tag, "href") ?: return@forEach
            val path = resolvePath(baseDir, cssHref) ?: return@forEach
            val css = readZipEntry(zip, path)
            if (css.isNotBlank()) {
                headCss.add(cssWithResources(zip, path, css, resourceUrl))
            }
        }

        var body = Regex("(?is)<body\\b[^>]*>(.*?)</body>", RegexOption.DOT_MATCHES_ALL)
            .find(raw)?.groupValues?.getOrNull(1) ?: raw
        body = body.replace(Regex("(?is)<script\\b.*?</script>"), "")

        // <img src> / svg 的 <image xlink:href> 指向服务地址
        body = Regex("<(img|image)\\b([^>]*)>", RegexOption.IGNORE_CASE).replace(body) { m ->
            val attrs = m.groupValues[2]
            val src = attr(attrs, "src") ?: attr(attrs, "xlink:href") ?: attr(attrs, "href")
            val link = src?.let { s ->
                resolvePath(baseDir, s)?.let { path ->
                    resourceUrl?.invoke(path) ?: resourceDataUri(zip, path)
                }
            }
            if (link == null) {
                ""
            } else {
                val alt = attr(attrs, "alt").orEmpty()
                "<img src=\"$link\" alt=\"$alt\" style=\"max-width:100%;height:auto;\" />"
            }
        }

        return ChapterParts(headCss, body)
    }

    private fun txtChapterParts(file: File, chapter: Chapter, cached: String?): ChapterParts {
        val text = cached ?: readTextFile(file)
        val start = chapter.offset.coerceIn(0, text.length)
        val end = (start + chapter.length).coerceIn(start, text.length)
        val body = text.substring(start, end)
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n") { "<p>${escape(it)}</p>" }
        return ChapterParts(emptyList(), body)
    }

    /** css 里的 url(x) 换成服务地址；没有服务时退回 data URI。 */
    private fun cssWithResources(
        zip: ZipFile,
        cssPath: String,
        css: String,
        resourceUrl: ((String) -> String)?,
    ): String {
        val baseDir = cssPath.substringBeforeLast('/', "")
        return Regex("url\\(\\s*['\"]?([^'\")]+)['\"]?\\s*\\)").replace(css) { m ->
            val ref = m.groupValues[1]
            if (ref.startsWith("data:")) return@replace m.value
            val path = resolvePath(baseDir, ref) ?: return@replace m.value
            val uri = resourceUrl?.invoke(path) ?: resourceDataUri(zip, path) ?: return@replace m.value
            "url($uri)"
        }
    }

    override suspend fun resource(context: Context, book: Book, path: String): BookResource? =
        withContext(Dispatchers.IO) {
            if (!book.format.equals("epub", ignoreCase = true)) return@withContext null
            val bytes = readResource(File(book.filePath), path) ?: return@withContext null
            BookResource(bytes = bytes, mimeType = mimeOf(path))
        }

    /** 直接从 zip 里读一个资源（服务器用）。 */
    private fun readResource(file: File, path: String): ByteArray? = runCatching {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry(path) ?: return@runCatching null
            if (entry.size > 64L * 1024 * 1024) return@runCatching null
            zip.getInputStream(entry).use { it.readBytes() }
        }
    }.getOrNull()

    private fun resourceDataUri(zip: ZipFile, path: String): String? = runCatching {
        val entry = zip.getEntry(path) ?: return@runCatching null
        if (entry.size > 16L * 1024 * 1024) return@runCatching null
        val bytes = zip.getInputStream(entry).use { it.readBytes() }
        "data:${mimeOf(path)};base64," + android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }.getOrNull()

    private fun mimeOf(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "svg" -> "image/svg+xml"
        "bmp" -> "image/bmp"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "css" -> "text/css"
        else -> "application/octet-stream"
    }

    /** xhtml 里的相对路径按所在目录算成 zip 内绝对路径；网络地址不处理。 */
    private fun resolvePath(baseDir: String, src: String): String? {
        if (src.startsWith("http://") || src.startsWith("https://") || src.startsWith("data:")) return null
        val clean = src.substringBefore('#').substringBefore('?')
        if (clean.isEmpty()) return null
        val decoded = runCatching { java.net.URLDecoder.decode(clean, "UTF-8") }.getOrDefault(clean)
        val merged = when {
            decoded.startsWith("/") -> decoded.trimStart('/')
            baseDir.isEmpty() -> decoded
            else -> "$baseDir/$decoded"
        }
        val stack = ArrayDeque<String>()
        merged.split('/').forEach { seg ->
            when (seg) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(seg)
            }
        }
        return stack.joinToString("/")
    }

    private fun escape(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    /** xhtml → 纯文本：块级标签转换行，其余标签剥掉，实体还原。 */
    private fun htmlToText(html: String): String {
        var s = html
        s = s.replace(Regex("(?is)<(script|style|head)\\b.*?</\\1>"), "")
        s = s.replace(Regex("(?i)<br\\s*/?>"), "\n")
        s = s.replace(Regex("(?i)</?(p|div|h[1-6]|li|tr|blockquote|section|article)\\b[^>]*>"), "\n\n")
        s = s.replace(Regex("<[^>]+>"), "")
        s = unescapeEntities(s)
        // 多余的空白与空行收一收
        s = s.replace(Regex("[ \\t\\u00a0]+"), " ")
        s = s.replace(Regex("\\n{3,}"), "\n\n")
        return s.trim()
    }

    private fun unescapeEntities(raw: String): String {
        var s = raw
        s = s.replace("&nbsp;", " ")
        s = s.replace("&lt;", "<").replace("&gt;", ">")
        s = s.replace("&quot;", "\"").replace("&apos;", "'")
        s = s.replace("&mdash;", "—").replace("&ndash;", "–").replace("&hellip;", "…")
        s = s.replace("&ldquo;", "“").replace("&rdquo;", "”").replace("&lsquo;", "‘").replace("&rsquo;", "’")
        s = s.replace(Regex("&#x([0-9a-fA-F]+);")) { m ->
            runCatching { m.groupValues[1].toInt(16).toChar().toString() }.getOrDefault(m.value)
        }
        s = s.replace(Regex("&#(\\d+);")) { m ->
            runCatching { m.groupValues[1].toInt().toChar().toString() }.getOrDefault(m.value)
        }
        return s.replace("&amp;", "&")
    }

    private fun attr(tag: String, name: String): String? =
        Regex("\\b$name\\s*=\\s*\"([^\"]*)\"").find(tag)?.groupValues?.getOrNull(1)
            ?: Regex("\\b$name\\s*=\\s*'([^']*)'").find(tag)?.groupValues?.getOrNull(1)

    private fun joinPath(baseDir: String, href: String): String {
        if (baseDir.isEmpty() || href.startsWith("$baseDir/")) return href
        return if (href.startsWith("/")) href.removePrefix("/") else "$baseDir/$href"
    }
}
