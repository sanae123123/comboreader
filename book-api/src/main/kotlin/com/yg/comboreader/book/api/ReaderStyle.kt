package com.yg.comboreader.book.api

/**
 * 阅读页的排版参数。
 *
 * 颜色 / 字号由界面按当前主题算好，经章节 JSON 接口交给阅读页脚本，由它写进
 * `#yg-live-style`；Kotlin 只负责把参数送过去，不在 Kotlin 里拼 HTML。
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
    /** 正文字体族：sans-serif / serif / monospace */
    val fontFamily: String = "sans-serif",
    /** 正文左右内边距，px */
    val horizontalPadding: Int = 18,
    /** 中文首行缩进两字 */
    val textIndent: Boolean = true,
    /** 正文结束后的留白，单位 vh（屏幕高度的百分比）：滚完这段到文档末尾就自动翻话 */
    val endBlankVh: Int = 75,
    /** 正文开始前的留白，单位 vh：往上滚进这段、到文档顶端就自动回上一话 */
    val topBlankVh: Int = 75,
    /** 给括号、引号、常见标点和数字上色 */
    val textColoring: Boolean = false,
    /** 着色色值，`#RRGGBB` */
    val textColoringColor: String = "",
    /** 给引号、括号等括起来的文字上色 */
    val textQuoteColoring: Boolean = false,
    /** 引号 / 括号内文字的颜色，`#RRGGBB` */
    val textQuoteColoringColor: String = "",
)
