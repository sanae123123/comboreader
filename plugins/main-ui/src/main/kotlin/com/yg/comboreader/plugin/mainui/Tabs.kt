package com.yg.comboreader.plugin.mainui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.comboreader.ui.api.PageScaffold
import com.yg.comboreader.ui.api.PageTopBar
import com.yg.comboreader.ui.api.rememberPageScrollState
import com.yg.comboreader.book.api.Book

// ---------------- 主页 ----------------

/**
 * 主页照 Koodo Reader 的版式排：
 *
 * 1. 顶栏一行：大标题 + 一排圆形药丸按钮（更多 / 搜索 / 刷新）+ 一颗宽药丸「+ 导入」；
 * 2. 继续阅读：一张大卡片，左封面右信息，底部一条进度；
 * 3. 四个圆形快捷入口（收藏 / 最近加入 / 最近阅读 / 全部），浅色底 + 同色系图标；
 * 4. 白色大卡里三列书格，底部居中写总数。
 */
@Composable
internal fun HomeTab(
    books: List<Book>,
    busy: Boolean,
    onOpen: (Book) -> Unit,
    /** 继续阅读卡直接进正文 */
    onRead: (Book) -> Unit,
    onImport: () -> Unit,
    onGoShelf: () -> Unit,
    onGoFavorites: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    sourceOf: @Composable (Book) -> Modifier = { Modifier },
) {
    val reading = remember(books) {
        books.filter { it.lastOpenedAt > 0L }.maxByOrNull { it.lastOpenedAt } ?: books.firstOrNull()
    }
    val favorites = books.count { it.favorite }
    val listState = rememberLazyListState()

    PageScaffold(
        state = listState,
        header = {
            PageTopBar(
                title = "主页",
                actions = {
                    RoundIconButton(
                        icon = Icons.Filled.MoreVert,
                        description = "更多",
                        onClick = onOpenSettings,
                    )
                    Spacer(Modifier.width(8.dp))
                    RoundIconButton(
                        icon = Icons.Filled.Search,
                        description = "搜索",
                        onClick = onGoShelf,
                    )
                    Spacer(Modifier.width(8.dp))
                    RoundIconButton(
                        icon = Icons.Filled.Refresh,
                        description = "刷新书库",
                        onClick = onRefresh,
                    )
                    Spacer(Modifier.width(8.dp))
                    AddPillButton(busy = busy, onClick = onImport)
                },
            )
        },
    ) { pad ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = pad,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                ContinueCard(reading = reading, onOpen = onRead, onImport = onImport)
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    QuickAction("收藏", Icons.Filled.Favorite, PinkBg, PinkFg, favorites) { onGoFavorites() }
                    QuickAction("最近加入", Icons.Filled.DateRange, BlueBg, BlueFg, null) { onGoShelf() }
                    QuickAction("最近阅读", Icons.Filled.PlayArrow, GreenBg, GreenFg, null) { onGoShelf() }
                    QuickAction("全部", Icons.Filled.List, YellowBg, YellowFg, books.size, onGoShelf)
                }
            }

            item {
                HomeBooksCard(
                    books = books.take(9),
                    total = books.size,
                    onOpen = onOpen,
                    onAll = onGoShelf,
                    sourceOf = sourceOf,
                )
            }
        }
    }
}

// 快捷入口的配色：浅底 + 同色系深图标，四种色调分开，一眼能认出是不同去处。
private val PinkBg = Color(0xFFF8DCE2)
private val PinkFg = Color(0xFFD9687F)
private val BlueBg = Color(0xFFD8E8F6)
private val BlueFg = Color(0xFF4A93CB)
private val GreenBg = Color(0xFFD7EFE4)
private val GreenFg = Color(0xFF2F9E76)
private val YellowBg = Color(0xFFFBEBC9)
private val YellowFg = Color(0xFFCF9B2C)

/** 顶栏用的圆形药丸按钮。 */
@Composable
private fun RoundIconButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.size(44.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = description,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** 顶栏右端那颗宽药丸：+ 导入。 */
@Composable
private fun AddPillButton(busy: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        enabled = !busy,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.height(44.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = if (busy) "导入中…" else "导入",
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** 继续阅读：大卡片，左封面右信息。 */
@Composable
private fun ContinueCard(reading: Book?, onOpen: (Book) -> Unit, onImport: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (reading == null) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    text = "还没有开始读的书",
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "导入一本 epub 或 txt，这里会接着上次的位置。",
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onImport, modifier = Modifier.padding(top = 14.dp)) {
                    Text("导入第一本书")
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpen(reading) }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverBox(
                    book = reading,
                    modifier = Modifier.width(92.dp).aspectRatio(0.66f),
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = reading.title,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = reading.author.ifBlank { reading.format.uppercase() },
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "已读 ${(reading.progress * 100).toInt()}%",
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 10.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { reading.progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp),
                        strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                }
            }
        }
    }
}

