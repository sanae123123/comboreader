package com.yg.comboreader.plugin.reader

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.comboreader.book.api.Book
import com.yg.comboreader.book.api.Chapter
import com.yg.comboreader.tts.api.TtsConfigStore
import com.yg.comboreader.tts.api.TtsEngine
import com.yg.comboreader.tts.api.TtsEngineRegistry
import com.yg.comboreader.tts.api.TtsEnv
import com.yg.comboreader.tts.api.TtsVoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import java.util.Locale

internal enum class ReaderPanel(val label: String) {
    Contents("目录"),
    Bookmarks("书签"),
    Search("搜索"),
    Read("朗读"),
    Settings("设置"),
}

/**
 * 阅读页工具面板。目录 / 书签 / 搜索 / 朗读 / 设置放在同一个底部面板里，
 * 用原生的 ModalBottomSheet，外观沿用应用主题，不照搬任何阅读器的皮肤。
 *
 * 另外挂了 [UnstuckSheetStateEffect]：ModalBottomSheet 的内容接近满屏时，
 * 往上甩之后可能把 isAnimationRunning 卡在 true，之后面板里的单击全被吞掉。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderToolSheet(
    panel: ReaderPanel,
    onSelectPanel: (ReaderPanel) -> Unit,
    onDismiss: () -> Unit,
    book: Book,
    chapters: List<Chapter>,
    currentChapter: Int,
    settings: ReaderDisplaySettings,
    onSettingsChange: (ReaderDisplaySettings) -> Unit,
    bookmarks: List<ReaderBookmark>,
    onJump: (chapterIndex: Int, fraction: Float) -> Unit,
    onJumpText: (chapterIndex: Int, fraction: Float) -> Unit,
    onSeekText: (fraction: Float) -> Unit,
    onRemoveBookmark: (ReaderBookmark) -> Unit,
    tts: ReaderTts,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val touchGuard = rememberReaderSheetTouchGuard(sheetState)
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = panel.ordinal) {
        ReaderPanel.entries.size
    }
    val selectTab: (Int) -> Unit = { index ->
        scope.launch { pagerState.animateScrollToPage(index) }
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            onSelectPanel(ReaderPanel.entries[page.coerceIn(ReaderPanel.entries.indices)])
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        UnstuckSheetStateEffect(sheetState)
        CompositionLocalProvider(LocalReaderSheetTouchGuard provides touchGuard) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.86f)
                    .readerSheetTouchGuard(sheetState, touchGuard),
            ) {
                TabRow(
                    selectedTabIndex = pagerState.currentPage,
                    containerColor = Color.Transparent,
                ) {
                    ReaderPanel.entries.forEachIndexed { index, item ->
                        Tab(
                            modifier = Modifier.readerSheetTapRescue { selectTab(index) },
                            selected = index == pagerState.currentPage,
                            onClick = { selectTab(index) },
                            text = {
                                Text(
                                    text = item.label,
                                    fontSize = 14.sp,
                                    fontWeight = if (index == pagerState.currentPage) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            },
                        )
                    }
                }

                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    when (ReaderPanel.entries[page]) {
                        ReaderPanel.Contents -> ContentsPanel(
                            chapters = chapters,
                            currentChapter = currentChapter,
                            onJump = onJump,
                        )

                        ReaderPanel.Bookmarks -> BookmarksPanel(
                            bookmarks = bookmarks,
                            onJump = onJump,
                            onRemove = onRemoveBookmark,
                        )

                        ReaderPanel.Search -> SearchPanel(
                            book = book,
                            chapters = chapters,
                            onJump = onJumpText,
                        )

                        ReaderPanel.Read -> ReadPanel(
                            book = book,
                            chapters = chapters,
                            currentChapter = currentChapter,
                            onSeekText = onSeekText,
                            tts = tts,
                        )

                        ReaderPanel.Settings -> SettingsPanel(
                            settings = settings,
                            onSettingsChange = onSettingsChange,
                        )
                    }
                }
            }
        }
    }
}

/**
 * ModalBottomSheet 卡死状态的兜底。
 *
 * 内容接近满屏时，往上甩后 sheet 高度会变化（顶部 insets 生效），anchors 在
 * nested scroll fling 还拿着 drag lock 时被更新，AnchoredDraggableState 的
 * dragTarget 没被清掉，SheetState.isAnimationRunning 就永久为 true —— 之后
 * sheet 认为自己在接动画，把 inside 的所有 down 事件都吞掉，什么也点不了。
 *
 * 正常动画每一帧都会移动，所以只要「报告在动画中、但连续几帧 offset 都没动」
 * 就判定为卡住，animateTo(currentValue) 把内部状态清干净（不会真的移动面板）。
 * 思路参考 Element X Android 对同一问题的 workaround。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UnstuckSheetStateEffect(sheetState: SheetState) {
    LaunchedEffect(sheetState) {
        snapshotFlow { sheetState.isAnimationRunningCompat() }
            .collectLatest { running ->
                if (!running) return@collectLatest
                resetSheetWhenStuck(
                    isAnimationRunning = { sheetState.isAnimationRunningCompat() },
                    offset = { runCatching { sheetState.requireOffset() }.getOrNull() },
                    currentValue = { sheetState.currentValue },
                    targetValue = { sheetState.targetValue },
                    animateTo = { value ->
                        when (value) {
                            SheetValue.Expanded -> sheetState.expand()
                            SheetValue.PartiallyExpanded -> sheetState.partialExpand()
                            SheetValue.Hidden -> Unit
                        }
                    },
                )
            }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private suspend fun resetSheetWhenStuck(
    isAnimationRunning: () -> Boolean,
    offset: () -> Float?,
    currentValue: () -> SheetValue,
    targetValue: () -> SheetValue,
    animateTo: suspend (SheetValue) -> Unit,
    stableFrameCount: Int = 6,
    maxResets: Int = 3,
) {
    var resetCount = 0
    while (awaitSheetStuck(isAnimationRunning, offset, stableFrameCount)) {
        val value = currentValue()
        if (value == SheetValue.Hidden) return
        // 正在真正关闭时不要打断，否则 onDismissRequest 可能收不到
        if (targetValue() == SheetValue.Hidden) continue
        try {
            animateTo(value)
            resetCount++
            if (!isAnimationRunning()) {
                android.util.Log.i("YGRDR", "sheet state was stuck in $value, reset")
            } else if (resetCount >= maxResets) {
                android.util.Log.w("YGRDR", "sheet state stuck in $value, giving up")
                return
            }
        } catch (cancelled: CancellationException) {
            // 用户重新拖动会取消这次 reset；如果是协程本身被取消就继续抛
            currentCoroutineContext().ensureActive()
        }
    }
}

/** 动画在跑，但 offset 连续 [stableFrameCount] 帧没变 → 卡住了。 */
@OptIn(ExperimentalMaterial3Api::class)
private suspend fun awaitSheetStuck(
    isAnimationRunning: () -> Boolean,
    offset: () -> Float?,
    stableFrameCount: Int,
): Boolean {
    var lastOffset = offset()
    var stableFrames = 0
    while (isAnimationRunning()) {
        withFrameNanos { }
        val newOffset = offset()
        stableFrames = if (newOffset != null && newOffset == lastOffset) stableFrames + 1 else 0
        lastOffset = newOffset
        if (stableFrames >= stableFrameCount && isAnimationRunning()) return true
    }
    return false
}

