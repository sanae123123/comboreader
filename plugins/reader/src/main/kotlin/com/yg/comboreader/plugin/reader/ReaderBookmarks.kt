package com.yg.comboreader.plugin.reader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class ReaderBookmark(
    val id: String,
    val chapterIndex: Int,
    val chapterTitle: String,
    /** 这一话里的滚动比例 0..1 */
    val fraction: Float,
    /** 全书进度 0..1，列表里展示用 */
    val overallProgress: Float,
    val createdAt: Long,
)

internal object ReaderBookmarkStore {
    private const val PREFS = "combo_reader_bookmarks"

    fun load(context: Context, bookId: String): List<ReaderBookmark> {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(bookId, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                ReaderBookmark(
                    id = o.optString("id").ifEmpty { UUID.randomUUID().toString() },
                    chapterIndex = o.optInt("chapterIndex", -1),
                    chapterTitle = o.optString("chapterTitle", ""),
                    fraction = o.optDouble("fraction", 0.0).toFloat().coerceIn(0f, 1f),
                    overallProgress = o.optDouble("overallProgress", 0.0).toFloat().coerceIn(0f, 1f),
                    createdAt = o.optLong("createdAt", 0L),
                )
            }.filter { it.chapterIndex >= 0 }
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, bookId: String, bookmarks: List<ReaderBookmark>) {
        val array = JSONArray()
        bookmarks.forEach { bookmark ->
            array.put(
                JSONObject()
                    .put("id", bookmark.id)
                    .put("chapterIndex", bookmark.chapterIndex)
                    .put("chapterTitle", bookmark.chapterTitle)
                    .put("fraction", bookmark.fraction.toDouble())
                    .put("overallProgress", bookmark.overallProgress.toDouble())
                    .put("createdAt", bookmark.createdAt),
            )
        }
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(bookId, array.toString())
            .apply()
    }
}
