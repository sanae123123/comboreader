package com.yg.comboreader.tts.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 引擎注册表 —— 运行时可变。
 *
 * 关键点：这里的名单**不是编译期常量**。谁实现了 [TtsEngine] 并在 `onLoad` 里注册，
 * 谁就出现在界面上；插件卸载时注销，条目随之消失。宿主从不持有引擎清单。
 */
object TtsEngineRegistry {

    private val map = LinkedHashMap<String, TtsEngine>()
    private val state = MutableStateFlow<List<TtsEngine>>(emptyList())

    /** 界面上观察这个 */
    val engines: StateFlow<List<TtsEngine>> = state.asStateFlow()

    @Synchronized
    fun register(engine: TtsEngine) {
        map[engine.id] = engine
        publish()
    }

    @Synchronized
    fun unregister(engineId: String) {
        if (map.remove(engineId) != null) publish()
    }

    @Synchronized
    fun unregisterAll(engineIds: Collection<String>) {
        var changed = false
        engineIds.forEach { if (map.remove(it) != null) changed = true }
        if (changed) publish()
    }

    @Synchronized
    fun find(engineId: String): TtsEngine? = map[engineId]

    @Synchronized
    fun snapshot(): List<TtsEngine> = map.values.toList()

    private fun publish() {
        state.value = map.values.toList()
    }
}