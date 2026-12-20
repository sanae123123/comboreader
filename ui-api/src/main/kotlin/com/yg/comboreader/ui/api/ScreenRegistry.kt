package com.yg.comboreader.ui.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 界面注册表。
 *
 * 和 TtsEngineRegistry 一样是运行时可变表：宿主编译期不知道自己会被画成什么样，
 * 装什么界面插件就长什么样，卸载后立刻回到空壳状态。
 */
object ScreenRegistry {

    private val screens = LinkedHashMap<String, ScreenProvider>()

    private val _flow = MutableStateFlow<List<ScreenProvider>>(emptyList())
    val flow: StateFlow<List<ScreenProvider>> = _flow.asStateFlow()

    @Synchronized
    fun register(screen: ScreenProvider) {
        screens[screen.id] = screen
        publish()
    }

    @Synchronized
    fun unregister(id: String) {
        screens.remove(id)
        publish()
    }

    @Synchronized
    fun unregisterAll() {
        screens.clear()
        publish()
    }

    @Synchronized
    fun snapshot(): List<ScreenProvider> = screens.values.toList()

    /** 优先级最高的一块，宿主就画它 */
    @Synchronized
    fun primary(): ScreenProvider? = screens.values.maxByOrNull { it.priority }

    private fun publish() {
        _flow.value = screens.values.sortedByDescending { it.priority }
    }
}