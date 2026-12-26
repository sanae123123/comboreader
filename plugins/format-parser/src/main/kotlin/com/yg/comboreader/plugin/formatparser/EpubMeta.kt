package com.yg.comboreader.plugin.formatparser

import java.io.File
import java.util.zip.ZipFile

/**
 * 从 epub 里捞标题、作者和封面。
 *
 * 只做阅读器起步阶段需要的部分：container.xml -> opf -> dc:title / dc:creator / cover-image。
 * 解析失败一律返回空，不让一本烂书把导入流程打断。
 */
internal object EpubMeta {

    data class Meta(
        val title: String? = null,
        val author: String? = null,
        val coverBytes: ByteArray? = null,
    )

    fun read(file: File): Meta = runCatching {
        ZipFile(file).use { zip ->
            val opfPath = findOpfPath(zip) ?: return@use Meta()
            val opfEntry = zip.getEntry(opfPath) ?: return@use Meta()
            val opf = zip.getInputStream(opfEntry).bufferedReader().use { it.readText() }
            val baseDir = opfPath.substringBeforeLast('/', "")

            val title = firstGroup(opf, Regex("<dc:title[^>]*>(.*?)</dc:title>", RegexOption.DOT_MATCHES_ALL))
                ?.let(::unescape)?.trim()?.takeIf { it.isNotEmpty() }
            val author = firstGroup(opf, Regex("<dc:creator[^>]*>(.*?)</dc:creator>", RegexOption.DOT_MATCHES_ALL))
                ?.let(::unescape)?.trim()?.takeIf { it.isNotEmpty() }

            val coverBytes = findCoverHref(opf)?.let { href ->
                val path = if (baseDir.isEmpty()) href else "$baseDir/$href"
                runCatching {
                    zip.getInputStream(zip.getEntry(path) ?: return@runCatching null)
                        .use { it.readBytes() }
                }.getOrNull()
            }

            Meta(title = title, author = author, coverBytes = coverBytes)
        }
    }.getOrDefault(Meta())

    private fun findOpfPath(zip: ZipFile): String? {
        val container = zip.getEntry("META-INF/container.xml") ?: return null
        val xml = zip.getInputStream(container).bufferedReader().use { it.readText() }
        return firstGroup(xml, Regex("full-path\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE))
    }

    private fun findCoverHref(opf: String): String? {
        // 方式一：manifest 上直接标 properties="cover-image"
        firstGroup(opf, Regex("<item[^>]*properties\\s*=\\s*\"[^\"]*cover-image[^\"]*\"[^>]*>", RegexOption.IGNORE_CASE))
            ?.let { tag -> attr(tag, "href")?.let { return it } }
        // 方式二：<meta name="cover" content="cover-img"/> + manifest 里对应 id
        val coverId = firstGroup(opf, Regex("<meta[^>]*name\\s*=\\s*\"cover\"[^>]*content\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE))
        if (coverId != null) {
            Regex("<item[^>]*id\\s*=\\s*\"${Regex.escape(coverId)}\"[^>]*>", RegexOption.IGNORE_CASE)
                .find(opf)?.value?.let { tag -> attr(tag, "href")?.let { return it } }
        }
        return null
    }

    private fun attr(tag: String, name: String): String? =
        firstGroup(tag, Regex("$name\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE))

    private fun firstGroup(text: String, regex: Regex): String? =
        regex.find(text)?.groupValues?.getOrNull(1)

    private fun unescape(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace(Regex("<[^>]+>"), "")
}
