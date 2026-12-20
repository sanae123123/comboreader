package com.yg.comboreader.plugin.reader

import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.List
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.yg.comboreader.book.api.Book
import com.yg.comboreader.book.api.BookContent
import com.yg.comboreader.book.api.BookLibrary
import com.yg.comboreader.book.api.BookServer
import com.yg.comboreader.book.api.Chapter
import com.yg.comboreader.book.api.ReaderStyle
import com.yg.comboreader.ui.api.PageTopBar
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 阅读页：一话一页。
 *
 * 分工：Kotlin 侧解析 epub / txt，经本机内嵌服务吐出一话的 HTML（走 HTTP 取图），
 * WebView 只负责渲染、缩放、滚动。
 *
 * 翻话规则：
 * - 一话末尾留了一段空白，读完正文继续往下翻是空白，翻过空白到顶不住了才换下一话
 * - 一话开头往上翻同样的余量，就回到上一话的末尾
 * - 点一下正文：顶栏 / 底栏弹出，再点一下收回
 */
@Composable
internal fun ReaderScreen(book: Book, onExit: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme

    val chaptersState = produceState<List<Chapter>?>(initialValue = null, book.id, book.filePath) {
        value = BookContent.chapters(context, book)
    }
    val chapters = chaptersState.value
    val total = chapters?.size ?: 0

    // 当前话号：进来先按已存进度落位
    var index by remember(book.id) { mutableIntStateOf(-1) }
    LaunchedEffect(chapters) {
        val list = chapters ?: return@LaunchedEffect
        if (index >= 0) return@LaunchedEffect
        index = if (list.isEmpty()) 0 else (book.progress * list.size).toInt().coerceIn(0, list.size - 1)
    }

    // 往回翻时，新的一话要直接停在末尾（接着往上读）
    var landAtBottom by remember { mutableStateOf(false) }
    // 换话时新一话从哪边滑进来：+1 从下方（下一话），-1 从上方（上一话），0 不播
    var enterFrom by remember { mutableIntStateOf(0) }
    var controlsVisible by remember { mutableStateOf(true) }
    var showToc by remember { mutableStateOf(false) }
    var fraction by remember(index) { mutableFloatStateOf(0f) }

    val style = remember(colors.background, colors.onBackground) {
        ReaderStyle(
            fontSizeSp = 17,
            lineHeight = 1.8f,
            background = colors.background.toHexString(),
            foreground = colors.onBackground.toHexString(),
            textIndent = true,
            // 上下留白按屏幕百分比给：滚完这段到边界就自动翻话
            endBlankVh = 75,
            topBlankVh = 75,
        )
    }

    val chapter = chapters?.getOrNull(index)

    val pageUrlState = produceState<String?>(initialValue = null, chapter, style, landAtBottom) {
        value = if (chapter == null) {
            null
        } else {
            val port = BookServer.ensureStarted(context)
            if (port <= 0) {
                null
            } else {
                BookServer.register(book)
                BookServer.chapterUrl(book, chapter, style, port, landAtBottom)
            }
        }
    }
    val pageUrl = pageUrlState.value

    DisposableEffect(book.id) {
        onDispose { BookServer.unregister(book.id) }
    }

    suspend fun saveProgress(fractionInChapter: Float) {
        if (total == 0 || index < 0) return
        val absolute = index + fractionInChapter
        BookLibrary.updateProgress(context, book.id, (absolute / total).coerceIn(0f, 1f))
    }

    // 滚动停下 700ms 写一次（fraction 一变就重启，天然防抖）
    LaunchedEffect(fraction, index, total) {
        if (total == 0 || index < 0) return@LaunchedEffect
        delay(700)
        saveProgress(fraction)
    }

    val saveAndExit: () -> Unit = {
        if (total > 0 && index >= 0) {
            val f = fraction
            scope.launch {
                val absolute = index + f
                BookLibrary.updateProgress(context, book.id, (absolute / total).coerceIn(0f, 1f))
                onExit()
            }
        } else {
            onExit()
        }
    }

    fun goTo(target: Int, bottom: Boolean) {
        if (total == 0) return
        val next = target.coerceIn(0, total - 1)
        if (next == index) return
        landAtBottom = bottom
        enterFrom = if (bottom) -1 else 1
        index = next
    }

    Surface(color = colors.background, modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars)) {
            when {
                chapters == null -> Centered { CircularProgressIndicator() }

                total == 0 -> Centered {
                    Text(
                        text = if (book.format.equals("pdf", true)) "PDF 阅读还没做" else "这本书解析不出章节",
                        fontSize = 14.sp,
                        color = colors.onSurfaceVariant,
                    )
                }

                pageUrl == null -> Centered {
                    Text(text = "阅读服务没起来", fontSize = 14.sp, color = colors.onSurfaceVariant)
                }

                else -> ReaderWebView(
                    url = pageUrl,
                    landAtBottom = landAtBottom,
                    enterFrom = enterFrom,
                    onFraction = { fraction = it },
                    onTap = { controlsVisible = !controlsVisible },
                    onPullPrev = { goTo(index - 1, bottom = true) },
                    onPullNext = { goTo(index + 1, bottom = false) },
                )
            }

            AnimatedVisibility(
                visible = controlsVisible,
                modifier = Modifier.align(Alignment.TopCenter),
                enter = fadeIn() + slideInVertically { -it },
                exit = fadeOut() + slideOutVertically { -it },
            ) {
                Surface(color = colors.background.copy(alpha = 0.97f), tonalElevation = 2.dp) {
                    PageTopBar(
                        title = book.title,
                        subtitle = chapter?.title,
                        onBack = saveAndExit,
                        actions = {
                            IconButton(onClick = { showToc = true }) {
                                Icon(
                                    imageVector = Icons.Filled.List,
                                    contentDescription = "目录",
                                    tint = colors.onBackground,
                                )
                            }
                        },
                    )
                }
            }

            AnimatedVisibility(
                visible = controlsVisible,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
            ) {
                ReaderBottomBar(
                    current = index,
                    total = total,
                    onPrev = { goTo(index - 1, bottom = true) },
                    onNext = { goTo(index + 1, bottom = false) },
                )
            }
        }
    }

    if (showToc && chapters != null) {
        val listState = rememberLazyListState()
        LaunchedEffect(showToc) { if (index >= 0) listState.scrollToItem(index) }
        AlertDialog(
            onDismissRequest = { showToc = false },
            confirmButton = { TextButton(onClick = { showToc = false }) { Text("关闭") } },
            title = { Text("目录 · 共 ${chapters.size} 话") },
            text = {
                LazyColumn(state = listState, modifier = Modifier.heightIn(max = 420.dp)) {
                    items(chapters) { c ->
                        val selected = c.index == index
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    landAtBottom = false
                                    enterFrom = 0
                                    index = c.index
                                    showToc = false
                                }
                                .padding(start = (c.depth * 16).dp, end = 0.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = c.title,
                                fontSize = if (c.depth == 0) 13.sp else 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = if (c.depth == 0 || selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = when {
                                    selected -> colors.primary
                                    c.depth == 0 -> colors.onSurfaceVariant
                                    else -> colors.onSurface
                                },
                                modifier = Modifier.weight(1f),
                            )
                            when {
                                selected -> Text(text = "在读", fontSize = 11.sp, color = colors.primary)
                                c.chars > 0 -> Text(
                                    text = if (c.chars >= 1000) "${c.chars / 1000}千字" else "${c.chars}字",
                                    fontSize = 11.sp,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
        )
    }
}

/**
 * 纯渲染容器：JS 关掉、缩放打开、背景透明。
 *
 * 滚到顶/底后再顺着方向拽一段，就通知上层换话 —— 末尾那段空白就是给这个手势留的余量。
 */
@Composable
private fun ReaderWebView(
    url: String,
    landAtBottom: Boolean,
    enterFrom: Int,
    onFraction: (Float) -> Unit,
    onTap: () -> Unit,
    onPullPrev: () -> Unit,
    onPullNext: () -> Unit,
) {
    val currentFraction by rememberUpdatedState(onFraction)
    val currentTap by rememberUpdatedState(onTap)
    val currentPrev by rememberUpdatedState(onPullPrev)
    val currentNext by rememberUpdatedState(onPullNext)
    val currentEnterFrom by rememberUpdatedState(enterFrom)

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            BookWebView(ctx).apply {
                this.onFraction = { currentFraction(it) }
                this.onTap = { currentTap() }
                this.onPullPrev = { currentPrev() }
                this.onPullNext = { currentNext() }
            }
        },
        update = { view ->
            view.onFraction = { currentFraction(it) }
            view.onTap = { currentTap() }
            view.onPullPrev = { currentPrev() }
            view.onPullNext = { currentNext() }
            view.landAtBottomNextLoad = landAtBottom
            if (view.tag != url) {
                view.tag = url
                view.pendingEnter = currentEnterFrom
                view.loadUrl(url)
            }
        },
    )
}

private class BookWebView(context: Context) : WebView(context) {

    var onFraction: ((Float) -> Unit)? = null
    var onTap: (() -> Unit)? = null
    var onPullPrev: (() -> Unit)? = null
    var onPullNext: (() -> Unit)? = null
    var landAtBottomNextLoad: Boolean = false

    /** 新一话进页方向：+1 从下方滑上来，-1 从上方滑下来，0 不播 */
    var pendingEnter: Int = 0

    /** 一次通知只换一次话：从收到通知到新页面加载完，中间的重复通知全部丢掉 */
    private var flipPending = false
    private val decelerate = android.view.animation.DecelerateInterpolator()

    /** 页面脚本调上来的入口：翻到边界 + 继续拽够距离，由它来喊换话 */
    private inner class EdgeBridge {
        @android.webkit.JavascriptInterface
        fun state(msg: String) {
            android.util.Log.i("YGRDR", msg)
        }

        @android.webkit.JavascriptInterface
        fun edge(direction: Int) {
            android.util.Log.i("YGRDR", "edge $direction")
            post {
                if (flipPending) return@post
                val next = if (direction > 0) onPullNext else if (direction < 0) onPullPrev else null
                // 先把页面自己的翻页进度清掉，再换话；没有下一话时也要清，不然位移会一直累着
                resetFlipState()
                if (next == null) return@post
                flipPending = true
                next.invoke()
            }
        }
    }

    /** 让页面把翻页进度复位：位移归零、状态锁上，直到下一次 touchstart。 */
    private fun resetFlipState() {
        runCatching { evaluateJavascript("window.__ygReset&&window.__ygReset()", null) }
    }

    private val tapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            onTap?.invoke()
            return false
        }
    })

    init {
        settings.apply {
            // 边界判定和越界位移都交给页面脚本，所以得开 JS；数据仍然全由 Kotlin 生成
            javaScriptEnabled = true
            loadsImagesAutomatically = true
            blockNetworkImage = false
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            setUseWideViewPort(true)
            setLoadWithOverviewMode(false)
            textZoom = 100
        }
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        addJavascriptInterface(EdgeBridge(), "YGBridge")

        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                landAtBottomNextLoad = false
                view.post {
                    // 新页面天然是干净的，这里是解锁点；落点由页面脚本自己做（见 edgeScript）
                    flipPending = false
                    dispatchFraction()
                    playEnter()
                    view.postDelayed({ dispatchFraction() }, 260)
                }
            }
        }

        setOnTouchListener { _, event ->
            // 只借这层做「点一下弹/收」的判定，滚动和翻页全靠页面自己
            tapDetector.onTouchEvent(event)
            false
        }
    }

    /** 新一话从边缘滑进来，接住页面里刚翻出去的那一段。 */
    internal fun playEnter() {
        val direction = pendingEnter
        pendingEnter = 0
        if (direction == 0) return
        val h = height.toFloat()
        if (h <= 0f) return
        translationY = if (direction > 0) h else -h
        animate().translationY(0f).setDuration(240).setInterpolator(decelerate).start()
        // 保险：动画被打断时别把整页留在位移状态
        postDelayed({ if (translationY != 0f) translationY = 0f }, 420)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        dispatchFraction()
    }

    internal fun dispatchFraction() {
        val max = (computeVerticalScrollRange() - computeVerticalScrollExtent()).coerceAtLeast(0)
        val offset = computeVerticalScrollOffset()
        onFraction?.invoke(if (max <= 0) 0f else (offset.toFloat() / max).coerceIn(0f, 1f))
    }
}

@Composable
private fun ReaderBottomBar(
    current: Int,
    total: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    val shown = (current + 1).coerceIn(1, total.coerceAtLeast(1))
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onPrev, enabled = current > 0) {
                Icon(Icons.Filled.KeyboardArrowLeft, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("上一话", fontSize = 13.sp)
            }
            Text(
                text = "$shown / $total · ${(shown * 100 / total.coerceAtLeast(1))}%",
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onNext, enabled = current < total - 1) {
                Text("下一话", fontSize = 13.sp)
                Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

private fun Color.toHexString(): String = String.format("#%06X", 0xFFFFFF and toArgb())