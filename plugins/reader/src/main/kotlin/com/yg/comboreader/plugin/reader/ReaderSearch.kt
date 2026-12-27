package com.yg.comboreader.plugin.reader

import android.content.Context
import com.yg.comboreader.book.api.Book
import com.yg.comboreader.book.api.BookContent
import com.yg.comboreader.book.api.Chapter

internal data class ReaderSearchHit(
    val chapterIndex: Int,
    val chapterTitle: String,
    val snippet: String,
    /** 命中位置在该话纯文本里的比例，用来近似落点 */
    val fraction: Float,
)

internal data class ReaderSearchGroup(
    val chapterIndex: Int,
    val chapterTitle: String,
    val hits: List<ReaderSearchHit>,
)

internal const val READER_SEARCH_MAX_HITS = 200
private const val READER_SEARCH_MAX_PER_CHAPTER = 20

/**
 * 全书搜索：按章顺序问格式解析器要纯文本，找到的位置按字符比例折算成章节内落点。
 * 结果按章分组，和目录面板里的展示保持一致。
 */
internal suspend fun searchReaderBook(
    context: Context,
    book: Book,
    chapters: List<Chapter>,
    query: String,
    onProgress: (Int) -> Unit,
): List<ReaderSearchGroup> {
    val keyword = query.trim()
    if (keyword.isEmpty() || chapters.isEmpty()) return emptyList()

    val groups = ArrayList<ReaderSearchGroup>()
    var totalHits = 0

    for ((position, chapter) in chapters.withIndex()) {
        if (totalHits >= READER_SEARCH_MAX_HITS) break
        val text = BookContent.load(context, book, chapter)
        if (text.isNotBlank()) {
            val hits = ArrayList<ReaderSearchHit>()
            var from = 0
            while (hits.size < READER_SEARCH_MAX_PER_CHAPTER && totalHits < READER_SEARCH_MAX_HITS) {
                val at = text.indexOf(keyword, from, ignoreCase = true)
                if (at < 0) break
                val start = (at - 30).coerceAtLeast(0)
                val end = (at + keyword.length + 40).coerceAtMost(text.length)
                hits += ReaderSearchHit(
                    chapterIndex = chapter.index,
                    chapterTitle = chapter.title,
                    snippet = text.substring(start, end).replace(Regex("\\s+"), " ").trim(),
                    fraction = if (text.isEmpty()) 0f else at.toFloat() / text.length,
                )
                totalHits++
                from = at + keyword.length
            }
            if (hits.isNotEmpty()) {
                groups += ReaderSearchGroup(chapter.index, chapter.title, hits)
            }
        }
        // 每几章刷新一次进度，既不卡顿又能看见在动
        if ((position + 1) % 4 == 0 || position == chapters.lastIndex) {
            onProgress(position + 1)
        }
    }
    return groups
}
