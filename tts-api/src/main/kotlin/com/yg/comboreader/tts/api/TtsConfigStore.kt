package com.yg.comboreader.tts.api

import android.content.Context

/**
 * 引擎配置的持久化。放在宿主侧统一存，插件每次合成时从 [TtsEnv.config] 拿，
 * 这样插件不需要写文件、不需要申请存储权限，换插件也不丢用户填的 key。
 */
class TtsConfigStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("tts_engine_config", Context.MODE_PRIVATE)

    fun read(engineId: String, fields: List<ConfigField>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fields.forEach { f ->
            out[f.key] = prefs.getString(key(engineId, f.key), null) ?: f.defaultValue
        }
        return out
    }

    fun write(engineId: String, values: Map<String, String>) {
        prefs.edit().apply {
            values.forEach { (k, v) -> putString(key(engineId, k), v) }
        }.apply()
    }

    fun saveField(engineId: String, fieldKey: String, value: String) {
        prefs.edit().putString(key(engineId, fieldKey), value).apply()
    }

    fun workDir(context: Context, engineId: String): java.io.File =
        java.io.File(context.cacheDir, "tts/$engineId").apply { mkdirs() }

    private fun key(engineId: String, field: String) = "$engineId.$field"
}