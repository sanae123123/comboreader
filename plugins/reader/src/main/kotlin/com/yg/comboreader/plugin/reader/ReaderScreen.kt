package com.yg.comboreader.plugin.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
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
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/** 外壳页加载完这么久还没等到脚本的 ready()，就当它已经就绪，别把翻页锁死。 */
private const val PAGE_READY_TIMEOUT_MS = 8000L

/**
 * 阅读页：一话一页。
 *
 * 分工：Kotlin 侧解析 epub / txt，经本机内嵌服务提供阅读页静态文件（由阅读器插件自己提供）、
 * 正文 JSON 接口和图片资源；WebView 加载静态外壳，页面脚本取正文、套样式、算落点。
 *
 * 翻话规则：
 * - 一话末尾留了一段空白，读完正文继续往下翻是空白，翻过空白到顶不住了才换下一话
 * - 一话开头往上翻同样的余量，就回到上一话的末尾
 * - 点一下正文：顶栏 / 底栏弹出，再点一下收回
 *
 * 界面参考了成熟阅读器的功能划分，但颜色、形状、控件全部跟着本应用的 Material 主题：
 * 顶栏（退出 / 书签 / 搜索 / 设置）、底栏（翻话 + 话内进度）、底部面板
 * （目录 / 书签 / 全文搜索 / 阅读设置）。
 */
