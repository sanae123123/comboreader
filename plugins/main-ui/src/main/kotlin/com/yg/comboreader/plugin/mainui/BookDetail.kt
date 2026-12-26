package com.yg.comboreader.plugin.mainui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.comboreader.book.api.Book
import com.yg.comboreader.book.api.BookContent
import com.yg.comboreader.book.api.Chapter
import com.yg.comboreader.ui.api.PageScaffold
import com.yg.comboreader.ui.api.PageTopBar

/**
 * 书籍详情整页。由封面 sharedBounds 长上来，返回缩回封面那块。
 *
 * 版式照 PicaCompose 的详情页来：
 * 封面 + 资料 → 操作胶囊 → 整条主色「继续阅读」卡 → 胶囊分区 → 章节列表。
 * 章节行也是 Pica 那种圆角小块：左边章节号，中间标题，右边「读到这里」或字数。
 */
@Composable
internal fun BookDetailPage(
    book: Book,
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    onStartReading: () -> Unit,
    onOpenChapter: (Chapter) -> Unit,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val chapters by produceState<List<Chapter>?>(initialValue = null, book.id, book.filePath) {
        value = BookContent.chapters(context, book)
    }
    val total = chapters?.size ?: 0
    val hasProgress = book.lastOpenedAt > 0L || book.progress > 0f
    val currentIndex = remember(book.progress, hasProgress, total) {
        when {
            total == 0 || !hasProgress -> -1
            book.progress <= 0f -> 0
            else -> (book.progress * total).toInt().coerceIn(0, total - 1)
        }
    }
    val percent = (book.progress * 100).toInt().coerceIn(0, 100)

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
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "detail-hero") {
                        DetailHero(book = book)
                    }

                    item(key = "detail-actions") {
                        DetailActions(
                            favorite = book.favorite,
                            onToggleFavorite = onToggleFavorite,
                            onDelete = onDelete,
                        )
                    }

                    item(key = "detail-resume") {
                        ResumeCard(
                            hasProgress = hasProgress,
                            chapterOrdinal = currentIndex + 1,
                            percent = percent,
                            onClick = onStartReading,
                        )
                    }

                    item(key = "detail-chapters-header") {
                        ChapterSectionHeader(
                            total = total,
                            loading = chapters == null,
                        )
                    }

                    val list = chapters
                    when {
                        list == null -> item(key = "chapters-loading") {
                            ChapterStateCard(loading = true, text = "正在解析章节…")
                        }

                        list.isEmpty() -> item(key = "chapters-empty") {
                            ChapterStateCard(
                                loading = false,
                                text = if (book.format.equals("pdf", true)) {
                                    "PDF 暂时不支持章节显示"
                                } else {
                                    "这本书解析不出章节"
                                },
                            )
                        }

                        else -> items(list, key = { "chapter-${it.index}" }) { chapter ->
                            ChapterRow(
                                chapter = chapter,
                                current = chapter.index == currentIndex,
                                onClick = { onOpenChapter(chapter) },
                            )
                        }
                    }

                    item(key = "detail-bottom") {
                        Spacer(Modifier.height(18.dp))
                    }
                }
            }
        }
    }
}

/** 详情页头：封面 + 标题 / 作者 / 信息胶囊。 */
@Composable
private fun DetailHero(book: Book) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CoverBox(
            book = book,
            modifier = Modifier
                .width(112.dp)
                .aspectRatio(3f / 4f),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = book.title,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onBackground,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = book.author.ifBlank { "未知作者" },
                fontSize = 13.sp,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MetaChip(book.format.uppercase())
                MetaChip(book.readableSize)
                MetaChip("已读 ${(book.progress * 100).toInt().coerceIn(0, 100)}%")
                if (book.favorite) MetaChip("已收藏")
            }
        }
    }
}

/** 点赞收藏那种胶囊：点过的填色，没点过的灰底。 */
@Composable
private fun DetailActions(
    favorite: Boolean,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ActionPill(
            icon = if (favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
            label = if (favorite) "已收藏" else "收藏",
            active = favorite,
            onClick = onToggleFavorite,
        )
        ActionPill(
            icon = Icons.Filled.Delete,
            label = "删除",
            active = true,
            activeContainer = colors.errorContainer,
            activeContent = colors.onErrorContainer,
            onClick = onDelete,
        )
    }
}

@Composable
private fun ActionPill(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    activeContainer: Color = MaterialTheme.colorScheme.primaryContainer,
    activeContent: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = if (active) activeContainer else colors.surfaceVariant,
        contentColor = if (active) activeContent else colors.onSurfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

/** 「继续阅读」：整条主色卡，左边说上次读到哪，右边给个往下看的箭头。 */
@Composable
private fun ResumeCard(
    hasProgress: Boolean,
    chapterOrdinal: Int,
    percent: Int,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = colors.primary,
        contentColor = colors.onPrimary,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (hasProgress) "继续阅读" else "开始阅读",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = when {
                        hasProgress && chapterOrdinal > 0 && percent > 0 ->
                            "上次读到 第 $chapterOrdinal 章 · 已读 $percent%"

                        hasProgress && chapterOrdinal > 0 -> "上次读到 第 $chapterOrdinal 章"
                        hasProgress -> "已读 $percent%"
                        else -> "从第一章开始读"
                    },
                    fontSize = 11.sp,
                    color = colors.onPrimary.copy(alpha = 0.85f),
                )
            }
            Text(
                text = if (hasProgress) "接着看" else "开始",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onPrimary,
            )
            Icon(
                imageVector = Icons.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.onPrimary,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(18.dp),
            )
        }
    }
}

/** 分区头：一个选中的胶囊加章节数，对应 PicaCompose 详情页的「章节 / 评论 / 推荐」。 */
@Composable
private fun ChapterSectionHeader(total: Int, loading: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
        ) {
            Text(
                text = "章节",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        Text(
            text = when {
                loading -> "正在读取目录"
                total > 0 -> "共 $total 章"
                else -> "没有章节"
            },
            fontSize = 11.sp,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun ChapterStateCard(loading: Boolean, text: String) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
            }
            Text(
                text = text,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 章节一行：章节号 + 标题 + 读到这里 / 字数。 */
@Composable
private fun ChapterRow(
    chapter: Chapter,
    current: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ordinal = chapter.index + 1
    val indent = chapter.depth.coerceIn(0, 3) * 10
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "第 $ordinal 章",
                fontSize = 12.sp,
                color = colors.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(64.dp),
            )
            Text(
                text = chapter.title.ifBlank { "第 $ordinal 章" },
                fontSize = 14.sp,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = indent.dp),
            )
            val suffix = when {
                current -> "读到这里"
                chapter.chars > 0 -> charCountLabel(chapter.chars)
                else -> null
            }
            if (suffix != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = suffix,
                    fontSize = 11.sp,
                    color = if (current) colors.primary else colors.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun charCountLabel(chars: Int): String = when {
    chars >= 10000 -> "%.1f万字".format(chars / 10000f)
    chars >= 1000 -> "${chars / 1000}千字"
    else -> "${chars}字"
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
