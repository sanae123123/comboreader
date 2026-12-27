package com.yg.comboreader.plugin.reader

import android.content.Context

/**
 * 朗读本身的阅读设置：语速、音调、句间停顿。
 *
 * 语速 / 音调是倍率，1.0 为原始；停顿是每句读完后的等待毫秒数。
 * 跟朗读引擎配置分开存，换引擎不丢；改完下一次合成 / 下一句生效。
 */
internal data class ReaderTtsSettings(
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    val pauseMs: Int = 300,
) {
    fun normalized(): ReaderTtsSettings = copy(
        speed = speed.coerceIn(MIN_RATE, MAX_RATE),
        pitch = pitch.coerceIn(MIN_RATE, MAX_RATE),
        pauseMs = pauseMs.coerceIn(0, MAX_PAUSE_MS),
    )

    companion object {
        const val MIN_RATE = 0.5f
        const val MAX_RATE = 2.0f
        const val MAX_PAUSE_MS = 3000
    }
}

internal object ReaderTtsSettingsStore {
    private const val PREFS = "reader_tts_settings"

    fun load(context: Context): ReaderTtsSettings {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return ReaderTtsSettings(
            speed = prefs.getFloat("speed", 1.0f),
            pitch = prefs.getFloat("pitch", 1.0f),
            pauseMs = prefs.getInt("pause_ms", 300),
        ).normalized()
    }

    fun save(context: Context, value: ReaderTtsSettings) {
        val settings = value.normalized()
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putFloat("speed", settings.speed)
            .putFloat("pitch", settings.pitch)
            .putInt("pause_ms", settings.pauseMs)
            .apply()
        ReaderSettingsMeta.touch(context)
    }
}
