package com.yg.comboreader.plugin.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

/**
 * Material3 ModalBottomSheet 的一个老毛病：内容列表 fling 结束后，sheet 的 nested scroll
 * 会用剩余速度调 settle()；即使 offset 已经在展开锚点上，仍会启动一次 300ms 的
 * no-op 动画。这期间 isAnimationRunning=true，sheet 的 draggable 会
 * `startDragImmediately` 并在 Initial 阶段消费掉 down，于是 sheet 里第一下点击被吞掉。
 *
 * - 根节点挂 [readerSheetTouchGuard]：sheet 明明在展开静止位置、却消费了 down 时，
 *   记下这是一个 false grab，并在 Main 阶段消费第一段移动，取消 sheet 自己的拖动。
 * - 各个可点控件再挂 [readerSheetTapRescue]：普通情况下完全让给控件自身的 clickable；
 *   只有 false grab 时，clickable 因为 down 被消费而不触发，由它补一次干净的单击。
 *
 * 另外 Element X Android 的同类问题（sheet 高度变化导致 anchored 状态永久卡死）由
 * ReaderPanels 里的 UnstuckSheetStateEffect 兜底；两个问题合起来正好覆盖「有时候点不动」。
 */
internal class ReaderSheetTouchGuard {
    /** sheet 在 Expanded 状态静止时的 offset，用来判断 down 发生时 sheet 是不是真的在动。 */
    var restOffset: Float? = null

    private var falseGrabPointerId: PointerId? = null

    fun markFalseGrab(id: PointerId) {
        falseGrabPointerId = id
    }

    fun clearFalseGrab(id: PointerId? = null) {
        if (id == null || falseGrabPointerId == id) {
            falseGrabPointerId = null
        }
    }

    fun isFalseGrab(id: PointerId): Boolean = falseGrabPointerId == id
}

internal val LocalReaderSheetTouchGuard = staticCompositionLocalOf<ReaderSheetTouchGuard?> { null }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberReaderSheetTouchGuard(sheetState: SheetState): ReaderSheetTouchGuard {
    val guard = remember { ReaderSheetTouchGuard() }
    LaunchedEffect(sheetState) {
        snapshotFlow {
            val offset = runCatching { sheetState.requireOffset() }.getOrNull()
            Triple(offset, sheetState.currentValue, sheetState.isAnimationRunningCompat())
        }.collectLatest { (offset, current, running) ->
            if (current == SheetValue.Expanded && !running && offset != null) {
                guard.restOffset = offset
            }
        }
    }
    return guard
}

/** Material3 1.3.2 的 SheetState 还没公开 isAnimationRunning（1.4.0 才公开），反射读内部状态。 */
@OptIn(ExperimentalMaterial3Api::class)
internal fun SheetState.isAnimationRunningCompat(): Boolean = runCatching {
    val anchored = javaClass
        .getMethod("getAnchoredDraggableState\$material3_release")
        .invoke(this) ?: return@runCatching false
    anchored.javaClass.getMethod("isAnimationRunning").invoke(anchored) as Boolean
}.getOrDefault(false)

@OptIn(ExperimentalMaterial3Api::class)
internal fun Modifier.readerSheetTouchGuard(
    sheetState: SheetState,
    guard: ReaderSheetTouchGuard,
): Modifier = pointerInput(sheetState, guard) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // down 没被消费 = sheet 没在动画里抢手势，交给内容自己的 clickable / 拖动逻辑。
        if (!down.isConsumed) {
            guard.clearFalseGrab()
            return@awaitEachGesture
        }
        val rest = guard.restOffset
        val offset = runCatching { sheetState.requireOffset() }.getOrNull()
        val atRest = rest != null && offset != null && abs(offset - rest) <= 1f
        if (
            !atRest ||
            sheetState.currentValue != SheetValue.Expanded ||
            sheetState.targetValue == SheetValue.Hidden
        ) {
            guard.clearFalseGrab()
            return@awaitEachGesture
        }

        guard.markFalseGrab(down.id)
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                if (change.positionChange() != Offset.Zero) {
                    // 消费第一段移动，让正在「假动画」的 sheet draggable 取消，别抢走拖动。
                    change.consume()
                    break
                }
            }
        } finally {
            guard.clearFalseGrab(down.id)
        }
    }
}

/**
 * 给面板里各个可点控件加的补点击：只在 down 被 sheet 误消费的那一下生效，
 * 正常情况完全走控件自己的 clickable，不会重复触发。
 */
@Composable
internal fun Modifier.readerSheetTapRescue(onClick: () -> Unit): Modifier {
    val guard = LocalReaderSheetTouchGuard.current ?: return this
    val currentOnClick by rememberUpdatedState(onClick)
    return pointerInput(guard) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!guard.isFalseGrab(down.id)) return@awaitEachGesture
            var totalDrag = Offset.Zero
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    val inside = change.position.x in 0f..size.width.toFloat() &&
                        change.position.y in 0f..size.height.toFloat()
                    if (inside && !change.isConsumed) {
                        change.consume()
                        currentOnClick()
                    }
                    break
                }
                if (change.isConsumed) break
                totalDrag += change.positionChange()
                if (totalDrag.getDistance() > slop) break
            }
        }
    }
}
