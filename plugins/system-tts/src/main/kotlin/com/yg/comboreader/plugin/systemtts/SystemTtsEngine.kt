package com.yg.comboreader.plugin.systemtts

import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.yg.comboreader.tts.api.ConfigField
import com.yg.comboreader.tts.api.TtsEngine
import com.yg.comboreader.tts.api.TtsEnv
import com.yg.comboreader.tts.api.TtsOutput
import com.yg.comboreader.tts.api.TtsRequest
import com.yg.comboreader.tts.api.TtsVoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 把系统自带的 TextToSpeech 包装成插件：离线、零成本，用作兜底引擎。
 */
class SystemTtsEngine : TtsEngine {

    companion object {
        const val ID = "android-system"
    }

    override val id: String = ID

    override val displayName: String = "系统 TTS"

    override val description: String = "手机自带的语音合成，离线可用。"

    override val configFields: List<ConfigField> = emptyList()

    override val voices: List<TtsVoice> = listOf(
        TtsVoice(id = "default", displayName = "默认音色", langs = listOf("zh", "en")),
    )

    override suspend fun synthesize(env: TtsEnv, request: TtsRequest): TtsOutput =
        withContext(Dispatchers.IO) {
            if (request.text.isBlank()) return@withContext TtsOutput.Error("文本为空")

            val initLatch = CountDownLatch(1)
            var inited = false
            val tts = TextToSpeech(env.appContext) { status ->
                inited = status == TextToSpeech.SUCCESS
                initLatch.countDown()
            }

            try {
                if (!initLatch.await(15, TimeUnit.SECONDS) || !inited) {
                    return@withContext TtsOutput.Error("系统 TTS 初始化失败（可能没装语音包）")
                }
                tts.language = Locale.SIMPLIFIED_CHINESE
                val rate = (1.0f + request.speed / 500.0f).coerceIn(0.3f, 2.0f)
                tts.setSpeechRate(rate)
                tts.setPitch(request.pitch.coerceIn(0.5f, 2.0f))

                env.workDir.mkdirs()
                cleanStaleWavs(env.workDir)
                val out = File(env.workDir, "system-${System.currentTimeMillis()}.wav")
                val doneLatch = CountDownLatch(1)
                var ok = false

                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        ok = true
                        doneLatch.countDown()
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        ok = false
                        doneLatch.countDown()
                    }
                })

                val params = Bundle().apply {
                    putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "combo")
                }
                val queued = tts.synthesizeToFile(request.text, params, out, "combo")
                if (queued != TextToSpeech.SUCCESS) {
                    out.delete()
                    return@withContext TtsOutput.Error("提交合成失败（code=$queued）")
                }
                if (!doneLatch.await(90, TimeUnit.SECONDS) || !ok) {
                    out.delete()
                    return@withContext TtsOutput.Error("合成超时或失败")
                }
                if (!out.exists() || out.length() == 0L) {
                    return@withContext TtsOutput.Error("产出文件为空")
                }
                TtsOutput.AudioFile(out)
            } catch (e: Exception) {
                TtsOutput.Error(e.message ?: e.javaClass.simpleName, e)
            } finally {
                runCatching { tts.shutdown() }
            }
        }

    /** 上一次异常退出 / 被取消留下、已经放很久的 wav，顺手清掉；正在播的（近期的）不动。 */
    private fun cleanStaleWavs(dir: File) {
        val cutoff = System.currentTimeMillis() - 10 * 60 * 1000L
        dir.listFiles()?.forEach { file ->
            if (file.isFile &&
                file.name.startsWith("system-") &&
                file.name.endsWith(".wav") &&
                file.lastModified() < cutoff
            ) {
                runCatching { file.delete() }
            }
        }
    }
}
