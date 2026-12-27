package com.yg.comboreader.plugin.qwentp

import com.yg.comboreader.tts.api.ConfigField
import com.yg.comboreader.tts.api.TtsEngine
import com.yg.comboreader.tts.api.TtsEnv
import com.yg.comboreader.tts.api.TtsOutput
import com.yg.comboreader.tts.api.TtsRequest
import com.yg.comboreader.tts.api.TtsVoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 千问 Token Plan 引擎。
 *
 * 只用平台自带的 HttpURLConnection + org.json，插件包不背任何三方库，
 * 这样插件体积小、也不担心和宿主里的同名库打架。
 */
class QwenTpEngine : TtsEngine {

    companion object {
        const val ID = "qwen-token-plan"
        private const val ENDPOINT =
            "https://token-plan.cn-beijing.maas.aliyuncs.com/api/v1/services/audio/tts/SpeechSynthesizer"
        private const val MODEL = "qwen-audio-3.0-tts-plus"
    }

    override val id: String = ID

    override val displayName: String = "千问 Token Plan"

    override val description: String =
        "阿里云百炼 Token Plan 网关，$MODEL，返回 wav 直链。"

    override val configFields: List<ConfigField> = listOf(
        ConfigField(
            key = "apiKey",
            label = "API Key",
            secret = true,
            placeholder = "sk-sp-...",
        ),
    )

    override val voices: List<TtsVoice> = listOf(
        TtsVoice(id = "longanhuan_v3.6", displayName = "龙嬛", gender = "女"),
        TtsVoice(id = "longanlufeng", displayName = "陆风", gender = "男"),
    )

    override suspend fun synthesize(env: TtsEnv, request: TtsRequest): TtsOutput =
        withContext(Dispatchers.IO) {
            val apiKey = env.config["apiKey"].orEmpty().trim()
            if (apiKey.isEmpty()) {
                return@withContext TtsOutput.Error("还没填 API Key")
            }
            if (request.text.isBlank()) {
                return@withContext TtsOutput.Error("文本为空")
            }

            val rate = (1.0 + request.speed / 500.0).coerceIn(0.5, 2.0)
            val pitch = request.pitch.coerceIn(0.5f, 2.0f)
            val payload = JSONObject()
                .put("model", MODEL)
                .put(
                    "input",
                    JSONObject()
                        .put("text", request.text)
                        .put("voice", request.voiceId),
                )
                .put(
                    "parameters",
                    JSONObject()
                        .put("stream", false)
                        .put("rate", rate)
                        .put("pitch", pitch),
                )

            var conn: HttpURLConnection? = null
            try {
                conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 20_000
                    readTimeout = 90_000
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $apiKey")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                }
                conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()

                if (code !in 200..299) {
                    return@withContext TtsOutput.Error("HTTP $code · ${body.take(300)}")
                }

                val url = JSONObject(body)
                    .getJSONObject("output")
                    .getJSONObject("audio")
                    .getString("url")

                val stamp = SimpleDateFormat("HHmmss", Locale.US).format(Date())
                env.workDir.mkdirs()
                TtsOutput.RemoteUrl(url)
                    .also { android.util.Log.i("QwenTp", "[$stamp] 合成成功") }
            } catch (e: Exception) {
                TtsOutput.Error(e.message ?: e.javaClass.simpleName, e)
            } finally {
                conn?.disconnect()
            }
        }
}
