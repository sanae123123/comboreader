package com.yg.comboreader.plugin.mainui

import android.widget.Toast
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import com.yg.comboreader.ui.api.PageTopBar
import com.yg.comboreader.ui.api.PredictiveBackAlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.comboreader.book.api.Book
import com.yg.comboreader.book.api.BookLibrary
import com.yg.comboreader.ui.api.HostUiContext
import com.yg.comboreader.ui.api.ReaderRegistry
import com.yg.comboreader.ui.api.SettingsPanelRequests
import com.yg.comboreader.ui.api.ShelfSyncRegistry
import com.yg.comboreader.ui.api.StartupOverlayRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.abs

private enum class PagerTab(
    val label: String,
    /** 选中：实心。 */
    val onIcon: ImageVector,
    /** 未选中：描边。 */
    val offIcon: ImageVector,
) {
    Home("主页", Icons.Filled.Home, Icons.Outlined.Home),
    Shelf("书架", Icons.Filled.List, Icons.Outlined.List),
    Favorites("收藏", Icons.Filled.Favorite, Icons.Filled.FavoriteBorder),
    Settings("设置", Icons.Filled.Settings, Icons.Outlined.Settings),
}

/** 叠在四栏之上的整页。 */
private sealed interface Overlay {
    data object None : Overlay
    data class Detail(val bookId: String, val key: String) : Overlay

    /** 正文交给阅读器插件画，主界面只管把叠层让出来 */
    data class Reader(val bookId: String, val initialChapter: Int? = null) : Overlay
}

