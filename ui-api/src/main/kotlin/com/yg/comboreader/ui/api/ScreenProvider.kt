package com.yg.comboreader.ui.api

import android.content.Context
import androidx.compose.runtime.Composable

/**
 * 宿主递给界面的运行时环境。
 *
 * 界面插件不持有任何宿主的全局状态，需要的东西一律从这里拿。
 */
data class HostUiContext(
    val appContext: Context,
    val hostVersion: String = "",
)

/**
 * 一块界面。宿主自身不实现任何具体界面，只负责把注册上来的 Screen 画出来。
 */
interface ScreenProvider {

    /** 唯一标识，注销时用 */
    val id: String

    /** 数值大的优先；宿主默认渲染最大的那块。 */
    val priority: Int

    val title: String

    @Composable
    fun Screen(host: HostUiContext)
}