@Composable
internal fun ReaderScreen(book: Book, onExit: () -> Unit, initialChapter: Int? = null) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme

    var settings by remember(book.id) { mutableStateOf(ReaderSettingsStore.load(context)) }

    // 同步插件可能在本页打开期间把远端的阅读显示设置写到本机，这里跟着刷新
    DisposableEffect(book.id) {
        val prefs = context.applicationContext
            .getSharedPreferences("combo_reader_display", Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            settings = ReaderSettingsStore.load(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val readingBackground = remember(settings.background, colors.background) {
        readerColorOrNull(settings.background) ?: colors.background
    }
    val readingForeground = remember(settings.foreground, colors.onBackground) {
        readerColorOrNull(settings.foreground) ?: colors.onBackground
    }
    val textColoringColor = remember(settings.textColoring, readingBackground) {
        if (settings.textColoring) readerTextColoringColor(readingBackground) else ""
    }
    val textQuoteColoringColor = remember(settings.textQuoteColoring, readingBackground) {
        if (settings.textQuoteColoring) readerQuoteColoringColor(readingBackground) else ""
    }
    val style = remember(settings, readingBackground, readingForeground) {
        ReaderStyle(
            fontSizeSp = settings.fontSizeSp,
            lineHeight = settings.lineHeight,
            background = readingBackground.toHexString(),
            foreground = readingForeground.toHexString(),
            fontFamily = settings.fontFamily,
            horizontalPadding = settings.horizontalPadding,
            textIndent = settings.textIndent,
            // 上下留白按屏幕百分比给：滚完这段到边界就自动翻话
            endBlankVh = 75,
            topBlankVh = 75,
            textColoring = settings.textColoring,
            textColoringColor = textColoringColor,
            textQuoteColoring = settings.textQuoteColoring,
            textQuoteColoringColor = textQuoteColoringColor,
        )
    }

    // 深色阅读主题时把状态栏 / 导航栏图标翻成浅色，退出阅读页再还原。
    DisposableEffect(readingBackground) {
        val window = context.findActivity()?.window
        if (window == null) {
            onDispose {}
        } else {
            val controller = WindowCompat.getInsetsController(window, view)
            val previousStatus = controller.isAppearanceLightStatusBars
            val previousNavigation = controller.isAppearanceLightNavigationBars
            val lightBackground = (
                0.299f * readingBackground.red +
                    0.587f * readingBackground.green +
                    0.114f * readingBackground.blue
                ) > 0.5f
            controller.isAppearanceLightStatusBars = lightBackground
            controller.isAppearanceLightNavigationBars = lightBackground
            onDispose {
                controller.isAppearanceLightStatusBars = previousStatus
                controller.isAppearanceLightNavigationBars = previousNavigation
            }
        }
    }

    // 阅读页全屏：藏掉状态栏和导航栏，边缘滑动只临时唤出；退出阅读页再恢复。
    // 从面板 / 其它窗口回来会重新拿到焦点，这里顺手再藏一次，避免系统把栏又放出来。
    DisposableEffect(Unit) {
        val window = context.findActivity()?.window
        if (window == null) {
            onDispose {}
        } else {
            val controller = WindowCompat.getInsetsController(window, view)
            val previousBehavior = controller.systemBarsBehavior
            val hideBars = {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hideBars()
            val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                if (hasFocus) hideBars()
            }
            view.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
            onDispose {
                view.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
                controller.systemBarsBehavior = previousBehavior
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    val chaptersState = produceState<List<Chapter>?>(initialValue = null, book.id, book.filePath) {
        value = BookContent.chapters(context, book)
    }
    val chapters = chaptersState.value
    val total = chapters?.size ?: 0

    // 当前话号：进来先按已存进度落位；从详情页点章节进来时按 initialChapter 落位
    var index by remember(book.id, initialChapter) { mutableIntStateOf(-1) }
    // 重进时还原到本话内的哪个位置（可滚高度比例），<0 表示按默认落点（正文第一行）
    var startFraction by remember(book.id, initialChapter) { mutableFloatStateOf(-1f) }
    // 从详情页点某一章进来：章节是从开头读，WebView 还没报位置时也要先把进度记上
    var pendingInitialReport by remember(book.id, initialChapter) {
        mutableStateOf(initialChapter != null)
    }

    // 往回翻时，新的一话要直接停在末尾（接着往上读）
    var landAtBottom by remember { mutableStateOf(false) }
    // 换话时新一话从哪边滑进来：+1 从下方（下一话），-1 从上方（上一话），0 不播
    var enterFrom by remember { mutableIntStateOf(0) }
    var controlsVisible by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf<ReaderPanel?>(null) }
    var pendingTextJump by remember { mutableStateOf<PendingTextJump?>(null) }
    var fraction by remember(index) { mutableFloatStateOf(0f) }
    // 这一话的 WebView 真正报过一次位置之后才算数，免得换话瞬间拿 0 把存好的位置冲掉
    var reported by remember(index) { mutableStateOf(false) }

    val webViewHolder = remember { WebViewHolder() }
    val tts = remember { ReaderTtsHub.get(context) }
    val readingAloud by tts.speaking.collectAsState()
    val ttsCurrentLine by tts.currentLine.collectAsState()
    val ttsLines by tts.lines.collectAsState()
    val ttsNowPlaying by tts.nowPlaying.collectAsState()
    DisposableEffect(tts) {
        tts.onError = { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
        // 朗读引擎是全进程共享的，退出阅读页不释放：前台播放服务会接着播
        onDispose { tts.onError = null }
    }
    // 书 / 话真的变了才停；只是退出再回到同一本书同一话时，后台朗读继续
    LaunchedEffect(index) {
        if (index < 0) return@LaunchedEffect
        val now = tts.nowPlaying.value
        if (now != null && (now.bookId != book.id || now.chapterIndex != index)) {
            tts.stop()
        }
    }
    // 朗读到哪一句，正文页就滚到哪一句并高亮；完整停止（nowPlaying 为空）才清掉
    val ttsHighlight = remember(ttsNowPlaying, ttsLines, ttsCurrentLine, index, book.id) {
        val now = ttsNowPlaying
        if (now != null && now.bookId == book.id && now.chapterIndex == index && ttsLines.isNotEmpty()) {
            val safe = ttsCurrentLine.coerceIn(0, ttsLines.lastIndex)
            val total = ttsLines.sumOf { it.length }
            val before = ttsLines.subList(0, safe).sumOf { it.length }
            ReadingHighlight(
                lineText = ttsLines[safe],
                startFraction = if (total > 0) before.toFloat() / total else 0f,
            )
        } else {
            null
        }
    }
    // 音量键翻页：阅读设置里打开后，音量上 = 上一页、音量下 = 下一页。
    // 挂在 Activity 的 Window.Callback 上拦（WebView 拿着焦点时 Compose 收不到按键），
    // 只吃音量键，其它按键原样交回；面板开着时不拦，让音量键照常调音量。
    val volumePagingEnabled by rememberUpdatedState(settings.volumeKeyPaging)
    val volumeSheetOpen by rememberUpdatedState(panel != null)
    DisposableEffect(context) {
        val window = context.findActivity()?.window
        val base = window?.callback
        if (window == null || base == null) {
            onDispose {}
        } else {
            val wrapper = VolumeKeyCallback(base) { event ->
                val code = event.keyCode
                if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) {
                    false
                } else if (!volumePagingEnabled || volumeSheetOpen) {
                    false
                } else {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        val dir = if (code == KeyEvent.KEYCODE_VOLUME_UP) -1 else 1
                        webViewHolder.view?.turnPage(dir)
                    }
                    // 抬起 / 长按连发也吃掉，否则会漏出去把媒体音量改了
                    true
                }
            }
            window.callback = wrapper
            onDispose {
                if (window.callback === wrapper) window.callback = base
            }
        }
    }

    var bookmarks by remember(book.id) {
        mutableStateOf(ReaderBookmarkStore.load(context, book.id))
    }
    var sliderDragging by remember { mutableStateOf(false) }
    var sliderValue by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(chapters, initialChapter) {
        val list = chapters ?: return@LaunchedEffect
        if (index >= 0 || list.isEmpty()) return@LaunchedEffect
        if (initialChapter != null) {
            // 详情页章节行点进来：直接落在那一章开头
            index = initialChapter.coerceIn(0, list.size - 1)
            startFraction = -1f
            return@LaunchedEffect
        }
        // 进度 = 话号 + 话内比例。拆出话号，也拆出话内比例 —— 以前只看话号，
        // 重进永远回到这一话开头，章中读到一半的位置就丢了。
        val absolute = (book.progress * list.size).coerceIn(0f, list.size.toFloat())
        val i = absolute.toInt().coerceIn(0, list.size - 1)
        index = i
        val f = absolute - i
        startFraction = if (f > 0.004f) f.coerceAtMost(0.999f) else -1f
    }

    LaunchedEffect(index, total) {
        if (pendingInitialReport && index >= 0 && total > 0) {
            pendingInitialReport = false
            reported = true
        }
    }

    LaunchedEffect(fraction, index) {
        if (!sliderDragging) sliderValue = fraction
    }

    val chapter = chapters?.getOrNull(index)

    // 注意：style 不放进 produceState 的 key。改字号 / 主题时只通过 JS 覆盖当前文档，
    // 不重载整章；等翻到下一话再按最新 style 生成 HTML。这样进度和阅读位置都不会丢。
    val pageUrlState = produceState<String?>(
        initialValue = null, chapter, landAtBottom, startFraction,
    ) {
        value = if (chapter == null) {
            null
        } else {
            val port = BookServer.ensureStarted(context)
            if (port <= 0) {
                null
            } else {
                BookServer.register(book)
                BookServer.chapterUrl(book, chapter, style, port, landAtBottom, startFraction)
            }
        }
    }
    val pageUrl = pageUrlState.value

    suspend fun saveProgress(fractionInChapter: Float) {
        if (total == 0 || index < 0) return
        val absolute = index + fractionInChapter
        val p = (absolute / total).coerceIn(0f, 1f)
        android.util.Log.i("YGRDR", "save idx=$index frac=$fractionInChapter p=$p")
        BookLibrary.updateProgress(context, book.id, p)
    }

    // 滚动停下 700ms 写一次（fraction 一变就重启，天然防抖）
    LaunchedEffect(fraction, index, total, reported) {
        if (total == 0 || index < 0 || !reported) return@LaunchedEffect
        delay(700)
        saveProgress(fraction)
    }

    // 离开阅读页（顶栏返回 / 系统返回手势 / 切书）都要把当前位置落盘，不等 700ms 防抖
    val latestTotal by rememberUpdatedState(total)
    val latestIndex by rememberUpdatedState(index)
    val latestFraction by rememberUpdatedState(fraction)
    val latestReported by rememberUpdatedState(reported)
    DisposableEffect(book.id) {
        onDispose {
            val t = latestTotal
            val i = latestIndex
            if (t > 0 && i >= 0 && latestReported) {
                val p = ((i + latestFraction) / t).coerceIn(0f, 1f)
                android.util.Log.i("YGRDR", "exit idx=$i frac=$latestFraction p=$p")
                val app = context.applicationContext
                CoroutineScope(Dispatchers.IO).launch {
                    BookLibrary.updateProgress(app, book.id, p)
                }
            }
            BookServer.unregister(book.id)
        }
    }

    val saveAndExit: () -> Unit = {
        // 新一话还没加载完就退出：别拿 0 覆盖掉上次存的位置
        if (total > 0 && index >= 0 && reported) {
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

    fun goTo(target: Int, bottom: Boolean): Boolean {
        if (total == 0) return false
        val next = target.coerceIn(0, total - 1)
        // 到了第一话再往前 / 最后一话再往后：这一下没有换话，必须让调用方知道，
        // 否则它设上的 flipPending 等不到新页面的 ready()，会把这页永久锁死
        if (next == index) return false
        pendingTextJump = null
        landAtBottom = bottom
        enterFrom = if (bottom) -1 else 1
        startFraction = -1f
        index = next
        return true
    }

    /** 目录 / 书签 / 搜索结果跳转：同一话直接滚过去，换话就按给定落点加载。 */
    fun jumpToChapter(target: Int, fractionInChapter: Float) {
        if (total == 0) return
        val next = target.coerceIn(0, total - 1)
        panel = null
        pendingTextJump = null
        if (next == index) {
            val view = webViewHolder.view
            if (fractionInChapter >= 0f) {
                if (view != null) view.jumpToFraction(fractionInChapter)
                else startFraction = fractionInChapter
            } else {
                if (view != null) view.jumpToContentStart()
                else startFraction = -1f
            }
            return
        }
        landAtBottom = false
        enterFrom = 0
        startFraction = fractionInChapter
        index = next
    }

    /** 搜索命中：fraction 是正文里的字符比例，新一话加载完后用 DOM 文本节点定位。 */
    fun jumpToText(target: Int, textFraction: Float) {
        if (total == 0) return
        val next = target.coerceIn(0, total - 1)
        panel = null
        pendingTextJump = null
        if (next == index) {
            webViewHolder.view?.jumpToTextFraction(textFraction)
            return
        }
        landAtBottom = false
        enterFrom = 0
        startFraction = -1f
        pendingTextJump = PendingTextJump(next, textFraction)
        index = next
    }

    val currentBookmark = bookmarks.firstOrNull {
        it.chapterIndex == index && abs(it.fraction - fraction) < 0.02f
    }

    fun toggleBookmark() {
        val currentChapter = chapters?.getOrNull(index) ?: return
        val existing = currentBookmark
        if (existing != null) {
            val updated = bookmarks.filterNot { it.id == existing.id }
            bookmarks = updated
            ReaderBookmarkStore.save(context, book.id, updated)
            Toast.makeText(context, "已移除书签", Toast.LENGTH_SHORT).show()
        } else {
            val bookmark = ReaderBookmark(
                id = UUID.randomUUID().toString(),
                chapterIndex = index,
                chapterTitle = currentChapter.title,
                fraction = fraction,
                overallProgress = if (total > 0) ((index + fraction) / total).coerceIn(0f, 1f) else 0f,
                createdAt = System.currentTimeMillis(),
            )
            val updated = (bookmarks + bookmark).sortedWith(
                compareBy<ReaderBookmark> { it.chapterIndex }.thenBy { it.fraction },
            )
            bookmarks = updated
            ReaderBookmarkStore.save(context, book.id, updated)
            Toast.makeText(context, "已添加书签", Toast.LENGTH_SHORT).show()
        }
    }

    val removeBookmark: (ReaderBookmark) -> Unit = { bookmark ->
        val updated = bookmarks.filterNot { it.id == bookmark.id }
        bookmarks = updated
        ReaderBookmarkStore.save(context, book.id, updated)
    }

    val overallPercent = if (total == 0 || index < 0) {
        0
    } else {
        (((index + fraction) / total) * 100f).roundToInt().coerceIn(0, 100)
    }

    Surface(color = readingBackground, modifier = Modifier.fillMaxSize()) {
        // 状态栏和导航栏已经藏掉，阅读区铺满整屏；只避开刘海 / 挖孔。
        // 用 displayCutout 而不是 systemBars：边缘滑动临时唤出系统栏时正文不会被挤一下。
        Box(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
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
                    style = style,
                    enterFrom = enterFrom,
                    viewHolder = webViewHolder,
                    readingHighlight = ttsHighlight,
                    pendingTextFraction = pendingTextJump
                        ?.takeIf { it.chapterIndex == index }
                        ?.fraction,
                    onTextJumpApplied = { pendingTextJump = null },
                    onFraction = { fraction = it; reported = true },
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
                ReaderTopBar(
                    bookTitle = book.title,
                    chapterTitle = chapter?.title,
                    bookmarked = currentBookmark != null,
                    onBack = saveAndExit,
                    onToggleBookmark = ::toggleBookmark,
                    onSearch = { panel = ReaderPanel.Search },
                    onSettings = { panel = ReaderPanel.Settings },
                )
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
                    fraction = fraction,
                    overallPercent = overallPercent,
                    sliderValue = sliderValue,
                    onSliderChange = {
                        sliderDragging = true
                        sliderValue = it
                    },
                    onSliderFinished = {
                        sliderDragging = false
                        if (webViewHolder.view?.jumpToFraction(sliderValue) != true) {
                            sliderValue = fraction
                        }
                    },
                    onOpenContents = { panel = ReaderPanel.Contents },
                    onOpenBookmarks = { panel = ReaderPanel.Bookmarks },
                    onOpenRead = { panel = ReaderPanel.Read },
                    readingAloud = readingAloud,
                    onPrev = { goTo(index - 1, bottom = true) },
                    onNext = { goTo(index + 1, bottom = false) },
                )
            }

        }
    }

    panel?.let { currentPanel ->
        ReaderToolSheet(
            panel = currentPanel,
            onSelectPanel = { panel = it },
            onDismiss = { panel = null },
            book = book,
            chapters = chapters.orEmpty(),
            currentChapter = index,
            settings = settings,
            onSettingsChange = { newSettings ->
                settings = newSettings
                ReaderSettingsStore.save(context, newSettings)
            },
            bookmarks = bookmarks,
            onJump = ::jumpToChapter,
            onJumpText = ::jumpToText,
            onRemoveBookmark = removeBookmark,
            onSeekText = { fraction ->
                // 歌词点句：面板保持打开，只把正文滚到这一句（换章跳转走 onJumpText）
                if (webViewHolder.view?.jumpToTextFraction(fraction) != true) {
                    // 正文还没就绪：先记下来，等 ready 时再落位
                    pendingTextJump = PendingTextJump(index, fraction)
                }
            },
            tts = tts,
        )
    }
}

/** 把 WebView 实例递出去给底栏进度条用；Compose 持有的只有这个壳。 */
private class WebViewHolder {
    var view: BookWebView? = null
}

/** 等新一话加载完后，再按正文字符比例落位的搜索命中。 */
private data class PendingTextJump(
    val chapterIndex: Int,
    val fraction: Float,
)

/** 朗读时正文页要跟随高亮的句子：文本本身 + 它在正文里的起始比例（用来在重句时挑对位置）。 */
private data class ReadingHighlight(
    val lineText: String,
    val startFraction: Float,
)

@Composable
private fun ReaderTopBar(
    bookTitle: String,
    chapterTitle: String?,
    bookmarked: Boolean,
    onBack: () -> Unit,
    onToggleBookmark: () -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.surface.copy(alpha = 0.97f),
        tonalElevation = 3.dp,
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .blockUnderlyingTouches()
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "退出阅读",
                    tint = colors.onSurface,
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 2.dp),
            ) {
                Text(
                    text = bookTitle,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = colors.onSurface,
                )
                if (!chapterTitle.isNullOrBlank()) {
                    Text(
                        text = chapterTitle,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }
            IconButton(onClick = onToggleBookmark) {
                Icon(
                    imageVector = if (bookmarked) Icons.Filled.Star else Icons.Outlined.Star,
                    contentDescription = if (bookmarked) "移除书签" else "添加书签",
                    tint = if (bookmarked) colors.primary else colors.onSurfaceVariant,
                )
            }
            IconButton(onClick = onSearch) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = "全书搜索",
                    tint = colors.onSurfaceVariant,
                )
            }
            IconButton(onClick = onSettings) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = "阅读设置",
                    tint = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ReaderBottomBar(
    current: Int,
    total: Int,
    fraction: Float,
    overallPercent: Int,
    sliderValue: Float,
    readingAloud: Boolean,
    onSliderChange: (Float) -> Unit,
    onSliderFinished: () -> Unit,
    onOpenContents: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenRead: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = colors.surface.copy(alpha = 0.97f),
        tonalElevation = 3.dp,
        shadowElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .blockUnderlyingTouches()
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Column(modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onPrev, enabled = current > 0) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = "上一话",
                        tint = if (current > 0) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.35f),
                    )
                }
                Slider(
                    value = sliderValue.coerceIn(0f, 1f),
                    onValueChange = onSliderChange,
                    onValueChangeFinished = onSliderFinished,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onNext, enabled = current in 0 until total - 1) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "下一话",
                        tint = if (current in 0 until total - 1) colors.onSurface
                        else colors.onSurfaceVariant.copy(alpha = 0.35f),
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 2.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                ReaderBarAction(
                    label = "目录",
                    icon = Icons.AutoMirrored.Filled.List,
                    onClick = onOpenContents,
                )
                ReaderBarAction(
                    label = "书签",
                    icon = ReaderBarIcons.Bookmark,
                    onClick = onOpenBookmarks,
                )
                ReaderBarAction(
                    label = "朗读",
                    icon = Icons.Filled.PlayArrow,
                    onClick = onOpenRead,
                    active = readingAloud,
                )
                Text(
                    text = "话内 ${(fraction * 100).roundToInt().coerceIn(0, 100)}% · 全书 $overallPercent%",
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** 底栏上的图文按钮：图标 + 文字，目录 / 书签 / 朗读共用一个样式，active 时用主题色。 */
@Composable
private fun ReaderBarAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
    active: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val tint = when {
        active -> colors.primary
        enabled -> colors.onSurfaceVariant
        else -> colors.onSurfaceVariant.copy(alpha = 0.38f)
    }
    TextButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        modifier = Modifier.height(28.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(3.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            color = tint,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * 底栏专用的两个图标：暂停和书签。
 * Material 核心图标包里没有，直接用 path 画；颜色交给 Icon 的 tint 统一处理。
 */
internal object ReaderBarIcons {
    val Pause: ImageVector = ImageVector.Builder(
        name = "ReaderPause",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(6f, 19f)
            horizontalLineTo(10f)
            verticalLineTo(5f)
            horizontalLineTo(6f)
            close()
            moveTo(14f, 19f)
            horizontalLineTo(18f)
            verticalLineTo(5f)
            horizontalLineTo(14f)
            close()
        }
    }.build()

    val Bookmark: ImageVector = ImageVector.Builder(
        name = "ReaderBookmark",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(17f, 3f)
            horizontalLineTo(7f)
            curveToRelative(-1.1f, 0f, -1.99f, 0.9f, -1.99f, 2f)
            lineTo(5f, 21f)
            lineToRelative(7f, -3f)
            lineToRelative(7f, 3f)
            verticalLineTo(5f)
            curveToRelative(0f, -1.1f, -0.9f, -2f, -2f, -2f)
            close()
        }
    }.build()
}

/**
 * 纯渲染容器：缩放打开、背景透明。
 *
 * 正文由页面脚本取 JSON 渲染；滚到顶/底后再顺着方向拽一段，脚本就通过 JS 桥通知上层换话 ——
 * 末尾那段空白就是给这个手势留的余量。页面渲染完会调 ready()，Kotlin 等它再解锁交互。
 */
@Composable
private fun ReaderWebView(
    url: String,
    style: ReaderStyle,
    enterFrom: Int,
    viewHolder: WebViewHolder,
    readingHighlight: ReadingHighlight?,
    pendingTextFraction: Float?,
    onTextJumpApplied: () -> Unit,
    onFraction: (Float) -> Unit,
    onTap: () -> Unit,
    onPullPrev: () -> Boolean,
    onPullNext: () -> Boolean,
) {
    val currentFraction by rememberUpdatedState(onFraction)
    val currentTap by rememberUpdatedState(onTap)
    val currentPrev by rememberUpdatedState(onPullPrev)
    val currentNext by rememberUpdatedState(onPullNext)
    val currentEnterFrom by rememberUpdatedState(enterFrom)
    val currentOnTextJumpApplied by rememberUpdatedState(onTextJumpApplied)

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            BookWebView(ctx).apply {
                viewHolder.view = this
                this.onFraction = { currentFraction(it) }
                this.onTap = { currentTap() }
                this.onPullPrev = { currentPrev() }
                this.onPullNext = { currentNext() }
                this.onTextJumpApplied = { currentOnTextJumpApplied() }
            }
        },
        update = { view ->
            view.onFraction = { currentFraction(it) }
            view.onTap = { currentTap() }
            view.onPullPrev = { currentPrev() }
            view.onPullNext = { currentNext() }
            view.onTextJumpApplied = { currentOnTextJumpApplied() }
            view.pendingTextJump = pendingTextFraction
            view.setReadingHighlight(readingHighlight)
            if (view.tag != url) {
                view.tag = url
                view.pendingEnter = currentEnterFrom
                view.pageReady = false
                view.loadUrl(url)
            }
            view.setReaderStyle(style)
        },
    )
}