// ---------------- 目录 ----------------

@Composable
private fun ContentsPanel(
    chapters: List<Chapter>,
    currentChapter: Int,
    onJump: (chapterIndex: Int, fraction: Float) -> Unit,
) {
    var filter by rememberSaveable { mutableStateOf("") }
    val filtered = remember(chapters, filter) {
        val keyword = filter.trim()
        if (keyword.isEmpty()) {
            chapters
        } else {
            chapters.filter {
                it.title.contains(keyword, ignoreCase = true) ||
                    it.index.toString() == keyword
            }
        }
    }
    val listState = rememberLazyListState()

    // 打开时把当前章顶到可见范围内
    LaunchedEffect(Unit) {
        if (filter.isEmpty()) {
            val position = chapters.indexOfFirst { it.index == currentChapter }
            if (position > 1) listState.scrollToItem(position - 2)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            placeholder = { Text("筛选目录", fontSize = 14.sp) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            },
        )

        when {
            chapters.isEmpty() -> PanelHint("这本书没有目录")
            filtered.isEmpty() -> PanelHint("没有匹配的章节")
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 20.dp),
            ) {
                items(filtered, key = { it.index }) { chapter ->
                    ContentsRow(
                        chapter = chapter,
                        selected = chapter.index == currentChapter,
                        onClick = { onJump(chapter.index, -1f) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ContentsRow(
    chapter: Chapter,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.secondaryContainer else Color.Transparent,
        contentColor = if (selected) colors.onSecondaryContainer else colors.onSurface,
        modifier = Modifier.fillMaxWidth().readerSheetTapRescue(onClick),
    ) {
        Row(
            modifier = Modifier.padding(
                start = (8 + chapter.depth.coerceIn(0, 3) * 12).dp,
                end = 10.dp,
                top = 11.dp,
                bottom = 11.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = chapter.title.ifBlank { "第 ${chapter.index + 1} 话" },
                fontSize = if (chapter.depth == 0) 12.sp else 14.sp,
                fontWeight = if (selected || chapter.depth == 0) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            when {
                selected -> Text(
                    text = "在读",
                    fontSize = 11.sp,
                    color = colors.primary,
                    modifier = Modifier.padding(start = 8.dp),
                )

                chapter.chars > 0 -> Text(
                    text = if (chapter.chars >= 1000) "${chapter.chars / 1000}千字" else "${chapter.chars}字",
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

// ---------------- 书签 ----------------

@Composable
private fun BookmarksPanel(
    bookmarks: List<ReaderBookmark>,
    onJump: (chapterIndex: Int, fraction: Float) -> Unit,
    onRemove: (ReaderBookmark) -> Unit,
) {
    if (bookmarks.isEmpty()) {
        PanelHint("还没有书签\n读到想记下的地方，点顶栏的星标")
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 20.dp),
    ) {
        items(bookmarks, key = { it.id }) { bookmark ->
            val colors = MaterialTheme.colorScheme
            Surface(
                onClick = { onJump(bookmark.chapterIndex, bookmark.fraction) },
                shape = RoundedCornerShape(12.dp),
                color = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .readerSheetTapRescue { onJump(bookmark.chapterIndex, bookmark.fraction) },
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Star,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 10.dp),
                    ) {
                        Text(
                            text = bookmark.chapterTitle.ifBlank { "第 ${bookmark.chapterIndex + 1} 话" },
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = colors.onSurface,
                        )
                        Text(
                            text = "全书 ${(bookmark.overallProgress * 100).roundToInt()}%",
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    IconButton(
                        onClick = { onRemove(bookmark) },
                        modifier = Modifier.readerSheetTapRescue { onRemove(bookmark) },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = "删除书签",
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

// ---------------- 搜索 ----------------

@Composable
private fun SearchPanel(
    book: Book,
    chapters: List<Chapter>,
    onJump: (chapterIndex: Int, fraction: Float) -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var input by rememberSaveable { mutableStateOf("") }
    var submitted by rememberSaveable { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var results by remember { mutableStateOf<List<ReaderSearchGroup>?>(null) }

    LaunchedEffect(submitted) {
        val keyword = submitted.trim()
        if (keyword.isEmpty()) {
            searching = false
            results = null
            return@LaunchedEffect
        }
        searching = true
        progress = 0
        results = null
        results = searchReaderBook(
            context = context,
            book = book,
            chapters = chapters,
            query = keyword,
            onProgress = { progress = it },
        )
        searching = false
    }

    fun submit() {
        focusManager.clearFocus()
        submitted = input.trim()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                placeholder = { Text("搜索全书正文", fontSize = 14.sp) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
            )
            TextButton(
                onClick = { submit() },
                enabled = input.isNotBlank(),
                modifier = Modifier.readerSheetTapRescue { submit() },
            ) {
                Text("搜索")
            }
        }

        when {
            submitted.isBlank() -> PanelHint("输入关键词，全书正文一起搜")
            searching -> Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = "正在搜索 $progress / ${chapters.size} 话…",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }

            results == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(22.dp))
            }

            results!!.isEmpty() -> PanelHint("没有找到「$submitted」")
            else -> {
                val groups = results!!
                val count = groups.sumOf { it.hits.size }
                val truncated = count >= READER_SEARCH_MAX_HITS
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 20.dp),
                ) {
                    item(key = "search-count") {
                        Text(
                            text = if (truncated) {
                                "共 $count 条结果（只显示前 $READER_SEARCH_MAX_HITS 条）"
                            } else {
                                "共 $count 条结果"
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    items(groups, key = { it.chapterIndex }) { group ->
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = group.chapterTitle.ifBlank { "第 ${group.chapterIndex + 1} 话" },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${group.hits.size} 处",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            group.hits.forEach { hit ->
                                SearchHitRow(
                                    hit = hit,
                                    keyword = submitted.trim(),
                                    onClick = { onJump(hit.chapterIndex, hit.fraction) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchHitRow(
    hit: ReaderSearchHit,
    keyword: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val snippet = remember(hit.snippet, keyword) {
        buildAnnotatedString {
            append(hit.snippet)
            val start = hit.snippet.indexOf(keyword, ignoreCase = true)
            if (start >= 0) {
                addStyle(
                    SpanStyle(
                        color = colors.primary,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    start,
                    start + keyword.length,
                )
            }
        }
    }
    Text(
        text = snippet,
        fontSize = 13.sp,
        lineHeight = 19.sp,
        color = colors.onSurfaceVariant,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .readerSheetTapRescue(onClick)
            .padding(horizontal = 16.dp, vertical = 7.dp),
    )
}

// ---------------- 朗读 ----------------

@Composable
private fun ReadPanel(
    book: Book,
    chapters: List<Chapter>,
    currentChapter: Int,
    onSeekText: (fraction: Float) -> Unit,
    tts: ReaderTts,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val engines by TtsEngineRegistry.engines.collectAsState()
    val speaking by tts.speaking.collectAsState()
    val lines by tts.lines.collectAsState()
    val currentLine by tts.currentLine.collectAsState()
    val loadingLines by tts.loading.collectAsState()
    val store = remember { TtsConfigStore(context) }
    val prefs = remember { context.getSharedPreferences("reader_tts", Context.MODE_PRIVATE) }

    // 配好密钥、可以直接用的引擎；没配置的引擎也列出来，但禁用并标「未配置」
    val readyEngines = remember(engines) {
        engines.filter { engine ->
            val env = TtsEnv(
                appContext = context.applicationContext,
                config = store.read(engine.id, engine.configFields),
                workDir = store.workDir(context, engine.id),
            )
            engine.isReady(env)
        }
    }
    val readyIds = remember(readyEngines) { readyEngines.map { it.id }.toSet() }

    var selectedEngineId by rememberSaveable { mutableStateOf(prefs.getString("engine", null)) }
    var selectedVoiceId by rememberSaveable { mutableStateOf(prefs.getString("voice", null)) }
    val activeEngine = readyEngines.firstOrNull { it.id == selectedEngineId } ?: readyEngines.firstOrNull()
    val activeVoice = activeEngine?.voices?.firstOrNull { it.id == selectedVoiceId }
        ?: activeEngine?.voices?.firstOrNull()
    val chapter = chapters.getOrNull(currentChapter)
    val ttsSettings by tts.settings.collectAsState()
    var showSourcePage by rememberSaveable { mutableStateOf(false) }
    var showReadSettings by rememberSaveable { mutableStateOf(false) }

    val selectEngine: (TtsEngine) -> Unit = { engine ->
        if (speaking) tts.stop()
        selectedEngineId = engine.id
        val voice = engine.voices.firstOrNull()
        selectedVoiceId = voice?.id
        prefs.edit()
            .putString("engine", engine.id)
            .putString("voice", voice?.id)
            .apply()
        ReaderSettingsMeta.touch(context)
    }
    val selectVoice: (TtsVoice) -> Unit = { voice ->
        if (speaking) tts.stop()
        selectedVoiceId = voice.id
        prefs.edit().putString("voice", voice.id).apply()
        ReaderSettingsMeta.touch(context)
    }
    val sourceSummary = when {
        activeEngine == null -> "音源：未选择（没有可用引擎）"
        activeVoice != null -> "音源：${activeEngine.displayName} · ${activeVoice.displayName}"
        else -> "音源：${activeEngine.displayName}"
    }

    // 面板一打开就把这一话的正文取出来画成歌词；朗读时也用同一份内容
    LaunchedEffect(book.id, chapter?.index) {
        if (chapter != null) tts.load(book, chapter)
    }

    // 点歌词：阅读页滚到这一句，同时把朗读起点设到这一行
    val onLineClick: (Int) -> Unit = { index ->
        val current = chapter
        if (current != null && lines.isNotEmpty()) {
            val safe = index.coerceIn(0, lines.lastIndex)
            val total = lines.sumOf { it.length }
            val before = lines.subList(0, safe).sumOf { it.length }
            val fraction = if (total > 0) before.toFloat() / total else 0f
            onSeekText(fraction)
            tts.seekTo(safe, book, current, activeEngine?.id, activeVoice?.id)
        }
    }

    if (showSourcePage) {
        ReadSourcePage(
            engines = engines,
            readyIds = readyIds,
            activeEngine = activeEngine,
            activeVoice = activeVoice,
            onBack = { showSourcePage = false },
            onSelectEngine = selectEngine,
            onSelectVoice = selectVoice,
        )
    } else {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 14.dp),
    ) {
        Text(
            text = chapter?.let { "当前话：${it.title}" } ?: "还没有可朗读的章节",
            fontSize = 12.sp,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        )
        Text(
            text = sourceSummary,
            fontSize = 11.sp,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
        )

        // 歌词区：可上下滑动，当前句居中放大高亮，点任意一行跳过去
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val viewportPx = constraints.maxHeight
            when {
                lines.isEmpty() && loadingLines -> Text(
                    text = "正在载入正文…",
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariant,
                )

                lines.isEmpty() -> Text(
                    text = "这一话没有可朗读的正文",
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariant,
                )

                else -> LyricsList(
                    lines = lines,
                    currentLine = currentLine,
                    viewportPx = viewportPx,
                    onClick = onLineClick,
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = { showSourcePage = true },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Face,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(text = "音源选择", fontSize = 13.sp, maxLines = 1)
                }
                OutlinedButton(
                    onClick = { showReadSettings = true },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(text = "阅读设置", fontSize = 13.sp, maxLines = 1)
                }
            }

            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    if (speaking) {
                        tts.stop()
                    } else if (chapter != null && activeEngine != null) {
                        tts.toggle(book, chapter, activeEngine.id, activeVoice?.id)
                    }
                },
                enabled = speaking || (chapter != null && activeEngine != null),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = if (speaking) ReaderBarIcons.Pause else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(text = if (speaking) "停止朗读" else "开始朗读", fontSize = 14.sp)
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = when {
                    speaking -> "正在朗读这一话；收起面板或退出阅读页会继续，切换话数会停止。"
                    engines.isEmpty() -> "装好并启用 TTS 插件后，在「音源选择」里选朗读引擎。"
                    activeEngine == null -> "朗读引擎还没配置好，请先到「设置 → 朗读」里填写。"
                    else -> "点「开始朗读」，当前读到的那句会在这里高亮显示。"
                },
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 2.dp),
            )
        }
    }
    }

    if (showReadSettings) {
        TtsSettingsDialog(
            settings = ttsSettings,
            onChange = tts::updateSettings,
            onDismiss = { showReadSettings = false },
        )
    }
}

/** 朗读面板里的新页面：选朗读引擎和音色，返回按钮回到歌词。 */
@Composable
private fun ReadSourcePage(
    engines: List<TtsEngine>,
    readyIds: Set<String>,
    activeEngine: TtsEngine?,
    activeVoice: TtsVoice?,
    onBack: () -> Unit,
    onSelectEngine: (TtsEngine) -> Unit,
    onSelectVoice: (TtsVoice) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, top = 6.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回朗读",
                    tint = colors.onSurface,
                )
            }
            Text(
                text = "朗读音源",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
        }
        Text(
            text = "选朗读引擎和音色；正在朗读时切换会先停止当前朗读，之后点开始朗读即可。",
            fontSize = 11.sp,
            lineHeight = 17.sp,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )

        SettingsSectionTitle("朗读引擎")
        if (engines.isEmpty()) {
            Text(
                text = "没有可用的朗读引擎。先到「设置 → 安装插件」装一个 TTS 插件，再到「设置 → 朗读」里配置。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                engines.forEach { engine ->
                    val ready = engine.id in readyIds
                    FilterChip(
                        selected = engine.id == activeEngine?.id,
                        onClick = { onSelectEngine(engine) },
                        enabled = ready,
                        label = {
                            Text(
                                text = if (ready) engine.displayName else "${engine.displayName} · 未配置",
                                fontSize = 12.sp,
                            )
                        },
                    )
                }
            }
            if (activeEngine == null) {
                Text(
                    text = "朗读引擎还没配置好，请先到「设置 → 朗读」里填写。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
            }
        }

        if (activeEngine != null && activeEngine.voices.isNotEmpty()) {
            SettingsSectionTitle("音色")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                activeEngine.voices.forEach { voice ->
                    FilterChip(
                        selected = voice.id == activeVoice?.id,
                        onClick = { onSelectVoice(voice) },
                        label = { Text(voice.displayName, fontSize = 12.sp) },
                    )
                }
            }
        }
    }
}

/** 朗读的「阅读设置」弹窗：语速、音调、句间停顿。 */
@Composable
private fun TtsSettingsDialog(
    settings: ReaderTtsSettings,
    onChange: (ReaderTtsSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "阅读设置",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column {
                NumberStepperRow(
                    title = "语速（倍）",
                    value = settings.speed,
                    decimals = 1,
                    step = 0.1f,
                    min = ReaderTtsSettings.MIN_RATE,
                    max = ReaderTtsSettings.MAX_RATE,
                    onValueChange = { onChange(settings.copy(speed = it)) },
                )
                NumberStepperRow(
                    title = "音调（倍）",
                    value = settings.pitch,
                    decimals = 1,
                    step = 0.1f,
                    min = ReaderTtsSettings.MIN_RATE,
                    max = ReaderTtsSettings.MAX_RATE,
                    onValueChange = { onChange(settings.copy(pitch = it)) },
                )
                NumberStepperRow(
                    title = "停顿（ms）",
                    value = settings.pauseMs.toFloat(),
                    decimals = 0,
                    step = 100f,
                    min = 0f,
                    max = ReaderTtsSettings.MAX_PAUSE_MS.toFloat(),
                    onValueChange = { onChange(settings.copy(pauseMs = it.roundToInt())) },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "语速和音调以 1.0 倍为原始；停顿是每句读完后等待的时间。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "完成", fontSize = 14.sp)
            }
        },
    )
}

/**
 * 歌词列表：整话所有行都可以上下滑动，当前行居中放大高亮，点任意一行跳过去。
 *
 * 上下各留半屏左右的 contentPadding，再用负的 scrollOffset 把当前行放到视口中间；
 * 这样第一行 / 最后一行也能居中，不会贴着边。用户手动滑走时不会被立刻拽回来，
 * 下一句开始播放（当前行变了）再自动回中。
 */
@Composable
private fun LyricsList(
    lines: List<String>,
    currentLine: Int,
    viewportPx: Int,
    onClick: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    // 让当前行的上沿落在视口中心偏上一点，视觉上接近居中
    val edgePadPx = (viewportPx / 2 - with(density) { 28.dp.roundToPx() }).coerceAtLeast(0)
    val edgePad = with(density) { edgePadPx.toDp() }
    val center = if (lines.isEmpty()) 0 else currentLine.coerceIn(0, lines.lastIndex)

    LaunchedEffect(lines, center, viewportPx) {
        if (lines.isEmpty() || listState.isScrollInProgress) return@LaunchedEffect
        listState.animateScrollToItem(center, scrollOffset = -edgePadPx)
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = edgePad),
    ) {
        itemsIndexed(lines) { index, line ->
            val distance = kotlin.math.abs(index - center)
            val selected = distance == 0
            Text(
                text = line,
                fontSize = if (selected) 19.sp else 14.sp,
                lineHeight = if (selected) 28.sp else 21.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) {
                    colors.primary
                } else {
                    colors.onSurfaceVariant.copy(alpha = if (distance == 1) 0.62f else 0.42f)
                },
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onClick(index) }
                    .readerSheetTapRescue { onClick(index) }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            )
        }
    }
}

// ---------------- 阅读设置 ----------------

@Composable
private fun SettingsPanel(
    settings: ReaderDisplaySettings,
    onSettingsChange: (ReaderDisplaySettings) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item(key = "theme-title") { SettingsSectionTitle("主题") }
        item(key = "theme-presets") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ReaderThemePresets.forEach { preset ->
                    val selected = settings.background == preset.background &&
                        settings.foreground == preset.foreground
                    ThemePresetCard(
                        preset = preset,
                        selected = selected,
                        previewBackground = readerColor(preset.background, colors.background),
                        previewForeground = readerColor(preset.foreground, colors.onBackground),
                        onClick = {
                            onSettingsChange(
                                settings.copy(
                                    background = preset.background,
                                    foreground = preset.foreground,
                                ),
                            )
                        },
                    )
                }
            }
        }
        item(key = "theme-bg") {
            ColorSwatchRow(
                title = "自定义底色",
                swatches = ReaderBackgroundSwatches,
                selected = settings.background,
                useSuggestedForeground = true,
                onSelect = { hex ->
                    onSettingsChange(
                        settings.copy(
                            background = hex,
                            foreground = suggestedForegroundFor(hex),
                        ),
                    )
                },
            )
        }
        item(key = "theme-fg") {
            ColorSwatchRow(
                title = "文字颜色",
                swatches = ReaderForegroundSwatches,
                selected = settings.foreground,
                useSuggestedForeground = false,
                onSelect = { hex -> onSettingsChange(settings.copy(foreground = hex)) },
            )
        }

        item(key = "layout-title") { SettingsSectionTitle("排版") }
        item(key = "font-size") {
            NumberStepperRow(
                title = "字号",
                value = settings.fontSizeSp.toFloat(),
                decimals = 0,
                step = 1f,
                min = 6f,
                max = 1000f,
                onValueChange = { onSettingsChange(settings.copy(fontSizeSp = it.roundToInt())) },
            )
        }
        item(key = "line-height") {
            NumberStepperRow(
                title = "行距",
                value = settings.lineHeight,
                decimals = 1,
                step = 0.1f,
                min = 0.5f,
                max = 50f,
                onValueChange = { onSettingsChange(settings.copy(lineHeight = it)) },
            )
        }
        item(key = "padding") {
            NumberStepperRow(
                title = "页边距",
                value = settings.horizontalPadding.toFloat(),
                decimals = 0,
                step = 1f,
                min = 0f,
                max = 1000f,
                onValueChange = { onSettingsChange(settings.copy(horizontalPadding = it.roundToInt())) },
            )
        }
        item(key = "indent") {
            ToggleRow(
                title = "首行缩进",
                checked = settings.textIndent,
                onChange = { onSettingsChange(settings.copy(textIndent = it)) },
            )
        }

        item(key = "ink-title") { SettingsSectionTitle("文字着色") }
        item(key = "text-coloring") {
            ToggleRow(
                title = "标点与数字着色",
                checked = settings.textColoring,
                onChange = { onSettingsChange(settings.copy(textColoring = it)) },
            )
        }
        if (settings.textColoring) {
            item(key = "text-coloring-hint") {
                Text(
                    text = "给括号、引号、常见标点和数字上色，颜色会随阅读底色自动调整。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }
        }
        item(key = "text-quote-coloring") {
            ToggleRow(
                title = "引号与括号内文字",
                checked = settings.textQuoteColoring,
                onChange = { onSettingsChange(settings.copy(textQuoteColoring = it)) },
            )
        }
        if (settings.textQuoteColoring) {
            item(key = "text-quote-coloring-hint") {
                Text(
                    text = "给引号、括号、书名号等括起来的整段文字上色，里面的标点和数字也一起着色。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }
        }

        item(key = "font-title") { SettingsSectionTitle("字体") }
        item(key = "font-family") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ReaderSettingsStore.FONT_FAMILIES.forEach { (id, label) ->
                    FilterChip(
                        modifier = Modifier.readerSheetTapRescue {
                            onSettingsChange(settings.copy(fontFamily = id))
                        },
                        selected = settings.fontFamily == id,
                        onClick = { onSettingsChange(settings.copy(fontFamily = id)) },
                        label = { Text(label, fontSize = 13.sp) },
                    )
                }
            }
        }

        item(key = "more-title") { SettingsSectionTitle("其他") }
        item(key = "volume-keys") {
            ToggleRow(
                title = "音量键翻页",
                checked = settings.volumeKeyPaging,
                onChange = { onSettingsChange(settings.copy(volumeKeyPaging = it)) },
            )
        }
        if (settings.volumeKeyPaging) {
            item(key = "volume-keys-hint") {
                Text(
                    text = "音量上键上一页，音量下键下一页；面板开着时音量键照常调音量。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }
        }
        item(key = "reset") {
            OutlinedButton(
                onClick = { onSettingsChange(ReaderDisplaySettings.DEFAULT) },
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .readerSheetTapRescue { onSettingsChange(ReaderDisplaySettings.DEFAULT) },
            ) {
                Text("恢复默认设置")
            }
        }
    }
}

@Composable
private fun SettingsSectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
private fun ThemePresetCard(
    preset: ReaderThemePalette,
    selected: Boolean,
    previewBackground: Color,
    previewForeground: Color,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .clickable(onClick = onClick)
            .readerSheetTapRescue(onClick),
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = previewBackground,
            border = BorderStroke(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) colors.primary else colors.outlineVariant,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = "文",
                    fontSize = 17.sp,
                    color = previewForeground,
                )
            }
        }
        Text(
            text = preset.name,
            fontSize = 11.sp,
            color = if (selected) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun ColorSwatchRow(
    title: String,
    swatches: List<String>,
    selected: String,
    useSuggestedForeground: Boolean,
    onSelect: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = Modifier.padding(top = 12.dp)) {
        Text(
            text = title,
            fontSize = 12.sp,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            swatches.forEach { hex ->
                val picked = selected.equals(hex, ignoreCase = true)
                val fill = readerColor(hex, colors.surfaceVariant)
                Surface(
                    onClick = { onSelect(hex) },
                    shape = CircleShape,
                    color = fill,
                    border = BorderStroke(
                        width = if (picked) 2.dp else 1.dp,
                        color = if (picked) colors.primary else colors.outlineVariant,
                    ),
                    modifier = Modifier.size(34.dp).readerSheetTapRescue { onSelect(hex) },
                ) {
                    if (picked && useSuggestedForeground) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "✓",
                                fontSize = 14.sp,
                                color = readerColor(suggestedForegroundFor(hex), colors.onSurface),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NumberStepperRow(
    title: String,
    value: Float,
    decimals: Int,
    step: Float,
    min: Float,
    max: Float,
    onValueChange: (Float) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val formatted = remember(value, decimals) { formatStepperValue(value, decimals) }
    var text by remember(formatted) { mutableStateOf(formatted) }
    var hadFocus by remember { mutableStateOf(false) }

    fun commit() {
        val parsed = text.trim().toFloatOrNull()?.takeIf { it.isFinite() }
        if (parsed == null) {
            text = formatted
            return
        }
        val next = roundStepperValue(parsed.coerceIn(min, max), decimals)
        text = formatStepperValue(next, decimals)
        if (next != value) onValueChange(next)
    }

    fun stepBy(delta: Float) {
        val base = text.trim().toFloatOrNull()?.takeIf { it.isFinite() } ?: value
        val next = roundStepperValue((base + delta).coerceIn(min, max), decimals)
        text = formatStepperValue(next, decimals)
        if (next != value) onValueChange(next)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = 14.sp,
            color = colors.onSurface,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = { stepBy(-step) },
            modifier = Modifier.size(40.dp).readerSheetTapRescue { stepBy(-step) },
        ) {
            Text(text = "−", fontSize = 22.sp, color = colors.onSurface)
        }
        OutlinedTextField(
            value = text,
            onValueChange = { raw ->
                val cleaned = raw.filter { it.isDigit() || (decimals > 0 && it == '.') }
                if (cleaned.length <= 7 && cleaned.count { it == '.' } <= 1) {
                    text = cleaned
                }
            },
            modifier = Modifier
                .width(80.dp)
                .focusRequester(focusRequester)
                .readerSheetTapRescue {
                    focusRequester.requestFocus()
                    keyboard?.show()
                }
                .onFocusChanged { state ->
                    if (hadFocus && !state.isFocused) commit()
                    hadFocus = state.isFocused
                },
            singleLine = true,
            textStyle = LocalTextStyle.current.copy(
                textAlign = TextAlign.Center,
                fontSize = 14.sp,
            ),
            keyboardOptions = KeyboardOptions(
                keyboardType = if (decimals > 0) KeyboardType.Decimal else KeyboardType.Number,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = {
                commit()
                focusManager.clearFocus()
            }),
        )
        IconButton(
            onClick = { stepBy(step) },
            modifier = Modifier.size(40.dp).readerSheetTapRescue { stepBy(step) },
        ) {
            Text(text = "+", fontSize = 22.sp, color = colors.onSurface)
        }
    }
}

private fun roundStepperValue(value: Float, decimals: Int): Float {
    if (decimals <= 0) return value.roundToInt().toFloat()
    val scale = when (decimals) {
        1 -> 10f
        2 -> 100f
        else -> 1000f
    }
    return (value * scale).roundToInt() / scale
}

private fun formatStepperValue(value: Float, decimals: Int): String =
    if (decimals <= 0) {
        value.roundToInt().toString()
    } else {
        String.format(Locale.US, "%.${decimals}f", value)
    }

@Composable
private fun ToggleRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            modifier = Modifier.readerSheetTapRescue { onChange(!checked) },
        )
    }
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
    )
}

@Composable
private fun PanelHint(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun readerColor(hex: String, fallback: Color): Color =
    if (hex.isBlank()) {
        fallback
    } else {
        runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)
    }

/** 选了底色之后给一个能读的文字颜色，避免深底深字。 */
private fun suggestedForegroundFor(backgroundHex: String): String {
    val color = runCatching { android.graphics.Color.parseColor(backgroundHex) }.getOrNull()
        ?: return "#1E1D1B"
    val luminance = (
        0.299f * android.graphics.Color.red(color) +
            0.587f * android.graphics.Color.green(color) +
            0.114f * android.graphics.Color.blue(color)
        ) / 255f
    return if (luminance < 0.48f) "#D6D3CC" else "#1E1D1B"
}
