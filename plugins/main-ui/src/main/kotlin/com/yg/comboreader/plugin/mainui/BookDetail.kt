package com.yg.comboreader.plugin.mainui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.comboreader.ui.api.PageScaffold
import com.yg.comboreader.ui.api.PageTopBar
import com.yg.comboreader.ui.api.rememberPageScrollState
import com.yg.comboreader.book.api.Book

/**
 * 书籍详情整页。由封面 sharedBounds 长上来，返回缩回封面那块。
 *
 * 顶栏不是钉死的 Toolbar，而是 [PageScaffold] 的 header：返回箭头、书名、收藏都挂在
 * 会随滚动收起的那一条上 —— 和 PicaCompose 的详情页一致（返回箭头滚下去也会跟着收）。
 */
@Composable
internal fun BookDetailPage(
    book: Book,
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    onStartReading: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit,
) {
    val listState = rememberLazyListState()

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars),
        ) {
            PageScaffold(
                state = listState,
                header = {
                    PageTopBar(
                        title = book.title,
                        subtitle = book.author.ifBlank { "未知作者" },
                        onBack = onBack,
                        actions = {
                            IconButton(onClick = onToggleFavorite) {
                                Icon(
                                    imageVector = if (book.favorite) Icons.Filled.Favorite
                                    else Icons.Filled.FavoriteBorder,
                                    contentDescription = if (book.favorite) "取消收藏" else "收藏",
                                    tint = if (book.favorite) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                    )
                },
            ) { pad ->
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = pad,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item {
                        Spacer(Modifier.height(4.dp))
                        CoverBox(
                            book = book,
                            modifier = Modifier
                                .width(168.dp)
                                .aspectRatio(0.7f),
                        )
                    }

                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            MetaChip(book.format.uppercase())
                            MetaChip(book.readableSize)
                            MetaChip("已读 ${(book.progress * 100).toInt()}%")
                            if (book.favorite) MetaChip("已收藏")
                        }
                    }

                    item {
                        LinearProgressIndicator(
                            progress = { book.progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .height(4.dp),
                        )
                    }

                    item {
                        Row(
                            modifier = Modifier.padding(top = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(onClick = onStartReading) {
                                Text(if (book.progress > 0f) "继续阅读" else "开始阅读")
                            }
                            FilledTonalButton(onClick = onToggleFavorite) {
                                Text(if (book.favorite) "取消收藏" else "收藏")
                            }
                            TextButton(onClick = onDelete) {
                                Text("删除", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }

                    item {
                        Text(
                            text = "阅读页还没做。这一版是书库 + 书架 + 收藏 + 设置，加上页面变形和顶栏伸缩。",
                            fontSize = 11.sp,
                            modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetaChip(text: String) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun SectionTitle(text: String, hint: String? = null) {
    Column(modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp)) {
        Text(
            text = text,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (hint != null) {
            Text(text = hint, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}