private class BookWebView(context: Context) : WebView(context) {

    var onFraction: ((Float) -> Unit)? = null
    var onTap: (() -> Unit)? = null
    var onPullPrev: (() -> Boolean)? = null
    var onPullNext: (() -> Boolean)? = null
    var onTextJumpApplied: (() -> Unit)? = null

    /** 新一话进页方向：+1 从下方滑上来，-1 从上方滑下来，0 不播 */
    var pendingEnter: Int = 0

    /** 一次通知只换一次话：从收到通知到新页面加载完，中间的重复通知全部丢掉 */
    private var flipPending = false

    /** 当前这一页加载完了没有：加载途中触发的滚动位置属于旧文档，不往上上报 */
    internal var pageReady: Boolean = false

    /** 每次换页递增：页面脚本 / onPageFinished 的迟到回调靠它认领自己那一页 */
    private var pageGeneration = 0

    /** 页面脚本一直没回调 ready() 时的保险丝 */
    private var readyFallback: Runnable? = null

    private var readerStyle: ReaderStyle? = null

    /** 新一话加载完后要执行的搜索命中落点；由 Composable 在章节切换时放进来的。 */
    var pendingTextJump: Float? = null

    /** 朗读正在读的句子：正文页跟着滚并高亮，null 表示清除 */
    private var readingHighlight: ReadingHighlight? = null

