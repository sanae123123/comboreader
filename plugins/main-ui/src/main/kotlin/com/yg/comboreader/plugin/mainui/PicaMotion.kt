package com.yg.comboreader.plugin.mainui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 和 PicaCompose 同一套观感：
 *
 * 1. 二级页不是「弹窗」，是容器变形 —— 点哪本书，那块封面原地长成整页，返回时缩回去。
 * 2. 变形之外再叠一层很轻的淡入 + 缩放 + 上下位移，压得很浅，撞在一起也看不出来。
 * 3. 底栏用 pager 的页码驱动，换页时整页不重组。
 */

/** 源（封面）与目标（详情页）用同一个 key 各挂一次，变形就自己串起来。 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun SharedTransitionScope.overlayBounds(
    key: String,
    animatedVisibilityScope: AnimatedVisibilityScope,
): Modifier = Modifier.sharedBounds(
    sharedContentState = rememberSharedContentState(key = key),
    animatedVisibilityScope = animatedVisibilityScope,
    // 进出同一条固定时长曲线，关闭时页面才能一路缩回原处而不被掐断。
    boundsTransform = { _, _ -> tween(durationMillis = 320, easing = FastOutSlowInEasing) },
)

private const val PAGE_SCALE = 0.96f
private const val PAGE_SHIFT_DIVISOR = 80f

/** 二级页进出动画：变形之外的小位移。 */
internal fun overlayPageFade(): ContentTransform =
    fadeIn(tween(durationMillis = 260, delayMillis = 80)) +
        scaleIn(
            animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
            initialScale = PAGE_SCALE,
        ) +
        slideInVertically(
            animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
            initialOffsetY = { height -> (height / PAGE_SHIFT_DIVISOR).toInt() },
        ) togetherWith
        fadeOut(tween(durationMillis = 320)) +
        scaleOut(
            animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
            targetScale = PAGE_SCALE,
        ) +
        slideOutVertically(
            animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
            targetOffsetY = { height -> (height / PAGE_SHIFT_DIVISOR).toInt() },
        )

/** 整页底色：底色上叠两团柔光，深色模式自动跟着色板走。 */
@Composable
internal fun PicaBackdrop(modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val glow = scheme.primary.copy(alpha = 0.10f)
    val glow2 = scheme.tertiary.copy(alpha = 0.07f)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(scheme.background)
            .background(
                Brush.radialGradient(
                    colors = listOf(glow, scheme.background.copy(alpha = 0f)),
                    center = Offset(140f, 60f),
                    radius = 900f,
                ),
            )
            .background(
                Brush.radialGradient(
                    colors = listOf(glow2, scheme.background.copy(alpha = 0f)),
                    center = Offset(1000f, 1700f),
                    radius = 1100f,
                ),
            ),
    )
}

/** 预测性返回时整页最多缩掉的比例：够看出「退了一层」就行。 */
internal const val BACK_SHRINK_AMOUNT = 0.04f

/**
 * 预测性返回手势驱动的整页缩放进度。
 *
 * 复位动画必须跑在 composition 自己的协程里，不能跟在 `PredictiveBackHandler` 的回调协程里：
 * 返回确认后页面的 enabled 会变成 false，回调实例随即被取消，写在回调里的 animateTo 会一起被掐断，
 * 页面就停在半缩放状态。
 */
internal class PredictiveBackShrinkState(
    private val scope: CoroutineScope,
) {
    private val shrink = Animatable(0f)
    private var settleJob: Job? = null

    /** 0 = 原样，1 = 手势走到头。 */
    val progress: Float
        get() = shrink.value

    /** 跟手阶段：直接对齐手势进度，同时让正在进行的回弹让位。 */
    suspend fun snapTo(value: Float) {
        settleJob?.cancel()
        settleJob = null
        shrink.snapTo(value.coerceIn(0f, 1f))
    }

    /** 手势结束（确认或取消）后的复位，不依赖手势回调协程的存活。 */
    fun settle(committed: Boolean) {
        settleJob?.cancel()
        settleJob = scope.launch {
            shrink.animateTo(
                targetValue = 0f,
                animationSpec = tween(
                    durationMillis = if (committed) 320 else 180,
                    easing = FastOutSlowInEasing,
                ),
            )
        }
    }
}

@Composable
internal fun rememberPredictiveBackShrink(): PredictiveBackShrinkState {
    val scope = rememberCoroutineScope()
    return remember(scope) { PredictiveBackShrinkState(scope) }
}
