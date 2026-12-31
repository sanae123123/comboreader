package com.yg.comboreader.plugin.qwentp

import com.yg.comboreader.tts.api.ConfigField
import com.yg.comboreader.tts.api.TtsEngine
import com.yg.comboreader.tts.api.TtsEnv
import com.yg.comboreader.tts.api.TtsOutput
import com.yg.comboreader.tts.api.TtsRequest
import com.yg.comboreader.tts.api.TtsVoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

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

        /** 请求失败后最多重试的次数，加上第一次请求一共 6 次。 */
        private const val MAX_RETRIES = 5
        private const val RETRY_BASE_DELAY_MS = 500L
        private const val RETRY_MAX_DELAY_MS = 4_000L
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
            val payloadBytes = payload.toString().toByteArray(Charsets.UTF_8)

            var attempt = requestOnce(apiKey, payloadBytes)
            var retries = 0
            while (attempt is Attempt.Failure && attempt.retryable && retries < MAX_RETRIES) {
                retries++
                val waitMs = (RETRY_BASE_DELAY_MS shl (retries - 1)).coerceAtMost(RETRY_MAX_DELAY_MS)
                android.util.Log.w("QwenTp", "第 $retries 次重试（${waitMs}ms 后）：${attempt.message}")
                delay(waitMs)
                attempt = requestOnce(apiKey, payloadBytes)
            }

            when (attempt) {
                is Attempt.Success -> TtsOutput.RemoteUrl(attempt.url)
                is Attempt.Failure -> TtsOutput.Error(
                    if (retries > 0) "${attempt.message}（已重试 $retries 次）" else attempt.message,
                    attempt.cause,
                )
            }
        }

    /** 发一次请求；失败时标出值不值得重试，等待和重试由调用方负责。 */
    private fun requestOnce(apiKey: String, payloadBytes: ByteArray): Attempt {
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
            conn.outputStream.use { it.write(payloadBytes) }

            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()

            if (code !in 200..299) {
                // 超时、限流、网关和服务端错误可以再试；其余 4xx 多半是参数或凭据问题，重试也没用
                val retryable = code == 408 || code == 429 || code in 500..599
                return Attempt.Failure("HTTP $code · ${body.take(300)}", retryable = retryable)
            }

            val url = JSONObject(body)
                .getJSONObject("output")
                .getJSONObject("audio")
                .getString("url")
            if (url.isBlank()) {
                return Attempt.Failure("响应里没有音频地址", retryable = true)
            }
            android.util.Log.i("QwenTp", "合成成功")
            return Attempt.Success(url)
        } catch (e: Exception) {
            // 网络异常、读超时、响应没解析出来：都算这一次请求失败，交给外层继续重试
            return Attempt.Failure(e.message ?: e.javaClass.simpleName, e, retryable = true)
        } finally {
            conn?.disconnect()
        }
    }

    private sealed interface Attempt {
        data class Success(val url: String) : Attempt
        data class Failure(
            val message: String,
            val cause: Throwable? = null,
            val retryable: Boolean,
        ) : Attempt
    }
}