    /** 加载没能走到 onPageFinished 时的保险丝，免得这个锁一直锁着 */
    private val flipWatchdog = Runnable { flipPending = false }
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
                // 页面脚本的 fired 已经在 notify 里锁上了；这里不再回注 __ygReset，
                // 那一步是异步 JS，跑在新文档上会把新页也锁死（连续翻话就断了）
                if (next == null) return@post
                // 只有真的换话了才上锁：到头了就这一下没走成，锁着不放会把这一页废掉
                val moved = next.invoke()
                if (!moved) return@post
                flipPending = true
                removeCallbacks(flipWatchdog)
                postDelayed(flipWatchdog, 4000)
            }
        }

        /** 页面脚本取正文失败 / 跑不起来：记一笔，并解锁当前页，别让翻页一直等 ready() */
        @android.webkit.JavascriptInterface
        fun error(msg: String) {
            android.util.Log.w("YGRDR", "page error: $msg")
            post { markPageReady() }
        }

        /** 页面底部电量图标用：当前电量百分比 0..100，取不到返回 -1 */
        @android.webkit.JavascriptInterface
        fun batteryLevel(): Int {
            runCatching {
                val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                val capacity = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                if (capacity in 0..100) return capacity
                // 有些设备 BATTERY_PROPERTY_CAPACITY 返回 -1，退回粘性广播里的 level / scale
                val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                if (level >= 0 && scale > 0) return Math.round(level * 100f / scale)
            }
            return -1
        }

        /**
         * 正文已经渲染并落好初始位置。页面外壳是异步取 JSON 再画的，所以「加载完成」
         * 以这个回调为准，不能只看 onPageFinished。
         */
        @android.webkit.JavascriptInterface
        fun ready() {
            post { markPageReady() }
        }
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
            // 页面脚本负责取正文、渲染、落点和边界翻页，所以得开 JS；解析和正文数据仍在 Kotlin 侧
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
                // 静态外壳加载完只是骨架，正文由脚本异步取；就绪以 ready() 回调为准。
                // 这里挂一条保险丝：脚本没跑起来时至少别把这一页永远锁住。
                val gen = pageGeneration
                readyFallback?.let { removeCallbacks(it) }
                val fallback = Runnable {
                    if (gen == pageGeneration) markPageReady()
                }
                readyFallback = fallback
                postDelayed(fallback, PAGE_READY_TIMEOUT_MS)
            }
        }

        setOnTouchListener { _, event ->
            // 只借这层做「点一下弹/收」的判定，滚动和翻页全靠页面自己
            tapDetector.onTouchEvent(event)
            false
        }
    }

    override fun loadUrl(url: String) {
        // 换页：上一页的 ready / 保险丝都作废。新页面的锁等它的 ready() 来解。
        pageGeneration++
        pageReady = false
        readyFallback?.let { removeCallbacks(it) }
        readyFallback = null
        super.loadUrl(url)
    }

    /** 正文渲染完成（或保险丝到点）：补样式、应用待办跳转、解锁翻页。 */
    private fun markPageReady() {
        if (pageReady) return
        pageReady = true
        readyFallback?.let { removeCallbacks(it) }
        readyFallback = null
        readerStyle?.let { current ->
            // 每一话加载完都盖一次实时样式：新页面的基础样式在原书 CSS 前面，
            // 遇到会覆盖字号/颜色的书，不补这一下就会像「翻页后设置失效」。
            applyStyleNow(current, live = false)
        }
        pendingTextJump?.let { fraction ->
            pendingTextJump = null
            evaluateJavascript(
                "window.__ygJumpToText && window.__ygJumpToText(${fraction.coerceIn(0f, 1f)});",
                null,
            )
            onTextJumpApplied?.invoke()
        }
        applyReadingHighlight(readingHighlight)
        // 新页面天然是干净的，这里是解锁点；落点由页面脚本自己做（见插件 assets/reader/reader.js）
        removeCallbacks(flipWatchdog)
        flipPending = false
        dispatchFraction()
        playEnter()
        postDelayed({ dispatchFraction() }, 260)
    }

    /** 样式变了：正文已渲染就直接原地套用；还在加载就先记下，等 ready 时统一补。 */
    fun setReaderStyle(style: ReaderStyle) {
        if (readerStyle == style) return
        readerStyle = style
        if (pageReady) {
            applyStyleNow(style, live = true)
        }
    }

    /** 朗读句子变了：正文页滚到这一句并高亮；传 null 清掉高亮。 */
    fun setReadingHighlight(highlight: ReadingHighlight?) {
        if (readingHighlight == highlight) return
        readingHighlight = highlight
        if (pageReady) applyReadingHighlight(highlight)
    }

    private fun applyReadingHighlight(highlight: ReadingHighlight?) {
        if (highlight == null) {
            evaluateJavascript(
                "window.__ygTtsClearHighlight && window.__ygTtsClearHighlight();",
                null,
            )
            return
        }
        val text = JSONObject.quote(highlight.lineText)
        val fraction = highlight.startFraction.coerceIn(0f, 1f)
        evaluateJavascript(
            "window.__ygTtsHighlight && window.__ygTtsHighlight($text, $fraction);",
            null,
        )
    }

    private fun applyStyleNow(style: ReaderStyle, live: Boolean) {
        val payload = JSONObject()
            .put("fontSizePx", style.fontSizeSp)
            .put("lineHeight", style.lineHeight.toDouble())
            .put("fontFamily", style.fontFamily)
            .put("backgroundColor", style.background)
            .put("color", style.foreground)
            .put("textIndent", style.textIndent)
            .put("paddingH", style.horizontalPadding)
            .put("textColoring", style.textColoring)
            .put("textColoringColor", style.textColoringColor)
            .put("textQuoteColoring", style.textQuoteColoring)
            .put("textQuoteColoringColor", style.textQuoteColoringColor)
        evaluateJavascript(
            "window.__ygApplyStyle && window.__ygApplyStyle($payload, ${if (live) "true" else "false"});",
            null,
        )
    }

    /** 底栏进度条拖动：直接滚到这一话的对应比例。 */
    fun jumpToFraction(fraction: Float): Boolean {
        if (!pageReady) return false
        evaluateJavascript(
            "window.__ygJumpTo && window.__ygJumpTo(${fraction.coerceIn(0f, 1f)});",
            null,
        )
        return true
    }

    /** 搜索命中：按正文字符比例找 DOM 文本节点再滚过去。 */
    fun jumpToTextFraction(fraction: Float): Boolean {
        if (!pageReady) return false
        evaluateJavascript(
            "window.__ygJumpToText && window.__ygJumpToText(${fraction.coerceIn(0f, 1f)});",
            null,
        )
        return true
    }

    /** 目录里点当前这一章：回到正文开头，不是留白开头。 */
    fun jumpToContentStart() {
        if (!pageReady) return
        evaluateJavascript("window.__ygScrollToStart && window.__ygScrollToStart();", null)
    }

    /** 音量键翻页：dir > 0 下一屏，dir < 0 上一屏；页面还没就绪就忽略。 */
    fun turnPage(dir: Int) {
        if (!pageReady) return
        evaluateJavascript(
            "window.__ygTurnPage && window.__ygTurnPage(${if (dir > 0) 1 else -1});",
            null,
        )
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
        if (pageReady) dispatchFraction()
    }

    internal fun dispatchFraction() {
        val max = (computeVerticalScrollRange() - computeVerticalScrollExtent()).coerceAtLeast(0)
        val offset = computeVerticalScrollOffset()
        onFraction?.invoke(if (max <= 0) 0f else (offset.toFloat() / max).coerceIn(0f, 1f))
    }
}

