package com.yg.comboreader.capability.api

/**
 * 一个插件对外声明的能力与依赖。
 *
 * 声明放在插件 APK 的 AndroidManifest `<application>` 下的 meta-data 里：
 *   plugin.provides          提供的能力（逗号分隔）
 *   plugin.requires          硬依赖：启动前必须至少有一个已启用的提供者
 *   plugin.optionalRequires  软依赖：有提供者就排在它后面加载，没有也不影响启动
 *   plugin.loadPriority      加载优先级（整数，越大越先加载；同优先级按插件 id 排）
 *   plugin.mixinTargets      由宿主扫描 APK 的 @Mixin 自动得到，不写在 manifest 里：
 *                            本插件的 mixin 要改的类分别属于哪些其他插件
 *
 * 能力 ID 统一小写，例如 `ui.main`、`reader`、`tts.engine`。
 */
data class PluginCapabilityDeclaration(
    val pluginId: String,
    val provides: List<String> = emptyList(),
    val requires: List<String> = emptyList(),
    val optionalRequires: List<String> = emptyList(),
    val loadPriority: Int = 0,
    val mixinTargets: Set<String> = emptySet(),
) {
    val allRequires: List<String> get() = (requires + optionalRequires).distinct()
}

/** 当前 App 里使用的能力 ID；新能力直接写字符串也可以，这里只是减少拼写错误。 */
object PluginCapabilityIds {
    const val UI_MAIN = "ui.main"
    const val BOOK_PARSER = "book.parser"
    const val READER = "reader"
    const val TTS_ENGINE = "tts.engine"
    const val TTS_ENGINE_QWEN = "tts.engine.qwen"
    const val TTS_ENGINE_SYSTEM = "tts.engine.system"
    const val PATCH_MANAGER = "patch.manager"
    const val DEBUG_TOOLS = "debug.tools"
}

/** 一次依赖解析的结果：按顺序启动的插件，以及因为缺能力/成环而无法启动的插件。 */
data class CapabilityPlan(
    val order: List<String>,
    val blocked: Map<String, String>,
)

/**
 * 能力运行时快照。
 *
 * declarations 是全部已安装插件的静态声明；loadedPlugins/providers 是真正已经成功跑完
 * onLoad 的插件及其提供的能力；blocked 是已启用但因依赖问题没能加载的插件原因。
 */
data class CapabilityState(
    val declarations: Map<String, PluginCapabilityDeclaration> = emptyMap(),
    val loadedPlugins: Set<String> = emptySet(),
    val providers: Map<String, List<String>> = emptyMap(),
    val blocked: Map<String, String> = emptyMap(),
)

/** 一次装载的结果，给宿主/插件管理界面用来提示。 */
data class CapabilityLoadReport(
    val loaded: List<String>,
    val blocked: Map<String, String>,
    val state: CapabilityState,
)

/** 插件管理页启动/停止一个插件的结果。 */
sealed class PluginActionResult {
    data class Success(val pluginId: String) : PluginActionResult()
    data class Blocked(
        val pluginId: String,
        val reason: String,
        val dependents: List<String> = emptyList(),
    ) : PluginActionResult()
    data class Failed(val pluginId: String, val reason: String) : PluginActionResult()
}
