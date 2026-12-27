package com.yg.comboreader.plugin.sync

import android.content.Context
import com.yg.comboreader.book.api.Book
import org.json.JSONObject

/**
 * settings.json 的读写与合并。
 *
 * 里面放两类东西：
 * - 阅读设置：显示（字号 / 行距 / 字体 / 边距 / 主题色 / 音量键翻页）、朗读语速音调和音色引擎；
 * - 每本书的朗读断点（按书内容 sha256 索引），属于阅读进度的一部分。
 *
 * 阅读设置用「最后一次修改时间」决定谁新；朗读断点按每本书各自的 updatedAt 合并。
 * 不碰 sync 目标凭据、不同步 TTS API Key；这些留在本机。
 */
internal object SettingsSyncStore {

    private const val SETTINGS_VERSION = 1
    private const val PREFS_META = "combo_reader_settings_meta"
    private const val KEY_UPDATED_AT = "updated_at"
    private const val PREFS_DISPLAY = "combo_reader_display"
    private const val PREFS_TTS = "reader_tts_settings"
    private const val PREFS_VOICE = "reader_tts"
    private const val PREFS_TTS_PROGRESS = "reader_tts_progress"
    private const val TTS_PROGRESS_PREFIX = "mark_"

    private val FONT_FAMILIES = setOf("sans-serif", "serif", "monospace")
    private val HEX_COLOR = Regex("#[0-9a-fA-F]{6}")

    data class LocalSettings(val settings: JSONObject, val updatedAt: Long)

    data class TtsMark(
        val chapterIndex: Int,
        val lineIndex: Int,
        val text: String,
        val updatedAt: Long,
    )

    data class RemoteSettings(
        val settings: JSONObject?,
        val updatedAt: Long,
        val tts: Map<String, TtsMark>,
        val raw: String,
    )

    fun readLocalSettings(context: Context): LocalSettings {
        val displayPrefs = pref(context, PREFS_DISPLAY)
        val display = JSONObject()
            .put("font_size", displayPrefs.getInt("font_size", 17).coerceIn(6, 1000))
            .put("line_height", displayPrefs.getFloat("line_height", 1.8f).coerceIn(0.5f, 50f).toDouble())
            .put(
                "font_family",
                displayPrefs.getString("font_family", "sans-serif")
                    ?.takeIf { it in FONT_FAMILIES } ?: "sans-serif",
            )
            .put("padding", displayPrefs.getInt("padding", 18).coerceIn(0, 1000))
            .put("indent", displayPrefs.getBoolean("indent", true))
            .put("background", validHex(displayPrefs.getString("background", "")))
            .put("foreground", validHex(displayPrefs.getString("foreground", "")))
            .put("volume_key_paging", displayPrefs.getBoolean("volume_key_paging", false))
            .put("text_coloring", displayPrefs.getBoolean("text_coloring", false))
            .put("text_quote_coloring", displayPrefs.getBoolean("text_quote_coloring", false))

        val ttsPrefs = pref(context, PREFS_TTS)
        val tts = JSONObject()
            .put("speed", ttsPrefs.getFloat("speed", 1.0f).coerceIn(0.5f, 2.0f).toDouble())
            .put("pitch", ttsPrefs.getFloat("pitch", 1.0f).coerceIn(0.5f, 2.0f).toDouble())
            .put("pause_ms", ttsPrefs.getInt("pause_ms", 300).coerceIn(0, 3000))

        val voicePrefs = pref(context, PREFS_VOICE)
        val voice = JSONObject()
            .put("engine", voicePrefs.getString("engine", "").orEmpty())
            .put("voice", voicePrefs.getString("voice", "").orEmpty())

        val settings = JSONObject()
            .put("display", display)
            .put("tts", tts)
            .put("voice", voice)
        val updatedAt = pref(context, PREFS_META).getLong(KEY_UPDATED_AT, 0L)
        return LocalSettings(settings, updatedAt)
    }

    /** 把选中的设置写回本机偏好；updatedAt 是这份设置的最后修改时间。 */
    fun applySettings(context: Context, settings: JSONObject, updatedAt: Long) {
        settings.optJSONObject("display")?.let { display ->
            pref(context, PREFS_DISPLAY).edit()
                .putInt("font_size", display.optInt("font_size", 17).coerceIn(6, 1000))
                .putFloat("line_height", display.optDouble("line_height", 1.8).toFloat().coerceIn(0.5f, 50f))
                .putString(
                    "font_family",
                    display.optString("font_family", "sans-serif")
                        .takeIf { it in FONT_FAMILIES } ?: "sans-serif",
                )
                .putInt("padding", display.optInt("padding", 18).coerceIn(0, 1000))
                .putBoolean("indent", display.optBoolean("indent", true))
                .putString("background", validHex(display.optString("background", "")))
                .putString("foreground", validHex(display.optString("foreground", "")))
                .putBoolean("volume_key_paging", display.optBoolean("volume_key_paging", false))
                .putBoolean("text_coloring", display.optBoolean("text_coloring", false))
                .putBoolean("text_quote_coloring", display.optBoolean("text_quote_coloring", false))
                .apply()
        }
        settings.optJSONObject("tts")?.let { tts ->
            pref(context, PREFS_TTS).edit()
                .putFloat("speed", tts.optDouble("speed", 1.0).toFloat().coerceIn(0.5f, 2.0f))
                .putFloat("pitch", tts.optDouble("pitch", 1.0).toFloat().coerceIn(0.5f, 2.0f))
                .putInt("pause_ms", tts.optInt("pause_ms", 300).coerceIn(0, 3000))
                .apply()
        }
        settings.optJSONObject("voice")?.let { voice ->
            val editor = pref(context, PREFS_VOICE).edit()
            val engine = voice.optString("engine", "").trim()
            val voiceId = voice.optString("voice", "").trim()
            if (engine.isEmpty()) editor.remove("engine") else editor.putString("engine", engine)
            if (voiceId.isEmpty()) editor.remove("voice") else editor.putString("voice", voiceId)
            editor.apply()
        }
        setUpdatedAt(context, updatedAt)
    }

