package com.yg.comboreader.plugin.reader

import android.content.Context

/**
 * 阅读页显示设置，全局一份，跟着应用走。
 * 背景 / 文字留空表示跟随应用当前主题。
 */
internal data class ReaderDisplaySettings(
    val fontSizeSp: Int = 17,
    val lineHeight: Float = 1.8f,
    val fontFamily: String = "sans-serif",
    val horizontalPadding: Int = 18,
    val textIndent: Boolean = true,
    val background: String = "",
    val foreground: String = "",
    val volumeKeyPaging: Boolean = false,
    /** 给括号、引号、常见标点和数字上色；颜色随阅读底色自动取 */
    val textColoring: Boolean = false,
    /** 给引号、括号等括起来的文字上色 */
    val textQuoteColoring: Boolean = false,
) {
    companion object {
        val DEFAULT = ReaderDisplaySettings()
    }
}

internal object ReaderSettingsStore {
    private const val PREFS = "combo_reader_display"
    private const val KEY_FONT_SIZE = "font_size"
    private const val KEY_LINE_HEIGHT = "line_height"
    private const val KEY_FONT_FAMILY = "font_family"
    private const val KEY_PADDING = "padding"
    private const val KEY_INDENT = "indent"
    private const val KEY_BACKGROUND = "background"
    private const val KEY_FOREGROUND = "foreground"
    private const val KEY_VOLUME_PAGING = "volume_key_paging"
    private const val KEY_TEXT_COLORING = "text_coloring"
    private const val KEY_TEXT_QUOTE_COLORING = "text_quote_coloring"

    val FONT_FAMILIES = listOf(
        "sans-serif" to "默认",
        "serif" to "衬线",
        "monospace" to "等宽",
    )

    fun load(context: Context): ReaderDisplaySettings {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return ReaderDisplaySettings(
            fontSizeSp = prefs.getInt(KEY_FONT_SIZE, 17).coerceIn(6, 1000),
            lineHeight = prefs.getFloat(KEY_LINE_HEIGHT, 1.8f).coerceIn(0.5f, 50f),
            fontFamily = prefs.getString(KEY_FONT_FAMILY, "sans-serif")
                ?.takeIf { family -> FONT_FAMILIES.any { it.first == family } }
                ?: "sans-serif",
            horizontalPadding = prefs.getInt(KEY_PADDING, 18).coerceIn(0, 1000),
            textIndent = prefs.getBoolean(KEY_INDENT, true),
            background = validHex(prefs.getString(KEY_BACKGROUND, "")),
            foreground = validHex(prefs.getString(KEY_FOREGROUND, "")),
            volumeKeyPaging = prefs.getBoolean(KEY_VOLUME_PAGING, false),
            textColoring = prefs.getBoolean(KEY_TEXT_COLORING, false),
            textQuoteColoring = prefs.getBoolean(KEY_TEXT_QUOTE_COLORING, false),
        )
    }

    fun save(context: Context, settings: ReaderDisplaySettings) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_FONT_SIZE, settings.fontSizeSp.coerceIn(6, 1000))
            .putFloat(KEY_LINE_HEIGHT, settings.lineHeight.coerceIn(0.5f, 50f))
            .putString(KEY_FONT_FAMILY, settings.fontFamily)
            .putInt(KEY_PADDING, settings.horizontalPadding.coerceIn(0, 1000))
            .putBoolean(KEY_INDENT, settings.textIndent)
            .putString(KEY_BACKGROUND, validHex(settings.background))
            .putString(KEY_FOREGROUND, validHex(settings.foreground))
            .putBoolean(KEY_VOLUME_PAGING, settings.volumeKeyPaging)
            .putBoolean(KEY_TEXT_COLORING, settings.textColoring)
            .putBoolean(KEY_TEXT_QUOTE_COLORING, settings.textQuoteColoring)
            .apply()
        ReaderSettingsMeta.touch(context)
    }

    private fun validHex(raw: String?): String {
        val value = raw.orEmpty()
        return if (value.matches(Regex("#[0-9a-fA-F]{6}"))) value else ""
    }
}

/** 用户最后一次修改阅读设置的时间；sync 插件靠它判断哪台设备上的设置更新。 */
internal object ReaderSettingsMeta {
    private const val PREFS = "combo_reader_settings_meta"
    private const val KEY_UPDATED_AT = "updated_at"

    fun touch(context: Context, at: Long = System.currentTimeMillis()) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_UPDATED_AT, at)
            .apply()
    }
}

/** 主题预设：背景 / 文字留空表示跟随应用主题。 */
internal data class ReaderThemePalette(
    val name: String,
    val background: String,
    val foreground: String,
)

internal val ReaderThemePresets = listOf(
    ReaderThemePalette("跟随应用", "", ""),
    ReaderThemePalette("纸白", "#FBFAF7", "#1E1D1B"),
    ReaderThemePalette("暖棕", "#F1E7D3", "#3F2E1D"),
    ReaderThemePalette("墨夜", "#121315", "#D6D3CC"),
    ReaderThemePalette("苔绿", "#E4EFE6", "#25382B"),
)

internal val ReaderBackgroundSwatches = listOf(
    "#FBFAF7", "#FFFFFF", "#F1E7D3", "#E4EFE6", "#E6EEF8", "#F5E9EE",
    "#121315", "#1C2026", "#2B2B2B", "#10201C",
)

internal val ReaderForegroundSwatches = listOf(
    "#1E1D1B", "#3F2E1D", "#25382B", "#1E3048", "#5A2A3B", "#D6D3CC",
)
