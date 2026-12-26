package com.yg.comboreader.ui.api

import android.os.Build
import android.view.View
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 弹窗被预测性返回手势推走时最多缩小多少。 */
private const val DIALOG_BACK_SHRINK = 0.08f

/** 弹窗被预测性返回手势推走时最多淡掉多少。 */
private const val DIALOG_BACK_FADE = 0.18f

/**
 * 和 Material3 [AlertDialog] 同一套参数，差别只在返回键：
 *
 * Compose 的 AlertDialog 目前通过普通 OnBackPressedCallback 拦截返回，系统看不到手势进度，
 * 所以既没有预测性动画，Android 16 三键导航长按返回也不会有预览。
 * 这里改为在弹窗窗口上挂 OnBackAnimationCallback，把进度推给卡片做缩放/淡出，
 * 手势取消就弹回，确认后落定再 dismiss。
 *
 * API 34 以下系统没有 OnBackAnimationCallback，保持 AlertDialog 原本的返回行为。
 */
@Composable
fun PredictiveBackAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    text: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    shape: Shape = AlertDialogDefaults.shape,
    containerColor: Color = AlertDialogDefaults.containerColor,
    iconContentColor: Color = AlertDialogDefaults.iconContentColor,
    titleContentColor: Color = AlertDialogDefaults.titleContentColor,
    textContentColor: Color = AlertDialogDefaults.textContentColor,
    tonalElevation: Dp = AlertDialogDefaults.TonalElevation,
    properties: DialogProperties = DialogProperties(),
) {
    val scope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    var progress by remember { mutableFloatStateOf(0f) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    var dismissing by remember { mutableStateOf(false) }
    var predictiveReady by remember { mutableStateOf(false) }

    fun cancelSettle() {
        settleJob?.cancel()
        settleJob = null
    }

    val animatedModifier = modifier.graphicsLayer {
        val pushed = progress.coerceIn(0f, 1f)
        val scale = 1f - DIALOG_BACK_SHRINK * pushed
        scaleX = scale
        scaleY = scale
        alpha = 1f - DIALOG_BACK_FADE * pushed
    }

    AlertDialog(
        onDismissRequest = currentOnDismiss,
        confirmButton = confirmButton,
        modifier = animatedModifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = {
            // text 槽在弹窗窗口里，OnBackInvokedDispatcher 只能从这里的 View 往上找。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                PredictiveBackDismissEffect(
                    onAvailability = { predictiveReady = it },
                    onProgressed = { value ->
                        if (!dismissing) {
                            cancelSettle()
                            progress = value.coerceIn(0f, 1f)
                        }
                    },
                    onCommit = {
                        if (!dismissing) {
                            dismissing = true
                            cancelSettle()
                            settleJob = scope.launch {
                                animate(progress, 1f, animationSpec = tween(120)) { value, _ ->
                                    progress = value
                                }
                                currentOnDismiss()
                            }
                        }
                    },
                    onCancel = {
                        if (!dismissing) {
                            cancelSettle()
                            settleJob = scope.launch {
                                animate(progress, 0f, animationSpec = tween(180)) { value, _ ->
                                    progress = value
                                }
                            }
                        }
                    },
                )
            }
            text()
        },
        shape = shape,
        containerColor = containerColor,
        iconContentColor = iconContentColor,
        titleContentColor = titleContentColor,
        textContentColor = textContentColor,
        tonalElevation = tonalElevation,
        properties = if (predictiveReady) properties.withoutBackPressDismiss() else properties,
    )
}

private fun DialogProperties.withoutBackPressDismiss(): DialogProperties = DialogProperties(
    dismissOnBackPress = false,
    dismissOnClickOutside = dismissOnClickOutside,
    securePolicy = securePolicy,
    usePlatformDefaultWidth = usePlatformDefaultWidth,
    decorFitsSystemWindows = decorFitsSystemWindows,
    windowTitle = windowTitle,
)

/**
 * 把弹窗窗口的返回动画回调接到 Compose 状态上。
 * 只有 API 34+ 会注册；返回回调为空（例如窗口没有 dispatcher）时，
 * 上层会让 AlertDialog 继续保持原本的 dismissOnBackPress。
 */
@Composable
private fun PredictiveBackDismissEffect(
    onAvailability: (Boolean) -> Unit,
    onProgressed: (Float) -> Unit,
    onCommit: () -> Unit,
    onCancel: () -> Unit,
) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return

    val view = LocalView.current
    val currentAvailability by rememberUpdatedState(onAvailability)
    val currentProgressed by rememberUpdatedState(onProgressed)
    val currentCommit by rememberUpdatedState(onCommit)
    val currentCancel by rememberUpdatedState(onCancel)

    DisposableEffect(view) {
        val registration = Api34.register(
            view = view,
            onProgressed = { currentProgressed(it) },
            onCancel = { currentCancel() },
            onCommit = { currentCommit() },
        )
        currentAvailability(registration != null)
        onDispose { registration?.close() }
    }
}

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private object Api34 {
    /** 注册弹窗窗口级别的返回动画回调；无法注册时返回 null。 */
    fun register(
        view: View,
        onProgressed: (Float) -> Unit,
        onCancel: () -> Unit,
        onCommit: () -> Unit,
    ): AutoCloseable? {
        val dispatcher = view.findOnBackInvokedDispatcher() ?: return null
        val callback = object : OnBackAnimationCallback {
            override fun onBackStarted(backEvent: BackEvent) = Unit

            override fun onBackProgressed(backEvent: BackEvent) {
                onProgressed(backEvent.progress)
            }

            override fun onBackInvoked() {
                onCommit()
            }

            override fun onBackCancelled() {
                onCancel()
            }
        }
        dispatcher.registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            callback,
        )
        return object : AutoCloseable {
            override fun close() {
                dispatcher.unregisterOnBackInvokedCallback(callback)
            }
        }
    }
}