    fun setUpdatedAt(context: Context, updatedAt: Long) {
        pref(context, PREFS_META).edit().putLong(KEY_UPDATED_AT, updatedAt).apply()
    }

    /** 本机朗读断点，按书内容 sha256 索引；旧数据没有 updatedAt 时用书的 lastOpenedAt 兜底。 */
    fun readLocalTtsMarks(context: Context, booksByKey: Map<String, Book>): Map<String, TtsMark> {
        val prefs = pref(context, PREFS_TTS_PROGRESS)
        val out = LinkedHashMap<String, TtsMark>()
        for ((key, book) in booksByKey) {
            val raw = prefs.getString(TTS_PROGRESS_PREFIX + book.id, null) ?: continue
            val obj = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            val updatedAt = obj.optLong("updatedAt", 0L).takeIf { it > 0L } ?: book.lastOpenedAt
            out[key] = TtsMark(
                chapterIndex = obj.optInt("chapter", 0).coerceAtLeast(0),
                lineIndex = obj.optInt("line", 0).coerceAtLeast(0),
                text = obj.optString("text", ""),
                updatedAt = updatedAt.coerceAtLeast(0L),
            )
        }
        return out
    }

    /** 把合并后的朗读断点写回本机；返回实际改动的本机断点数。 */
    fun applyTtsMarks(
        context: Context,
        booksByKey: Map<String, Book>,
        merged: Map<String, TtsMark>,
    ): Int {
        val prefs = pref(context, PREFS_TTS_PROGRESS)
        val editor = prefs.edit()
        var changed = 0
        for ((key, mark) in merged) {
            val book = booksByKey[key] ?: continue
            val prefKey = TTS_PROGRESS_PREFIX + book.id
            val existing = prefs.getString(prefKey, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
            val same = existing != null &&
                existing.optInt("chapter", -1) == mark.chapterIndex &&
                existing.optInt("line", -1) == mark.lineIndex &&
                existing.optString("text", "") == mark.text &&
                existing.optLong("updatedAt", 0L) == mark.updatedAt
            if (!same) {
                editor.putString(
                    prefKey,
                    JSONObject()
                        .put("chapter", mark.chapterIndex)
                        .put("line", mark.lineIndex)
                        .put("text", mark.text)
                        .put("updatedAt", mark.updatedAt)
                        .toString(),
                )
                changed++
            }
        }
        if (changed > 0) editor.apply()
        return changed
    }

    fun parseRemote(raw: String): RemoteSettings? {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val display = root.optJSONObject("display")
        val tts = root.optJSONObject("tts")
        val voice = root.optJSONObject("voice")
        val settings = if (display != null || tts != null || voice != null) {
            JSONObject().apply {
                display?.let { put("display", it) }
                tts?.let { put("tts", it) }
                voice?.let { put("voice", it) }
            }
        } else {
            null
        }
        val marks = LinkedHashMap<String, TtsMark>()
        root.optJSONObject("ttsProgress")?.let { progress ->
            val keys = progress.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val obj = progress.optJSONObject(key) ?: continue
                if (key.isBlank()) continue
                marks[key] = TtsMark(
                    chapterIndex = obj.optInt("chapter", 0).coerceAtLeast(0),
                    lineIndex = obj.optInt("line", 0).coerceAtLeast(0),
                    text = obj.optString("text", ""),
                    updatedAt = obj.optLong("updatedAt", 0L).coerceAtLeast(0L),
                )
            }
        }
        return RemoteSettings(
            settings = settings,
            updatedAt = if (settings != null) root.optLong("updatedAt", 0L) else 0L,
            tts = marks,
            raw = raw,
        )
    }

    /** 把多份远端朗读断点合到一起：每本书取 updatedAt 最大的一份；冲突且时间相同则保留当前（本机优先）。 */
    fun mergeTts(
        local: Map<String, TtsMark>,
        remotes: List<RemoteSettings>,
    ): Map<String, TtsMark> {
        val out = LinkedHashMap(local)
        for (remote in remotes) {
            for ((key, mark) in remote.tts) {
                val current = out[key]
                if (current == null || mark.updatedAt > current.updatedAt) {
                    out[key] = mark
                }
            }
        }
        return out
    }

    fun buildFile(settings: JSONObject, updatedAt: Long, tts: Map<String, TtsMark>): String {
        val root = JSONObject()
        root.put("version", SETTINGS_VERSION)
        root.put("updatedAt", updatedAt)
        settings.optJSONObject("display")?.let { root.put("display", it) }
        settings.optJSONObject("tts")?.let { root.put("tts", it) }
        settings.optJSONObject("voice")?.let { root.put("voice", it) }

        val progress = JSONObject()
        tts.keys.sorted().forEach { key ->
            val mark = tts.getValue(key)
            progress.put(
                key,
                JSONObject()
                    .put("chapter", mark.chapterIndex)
                    .put("line", mark.lineIndex)
                    .put("text", mark.text)
                    .put("updatedAt", mark.updatedAt),
            )
        }
        root.put("ttsProgress", progress)
        return root.toString()
    }

    private fun pref(context: Context, name: String) =
        context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun validHex(raw: String?): String {
        val value = raw.orEmpty()
        return if (HEX_COLOR.matches(value)) value else ""
    }
}
