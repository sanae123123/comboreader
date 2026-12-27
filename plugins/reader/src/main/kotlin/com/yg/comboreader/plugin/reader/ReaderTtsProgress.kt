package com.yg.comboreader.plugin.reader

import android.content.Context
import org.json.JSONObject

/**
 * TTS 上次读到的位置：第几话 + 第几行，附带那一行的文本。
 * 文本是给切行规则变化（比如过滤纯符号段）后重新对照用的：行号对不上时找最近的同一句。
 */
internal data class ReaderTtsMark(
    val chapterIndex: Int,
    val lineIndex: Int,
    val lineText: String,
)

/** 每本书一份 TTS 断点，存在 SharedPreferences，进程重启后也能接着读。 */
internal object ReaderTtsMarkStore {
    private const val PREFS = "reader_tts_progress"
    private const val KEY_PREFIX = "mark_"

    fun load(context: Context, bookId: String): ReaderTtsMark? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PREFIX + bookId, null) ?: return null
        return runCatching {
            val obj = JSONObject(raw)
            ReaderTtsMark(
                chapterIndex = obj.optInt("chapter", 0).coerceAtLeast(0),
                lineIndex = obj.optInt("line", 0).coerceAtLeast(0),
                lineText = obj.optString("text", ""),
            )
        }.getOrNull()
    }

    fun save(context: Context, bookId: String, mark: ReaderTtsMark) {
        val json = JSONObject()
            .put("chapter", mark.chapterIndex)
            .put("line", mark.lineIndex)
            .put("text", mark.lineText)
            .put("updatedAt", System.currentTimeMillis())
            .toString()
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREFIX + bookId, json)
            .apply()
    }
}
