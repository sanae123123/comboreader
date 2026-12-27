package com.yg.comboreader.ui.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 书架同步契约。
 *
 * 主界面不关心同步插件用 WebDAV、FTP 还是 SFTP：
 *  - 主页的同步按钮：已经配置好就调用 [syncNow]；
 *  - 没配好就通过 [settingsPanelId] 打开它在设置里注册的扩展面板。
 */
interface ShelfSyncProvider {

    /** 唯一标识，注销时用 */
    val id: String

    /** 同一时间只用一个同步插件时，数值大的优先 */
    val priority: Int get() = 100

    /** 远端是否已经配置好，可以直接同步 */
    val isConfigured: Boolean

    /** 设置首页里对应面板的 id；空字符串表示没有配置页 */
    val settingsPanelId: String get() = ""

    /** 触发一次同步；上一次还没跑完时由实现自己忽略 */
    fun syncNow()
}

/** 和 ScreenRegistry / ReaderRegistry 一个套路：插件 onLoad 注册、onUnload 注销。 */
object ShelfSyncRegistry {

    private val providers = LinkedHashMap<String, ShelfSyncProvider>()

    private val _flow = MutableStateFlow<List<ShelfSyncProvider>>(emptyList())
    val flow: StateFlow<List<ShelfSyncProvider>> = _flow.asStateFlow()

    @Synchronized
    fun register(provider: ShelfSyncProvider) {
        providers[provider.id] = provider
        publish()
    }

    @Synchronized
    fun unregister(id: String) {
        providers.remove(id)
        publish()
    }

    @Synchronized
    fun unregisterAll() {
        providers.clear()
        publish()
    }

    @Synchronized
    fun snapshot(): List<ShelfSyncProvider> = providers.values.toList()

    /** 当前优先使用的同步插件 */
    @Synchronized
    fun pick(): ShelfSyncProvider? = providers.values.maxByOrNull { it.priority }

    private fun publish() {
        _flow.value = providers.values.sortedByDescending { it.priority }
    }
}
