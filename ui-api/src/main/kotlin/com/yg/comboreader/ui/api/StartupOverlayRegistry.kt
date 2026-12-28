package com.yg.comboreader.ui.api

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 启动后叠在主界面之上的插件内容。
 *
 * 主要给「启动后自动检查」这类场景用：插件自己决定要不要画一个弹窗，主界面只负责
 * 在顶层留出这一层。没有内容时不占位、不拦截点击，所以可以一直挂在主界面上。
 */
interface StartupOverlayProvider {

    /** 唯一标识，注销时用 */
    val id: String

    /** 多个启动叠层时的顺序，数值大的先画（在更上层） */
    val priority: Int get() = 100

    @Composable
    fun Overlay(host: HostUiContext)
}

object StartupOverlayRegistry {

    private val providers = LinkedHashMap<String, StartupOverlayProvider>()

    private val _flow = MutableStateFlow<List<StartupOverlayProvider>>(emptyList())
    val flow: StateFlow<List<StartupOverlayProvider>> = _flow.asStateFlow()

    @Synchronized
    fun register(provider: StartupOverlayProvider) {
        providers[provider.id] = provider
        publish()
    }

    @Synchronized
    fun unregister(id: String) {
        providers.remove(id)
        publish()
    }

    @Synchronized
    fun snapshot(): List<StartupOverlayProvider> = providers.values.toList()

    private fun publish() {
        _flow.value = providers.values.sortedByDescending { it.priority }
    }
}
