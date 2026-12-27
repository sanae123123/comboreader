package com.yg.comboreader.tts.api

/**
 * 一个可用的音色。
 * @param id 引擎内部音色标识（发给服务端）
 * @param displayName 展示名
 * @param gender 性别描述，可为空
 * @param langs 支持的语言前缀（如 "zh"、"en"）
 */
data class TtsVoice(
    val id: String,
    val displayName: String,
    val gender: String? = null,
    val langs: List<String> = listOf("zh"),
)

/**
 * 一次合成请求。
 * @param speed 语速，引擎自行解释；约定范围 -500..500，0 为正常
 * @param pitch 音调倍率，1.0 为原始音调，约定范围 0.5..2.0；不支持的引擎可以忽略
 */
data class TtsRequest(
    val text: String,
    val voiceId: String,
    val speed: Int = 0,
    val pitch: Float = 1.0f,
)

/** 合成结果 */
sealed interface TtsOutput {
    /** 已落盘的音频文件 */
    data class AudioFile(val file: java.io.File, val mimeType: String = "audio/wav") : TtsOutput

    /** 远端音频直链 */
    data class RemoteUrl(val url: String, val mimeType: String = "audio/wav") : TtsOutput

    /** 失败 */
    data class Error(val message: String, val cause: Throwable? = null) : TtsOutput
}

/**
 * 引擎对外声明的配置项，宿主据此自动生成表单并把值回传给引擎。
 * @param secret 为 true 时宿主按密码框展示、且不落明文日志
 */
data class ConfigField(
    val key: String,
    val label: String,
    val secret: Boolean = false,
    val placeholder: String = "",
    val defaultValue: String = "",
)

/**
 * 引擎运行时环境。插件拿不到宿主内部对象，只能通过这里传进来的东西干活。
 */
data class TtsEnv(
    val appContext: android.content.Context,
    val config: Map<String, String>,
    val workDir: java.io.File,
)

/**
 * TTS 引擎扩展点。
 *
 * 这是这套 App 的核心：宿主**不认识任何具体引擎**，引擎由插件在运行时注册进来，
 * 因此加一个 TTS 服务 = 装一个 APK，不需要改宿主、不需要重新编译宿主。
 */
interface TtsEngine {
    /** 全局唯一 id，如 "qwen-token-plan" */
    val id: String

    /** 在列表里显示的名字 */
    val displayName: String

    /** 一句话说明 */
    val description: String

    /** 需要的配置项，宿主自动生成表单 */
    val configFields: List<ConfigField>

    /** 可用音色 */
    val voices: List<TtsVoice>

    /** 是否已配置齐全（宿主用来标记“未配置”） */
    fun isReady(env: TtsEnv): Boolean =
        configFields.none { it.secret && env.config[it.key].isNullOrBlank() }

    /** 合成 */
    suspend fun synthesize(env: TtsEnv, request: TtsRequest): TtsOutput
}