/**
 * 主界面插件：底部四栏 + 二级页容器变形。
 *
 * 结构照 PicaCompose 那套来：HorizontalPager 承载四栏（每栏各自保存滚动状态），
 * 详情页走 SharedTransitionLayout 的 sharedBounds，返回手势跟进度缩小整页。
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun MainScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val books by BookLibrary.books.collectAsState()
    val tabs = PagerTab.entries

    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var overlay by remember { mutableStateOf<Overlay>(Overlay.None) }
    // 主页同步按钮发现没配置时，切到设置页并打开这个扩展面板
    var settingsRequest by rememberSaveable { mutableStateOf<String?>(null) }

    var savedIndex by rememberSaveable { mutableStateOf(0) }
    val pagerState = rememberPagerState(initialPage = savedIndex, pageCount = { tabs.size })
    // 选中哪一栏只在底栏里读；这里写回 savedIndex 只是为了进程被杀后能回到原来那栏。
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { savedIndex = it }
    }
    val stateHolder = rememberSaveableStateHolder()

    val startupOverlays by StartupOverlayRegistry.flow.collectAsState()
    val panelRequest by SettingsPanelRequests.panelId.collectAsState()
    // 启动后的更新弹窗等插件入口想直接打开设置里的某个面板：切到设置页、关掉正文叠层，
    // 把面板 id 交给设置页，最后把这次请求消费掉。
    LaunchedEffect(panelRequest) {
        val id = panelRequest ?: return@LaunchedEffect
        settingsRequest = id
        overlay = Overlay.None
        pagerState.animateScrollToPage(PagerTab.Settings.ordinal)
        SettingsPanelRequests.consume(id)
    }

    LaunchedEffect(Unit) { BookLibrary.ensureLoaded(context) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                message = BookLibrary.import(context, uri).fold(
                    onSuccess = { "已导入《${it.title}》" },
                    onFailure = { "导入失败：${it.message ?: "未知错误"}" },
                )
                busy = false
            }
        }
    }
    val openPicker: () -> Unit = {
        picker.launch(arrayOf("application/epub+zip", "text/plain", "application/pdf", "*/*"))
    }

    // 预测性返回：手势进度推过来时整页跟着缩，松手才真的退，半途撒手弹回去。
    val backShrink = rememberPredictiveBackShrink()
    PredictiveBackHandler(enabled = overlay !is Overlay.None) { progress ->
        try {
            progress.collect { backShrink.snapTo(it.progress) }
            overlay = Overlay.None
            backShrink.settle(committed = true)
        } catch (cancelled: CancellationException) {
            backShrink.settle(committed = false)
            throw cancelled
        }
    }
    LaunchedEffect(overlay) {
        when {
            // 打开二级页时保证从原样开始，不带着上一次返回还没播完的缩放。
            overlay !is Overlay.None -> backShrink.snapTo(0f)
            backShrink.progress > 0f -> backShrink.settle(committed = true)
        }
    }

    val openDetail: (Book) -> Unit = { book ->
        overlay = Overlay.Detail(bookId = book.id, key = "book-${book.id}")
    }
    val openReader: (Book) -> Unit = { book -> overlay = Overlay.Reader(bookId = book.id) }

    // 装了 / 卸了阅读器插件，这里要跟着变
    val readers by ReaderRegistry.flow.collectAsState()
    // 同步插件的配没配置、能不能触发同步，也从注册表拿
    val syncProviders by ShelfSyncRegistry.flow.collectAsState()
    val overlayHost = remember(context) {
        HostUiContext(appContext = context.applicationContext)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        PicaBackdrop()
        SharedTransitionLayout {
            val shared = this
            AnimatedContent(
                targetState = overlay,
                transitionSpec = { overlayPageFade() },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val shrink = backShrink.progress
                        scaleX = 1f - BACK_SHRINK_AMOUNT * shrink
                        scaleY = 1f - BACK_SHRINK_AMOUNT * shrink
                    },
                label = "overlayPage",
            ) { page ->
                val contentScope = this
                /** 封面挂变形源；点开时从这块封面长成整页。 */
                val sourceOf: @Composable (Book) -> Modifier = { book ->
                    with(shared) { overlayBounds("book-${book.id}", contentScope) }
                }

                when (page) {
                    is Overlay.None -> Scaffold(
                        containerColor = androidx.compose.ui.graphics.Color.Transparent,
                        // 容器透明只是为了露出后面的 PicaBackdrop；内容色不能跟着变成 Unspecified，
                        // 否则下面的 Modifier.clickable 拿不到 ripple 的颜色，按下只剩默认的硬边指示。
                        contentColor = MaterialTheme.colorScheme.onBackground,
                        // 状态栏 / 导航栏位置由内容自己让，Scaffold 不要再叠一层。
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        bottomBar = {
                            BookBottomBar(
                                pagerState = pagerState,
                                onSelect = { target ->
                                    overlay = Overlay.None
                                    scope.launch {
                                        // 隔栏跳转压短时长：中间那几栏还是会被组合，动画越短越少卡。
                                        if (abs(target.ordinal - pagerState.currentPage) > 1) {
                                            pagerState.animateScrollToPage(
                                                page = target.ordinal,
                                                animationSpec = tween(
                                                    durationMillis = 260,
                                                    easing = FastOutSlowInEasing,
                                                ),
                                            )
                                        } else {
                                            pagerState.animateScrollToPage(target.ordinal)
                                        }
                                    }
                                },
                            )
                        },
                    ) { inner ->
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(inner)
                                // 状态栏透明（edge-to-edge），内容自己避开它。
                                .windowInsetsPadding(WindowInsets.statusBars),
                            key = { tabs[it].name },
                        ) { index ->
                            stateHolder.SaveableStateProvider(tabs[index].name) {
                                when (tabs[index]) {
                                    PagerTab.Home -> HomeTab(
                                        books = books,
                                        busy = busy,
                                        onOpen = openDetail,
                                        onRead = openReader,
                                        onImport = openPicker,
                                        onGoShelf = {
                                            scope.launch { pagerState.animateScrollToPage(PagerTab.Shelf.ordinal) }
                                        },
                                        onGoFavorites = {
                                            scope.launch {
                                                pagerState.animateScrollToPage(PagerTab.Favorites.ordinal)
                                            }
                                        },
                                        onSync = {
                                            val provider = syncProviders.maxByOrNull { it.priority }
                                            if (provider != null && provider.isConfigured) {
                                                provider.syncNow()
                                                Toast.makeText(
                                                    context,
                                                    "正在同步书架…",
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                            } else {
                                                settingsRequest = provider?.settingsPanelId
                                                    ?.takeIf { it.isNotBlank() } ?: "sync.panel"
                                                scope.launch {
                                                    pagerState.animateScrollToPage(PagerTab.Settings.ordinal)
                                                }
                                            }
                                        },
                                        onOpenSettings = {
                                            scope.launch {
                                                pagerState.animateScrollToPage(PagerTab.Settings.ordinal)
                                            }
                                        },
                                        sourceOf = sourceOf,
                                    )

                                    PagerTab.Shelf -> ShelfTab(
                                        books = books,
                                        busy = busy,
                                        onOpen = openDetail,
                                        onImport = openPicker,
                                        sourceOf = sourceOf,
                                    )

                                    PagerTab.Favorites -> FavoritesTab(
                                        books = books,
                                        onOpen = openDetail,
                                        onGoShelf = {
                                            scope.launch { pagerState.animateScrollToPage(PagerTab.Shelf.ordinal) }
                                        },
                                        sourceOf = sourceOf,
                                    )

                                    PagerTab.Settings -> SettingsTab(
                                        requestPanelId = settingsRequest,
                                        onRequestHandled = { settingsRequest = null },
                                    )
                                }
                            }
                        }
                    }

                    is Overlay.Detail -> {
                        val book = books.firstOrNull { it.id == page.bookId }
                        if (book == null) {
                            overlay = Overlay.None
                        } else {
                            BookDetailPage(
                                book = book,
                                modifier = with(shared) { overlayBounds(page.key, contentScope) },
                                onBack = { overlay = Overlay.None },
                                onStartReading = { overlay = Overlay.Reader(book.id) },
                                onOpenChapter = { chapter ->
                                    overlay = Overlay.Reader(
                                        bookId = book.id,
                                        initialChapter = chapter.index,
                                    )
                                },
                                onToggleFavorite = {
                                    scope.launch {
                                        BookLibrary.setFavorite(context, book.id, !book.favorite)
                                    }
                                },
                                onDelete = {
                                    scope.launch {
                                        BookLibrary.remove(context, book.id)
                                        overlay = Overlay.None
                                        message = "已删除《${book.title}》"
                                    }
                                },
                            )
                        }
                    }

                    is Overlay.Reader -> {
                        val book = books.firstOrNull { it.id == page.bookId }
                        val reader = remember(book, readers) { book?.let { ReaderRegistry.pick(it) } }
                        when {
                            book == null -> {
                                overlay = Overlay.None
                            }

                            reader == null -> NoReaderPage(onBack = { overlay = Overlay.None })

                            else -> reader.Reader(
                                book = book,
                                onExit = { overlay = Overlay.None },
                                initialChapter = page.initialChapter,
                            )
                        }
                    }
                }
            }
        }
        // 插件自己决定要不要画启动叠层；没有内容时这里什么都不占。
        startupOverlays.forEach { provider ->
            key(provider.id) {
                provider.Overlay(overlayHost)
            }
        }
    }

    message?.let { text ->
        PredictiveBackAlertDialog(
            onDismissRequest = { message = null },
            confirmButton = { TextButton(onClick = { message = null }) { Text("好") } },
            text = { Text(text) },
        )
    }
}