/** 阅读页的音量键拦截：只吃回调返回 true 的按键，其余全部交回原 Window.Callback。 */
private class VolumeKeyCallback(
    private val base: Window.Callback,
    private val onKey: (KeyEvent) -> Boolean,
) : Window.Callback by base {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        onKey(event) || base.dispatchKeyEvent(event)
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

private fun readerColorOrNull(hex: String): Color? =
    if (hex.isBlank()) {
        null
    } else {
        runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrNull()
    }

private fun Color.toHexString(): String = String.format("#%06X", 0xFFFFFF and toArgb())

/** 标点 / 数字着色用强调色：浅底取赭橙、深底取暖金，保证在阅读底色上看得清。 */
private fun readerTextColoringColor(background: Color): String {
    val luminance = 0.299f * background.red + 0.587f * background.green + 0.114f * background.blue
    return if (luminance < 0.48f) "#E3A75E" else "#B4551E"
}

/** 引号 / 括号内文字的强调色：浅底青蓝、深底浅青，跟标点色错开。 */
private fun readerQuoteColoringColor(background: Color): String {
    val luminance = 0.299f * background.red + 0.587f * background.green + 0.114f * background.blue
    return if (luminance < 0.48f) "#8FC7C0" else "#2F6B7A"
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** 工具条上的空白处也别把点击漏给下面的 WebView，否则点标题会把工具栏点了没了。 */
private fun Modifier.blockUnderlyingTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent()
        }
    }
}