/** 圆形快捷入口：浅色圆底 + 图标，下面一行小字。 */
@Composable
private fun QuickAction(
    label: String,
    icon: ImageVector,
    background: Color,
    foreground: Color,
    count: Int?,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 2.dp),
    ) {
        Box(
            modifier = Modifier
                .size(62.dp)
                .clip(CircleShape)
                .background(background),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                modifier = Modifier.size(26.dp),
                tint = foreground,
            )
        }
        Text(
            text = label,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 8.dp),
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (count != null) {
            Text(
                text = "$count 本",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 白色大卡里三列书格，底部写总数。 */
@Composable
private fun HomeBooksCard(
    books: List<Book>,
    total: Int,
    onOpen: (Book) -> Unit,
    onAll: () -> Unit,
    sourceOf: @Composable (Book) -> Modifier,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            if (books.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(120.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "书架还是空的",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                books.chunked(3).forEachIndexed { index, rowBooks ->
                    if (index > 0) Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        rowBooks.forEach { book ->
                            BookCell(
                                book = book,
                                onClick = { onOpen(book) },
                                modifier = Modifier.weight(1f),
                                sourceModifier = sourceOf(book),
                            )
                        }
                        // 末行不满三格时补空位，免得封面被拉宽
                        repeat(3 - rowBooks.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            Text(
                text = "共 $total 本",
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onAll)
                    .padding(top = 16.dp, bottom = 2.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------- 书架 ----------------

@Composable
internal fun ShelfTab(
    books: List<Book>,
    busy: Boolean,
    onOpen: (Book) -> Unit,
    onImport: () -> Unit,
    sourceOf: @Composable (Book) -> Modifier = { Modifier },
) {
    val gridState = rememberLazyGridState()
    PageScaffold(
        state = gridState,
        header = {
            PageTopBar(
                title = "书架",
                subtitle = if (books.isEmpty()) "还没有书" else "共 ${books.size} 本",
                actionLabel = if (busy) "导入中…" else "导入",
                actionEnabled = !busy,
                onAction = onImport,
            )
        },
    ) { pad ->
        if (books.isEmpty()) {
            EmptyHint(
                title = "书架是空的",
                subtitle = "导入 epub / txt 开始读",
                buttonLabel = "导入第一本书",
                onButton = onImport,
                modifier = Modifier.fillMaxSize().padding(pad),
            )
        } else {
            BookGrid(
                state = gridState,
                books = books,
                onOpen = onOpen,
                sourceOf = sourceOf,
                contentPadding = pad,
            )
        }
    }
}

// ---------------- 收藏 ----------------

@Composable
internal fun FavoritesTab(
    books: List<Book>,
    onOpen: (Book) -> Unit,
    onGoShelf: () -> Unit,
    sourceOf: @Composable (Book) -> Modifier = { Modifier },
) {
    val favorites = remember(books) { books.filter { it.favorite } }
    val gridState = rememberLazyGridState()
    PageScaffold(
        state = gridState,
        header = {
            PageTopBar(
                title = "收藏",
                subtitle = if (favorites.isEmpty()) "还没有收藏" else "共 ${favorites.size} 本",
            )
        },
    ) { pad ->
        if (favorites.isEmpty()) {
            EmptyHint(
                title = "收藏夹是空的",
                subtitle = "在书籍详情里点「收藏」，就会出现在这里",
                buttonLabel = "去书架看看",
                onButton = onGoShelf,
                modifier = Modifier.fillMaxSize().padding(pad),
            )
        } else {
            BookGrid(
                state = gridState,
                books = favorites,
                onOpen = onOpen,
                sourceOf = sourceOf,
                contentPadding = pad,
            )
        }
    }
}

// ---------------- 可复用小块 ----------------

@Composable
internal fun EmptyHint(
    title: String,
    subtitle: String,
    buttonLabel: String,
    onButton: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onButton, modifier = Modifier.padding(top = 18.dp)) {
                Text(buttonLabel)
            }
        }
    }
}

@Composable
private fun BookGrid(
    state: LazyGridState,
    books: List<Book>,
    onOpen: (Book) -> Unit,
    sourceOf: @Composable (Book) -> Modifier,
    contentPadding: PaddingValues,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        state = state,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        items(books, key = { it.id }) { book ->
            BookCell(
                book = book,
                onClick = { onOpen(book) },
                modifier = Modifier.fillMaxWidth(),
                sourceModifier = sourceOf(book),
            )
        }
    }
}

@Composable
internal fun BookCell(
    book: Book,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    sourceModifier: Modifier = Modifier,
) {
    Column(modifier = modifier.clickable(onClick = onClick)) {
        CoverBox(
            book = book,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.7f)
                .then(sourceModifier),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = book.title,
            fontSize = 13.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = book.author.ifBlank { book.format.uppercase() },
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (book.progress > 0f) {
            Spacer(Modifier.height(4.dp))
            LinearProgressIndicator(
                progress = { book.progress },
                modifier = Modifier.fillMaxWidth().height(3.dp),
            )
        }
    }
}

@Composable
internal fun CoverBox(book: Book, modifier: Modifier = Modifier) {
    val bmp = remember(book.coverPath) {
        book.coverPath?.let { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() }
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = book.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = book.title.take(1),
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}