@Composable
private fun BookBottomBar(pagerState: PagerState, onSelect: (PagerTab) -> Unit) {
    val tabs = PagerTab.entries
    // 选中态只在这一层读：横滑换页时整页不重组，只有底栏跟着更新。
    val selected by remember(pagerState) {
        derivedStateOf { tabs[pagerState.currentPage.coerceIn(tabs.indices)] }
    }
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        tabs.forEach { tab ->
            val active = tab == selected
            NavigationBarItem(
                selected = active,
                onClick = { onSelect(tab) },
                icon = {
                    Icon(
                        imageVector = if (active) tab.onIcon else tab.offIcon,
                        contentDescription = tab.label,
                        modifier = Modifier.size(22.dp),
                    )
                },
                label = {
                    Text(text = tab.label)
                },
                // 不覆写 colors：走 MD3 默认——选中是 secondaryContainer 胶囊 + onSecondaryContainer 图标 + onSurface 文字，
                // 未选中是 onSurfaceVariant。之前把指示器设成透明、图标设成 onSurface，选中态几乎没有颜色差别。
            )
        }
    }
}

/** 没装阅读器插件时的兜底：书架照常，只是打不开书。 */
@Composable
private fun NoReaderPage(onBack: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
            PageTopBar(title = "打不开这本书", onBack = onBack)
            Box(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                contentAlignment = androidx.compose.ui.Alignment.Center,
            ) {
                Text(
                    text = "没有装能读这本书的阅读器插件。\n去「设置 → 插件」里装上阅读器再回来。",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
