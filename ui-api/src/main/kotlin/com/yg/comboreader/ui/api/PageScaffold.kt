package com.yg.comboreader.ui.api

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.ScrollableState

/**
 * 顶栏的自动伸缩，和 PicaCompose 的 `HeaderCollapseState` 一个意思：
 *
 * - 手指往上推（列表往后翻）先攒距离，攒够「顶栏高度 + 8dp」才收起，一碰就藏会显得抖；
 * - 手指往下拉（往回翻）立刻露出来，不用等；
 * - 列表本来就滚不动 / 已经在顶上，就强制摆着，不然会一直缩着不回来。
 */
@Stable
private class HeaderCollapseState(private val scrollState: ScrollableState) : State<Boolean> {

    /** 收起顶栏要滚过多少像素，等顶栏量出高度后由容器填进来。 */
    var hideAfterPx: Float = Float.MAX_VALUE

    private var shown by mutableStateOf(true)
    private var accumulatedUp = 0f

    override val value: Boolean get() = shown

    val connection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            val dy = available.y
            when {
                // 手指往上推 = 内容往后翻。
                dy < 0f -> {
                    if (!scrollState.canScrollBackward) {
                        accumulatedUp = 0f
                        shown = true
                    } else if (scrollState.canScrollForward) {
                        accumulatedUp += -dy
                        if (shown && accumulatedUp >= hideAfterPx) shown = false
                    }
                }
                // 手指往下拉 = 往回翻，马上露出来。
                dy > 0f -> {
                    accumulatedUp = 0f
                    if (!shown && dy > 2f) shown = true
                }
            }
            return Offset.Zero
        }
    }
}

/**
 * 页面容器：一根钉在列表外面的顶栏 + 下面可滚动的内容。
 *
 * 顶栏不塞进列表当第一项，所以滚多远都不会被内容顶走，只会按 [HeaderCollapseState] 的规则收起／展开。
 */
@Composable
fun PageScaffold(
    state: ScrollableState,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    val headerState = remember(state) { HeaderCollapseState(state) }
    val margin = with(LocalDensity.current) { 8.dp.roundToPx() }
    var headerHeightPx by remember(headerState) { mutableStateOf(0) }
    headerState.hideAfterPx =
        if (header == null) Float.MAX_VALUE else (headerHeightPx + margin).toFloat()

    Column(modifier.fillMaxSize()) {
        if (header != null) {
            AnimatedVisibility(
                visible = headerState.value,
                enter = expandVertically(animationSpec = tween(durationMillis = 220)) +
                    fadeIn(tween(durationMillis = 160)),
                exit = shrinkVertically(animationSpec = tween(durationMillis = 220)) +
                    fadeOut(tween(durationMillis = 120)),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .onSizeChanged { size ->
                            // 只记第一次量到的高度，收起动画途中量出来的半截高度不算。
                            if (size.height > headerHeightPx) headerHeightPx = size.height
                        },
                ) {
                    header()
                }
            }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxSize()
                .nestedScroll(headerState.connection),
        ) {
            content(scaffoldPadding(hasHeader = header != null))
        }
    }
}

/** 列表内容的内边距：有钉住的顶栏时上边距收一点，别让标题和第一张卡之间空出两块间距。 */
private fun scaffoldPadding(hasHeader: Boolean): PaddingValues = PaddingValues(
    start = 16.dp,
    end = 16.dp,
    top = if (hasHeader) 6.dp else 4.dp,
    bottom = 24.dp,
)

/** 不需要顶栏伸缩、只是要一条干净的滚动区时用它。 */
@Composable
fun rememberPageScrollState(): ScrollableState = rememberScrollState()