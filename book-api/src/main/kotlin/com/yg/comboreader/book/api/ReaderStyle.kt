package com.yg.comboreader.book.api

/**
 * 阅读页的排版参数。
 *
 * 颜色 / 字号由界面按当前主题算好后交给 [BookContent.chapterHtml]，
 * 由 Kotlin 侧拼进 HTML 的 `<style>` 里 —— WebView 只负责把这份文档画出来，
 * 不参与任何解析、取资源、算样式的活。
 */
data class ReaderStyle(
    /** 正文字号，px（WebView 里 1px = 1dp 的观感，配合 viewport 缩放） */
    val fontSizeSp: Int = 17,
    /** 行高倍数 */
    val lineHeight: Float = 1.8f,
    /** 背景色，`#RRGGBB` */
    val background: String = "#FFFBFE",
    /** 正文色，`#RRGGBB` */
    val foreground: String = "#1C1B1F",
    /** 中文首行缩进两字 */
    val textIndent: Boolean = true,
    /** 正文结束后的留白，单位 vh（屏幕高度的百分比）：滚完这段到文档末尾就自动翻话 */
    val endBlankVh: Int = 75,
    /** 正文开始前的留白，单位 vh：往上滚进这段、到文档顶端就自动回上一话 */
    val topBlankVh: Int = 75,
)