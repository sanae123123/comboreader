package com.yg.comboreader.ui.api

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 设置里的扩展面板。
 *
 * 与 ScreenRegistry 一个套路：宿主（main-ui）不知道有哪些面板，插件在 onLoad 里注册、
 * onUnload 里注销；注册表变化后设置首页的入口立刻出现或消失。面板自己负责画整页
 * （包括顶栏和返回按钮），[onBack] 由设置页传进来。
 */
interface SettingsPanelProvider {

    /** 唯一标识，注销时用 */
    val id: String

    /** 设置首页入口标题，同时也是面板页标题 */
    val title: String

    /** 设置首页入口的副标题 */
    val subtitle: String get() = ""

    /** 面板排序，数值大的在前 */
    val priority: Int get() = 100

    @Composable
    fun Content(host: HostUiContext, onBack: () -> Unit)
}

object SettingsPanelRegistry {

    private val panels = LinkedHashMap<String, SettingsPanelProvider>()

    private val _flow = MutableStateFlow<List<SettingsPanelProvider>>(emptyList())
    val flow: StateFlow<List<SettingsPanelProvider>> = _flow.asStateFlow()

    @Synchronized
    fun register(panel: SettingsPanelProvider) {
        panels[panel.id] = panel
        publish()
    }

    @Synchronized
    fun unregister(id: String) {
        panels.remove(id)
        publish()
    }

    @Synchronized
    fun unregisterAll() {
        panels.clear()
        publish()
    }

    @Synchronized
    fun snapshot(): List<SettingsPanelProvider> = panels.values.toList()

    private fun publish() {
        _flow.value = panels.values.sortedByDescending { it.priority }
    }
}
