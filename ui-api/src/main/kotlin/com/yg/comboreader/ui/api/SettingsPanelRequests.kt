package com.yg.comboreader.ui.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 跨插件请求打开设置里的某个扩展面板。
 *
 * 例如启动后的更新弹窗点「查看更新」时，更新插件只需要 [open] 自己的面板 id；
 * 主界面会切到设置页、处理请求，然后 [consume] 掉。用 StateFlow 而不是一次性 Event，
 * 这样主界面还没组合好时发出的请求也不会丢。
 */
object SettingsPanelRequests {

    private val _panelId = MutableStateFlow<String?>(null)
    val panelId: StateFlow<String?> = _panelId.asStateFlow()

    fun open(panelId: String) {
        val id = panelId.trim()
        if (id.isNotEmpty()) _panelId.value = id
    }

    fun consume(panelId: String) {
        if (_panelId.value == panelId) _panelId.value = null
    }
}
