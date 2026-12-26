package com.yg.comboreader.patch.api

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * 重启界面：声明在独立进程（android:process=":relaunch"）里。
 *
 * 主进程在可见状态下启动它 → 它拿到主进程 pid → 窗口可见后先展示重启界面 →
 * 停留一下让用户看到提示 → kill 主进程 → 从自己的可见窗口启动主界面（BAL 放行）→
 * 新主界面拉起后结束自己。
 *
 * 为什么不用 AlarmManager + PendingIntent：进程已经死了之后，系统会以 BAL_BLOCK
 * 拦下 Activity 启动（Android 14+，实测 Android 16 也会拦）。这里启动 Activity 的是
 * 一个真正可见的 Activity，所以不受该限制。
 */
class RelaunchActivity : Activity() {

    companion object {
        const val EXTRA_MAIN_PID = "main_pid"
        private const val TAG = "RelaunchActivity"

        /** 重启界面至少展示这么久，再结束主进程。 */
        private const val RESTART_SCREEN_MS = 900L

        /** 拉起新主界面后，留一点时间给它创建窗口，避免闪回桌面。 */
        private const val NEW_MAIN_GRACE_MS = 800L

        private const val BG_TOP = 0xFFF7F9FF.toInt()
        private const val BG_BOTTOM = 0xFFE6EDFF.toInt()
        private const val ACCENT = 0xFF3B5BFE.toInt()
        private const val TEXT_PRIMARY = 0xFF101828.toInt()
        private const val TEXT_SECONDARY = 0xFF667085.toInt()
        private const val TEXT_TERTIARY = 0xFF98A2B3.toInt()
    }

    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildRestartView())
    }

    override fun onResume() {
        super.onResume()
        if (started) {
            return
        }
        started = true
        // 等窗口真正可见（系统判定本 UID 有可见 Activity、重启界面已经画出来）再重启。
        window.decorView.postDelayed({ relaunchNow() }, RESTART_SCREEN_MS)
    }

    private fun relaunchNow() {
        val mainPid = intent.getIntExtra(EXTRA_MAIN_PID, -1)
        Log.i(TAG, "开始重启：kill main pid=$mainPid, my pid=${Process.myPid()}")
        if (mainPid > 0 && mainPid != Process.myPid()) {
            Process.killProcess(mainPid)
        }

        val launch = packageManager.getLaunchIntentForPackage(packageName)
        if (launch == null) {
            Log.w(TAG, "没有启动 Intent，放弃重启")
            finish()
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        try {
            startActivity(launch)
        } catch (t: Throwable) {
            Log.w(TAG, "拉起主界面失败", t)
        }

        // 给新主界面一点启动时间，然后结束自己这个 :relaunch 进程。
        Handler(Looper.getMainLooper()).postDelayed({
            finish()
            Process.killProcess(Process.myPid())
        }, NEW_MAIN_GRACE_MS)
    }

    /** 用系统 View 拼一个轻量重启界面，不引入 Compose/Material 依赖。 */
    private fun buildRestartView(): View {
        val root = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(BG_TOP, BG_BOTTOM),
            )
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32), 0, dp(32), 0)
        }
        root.addView(
            column,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )

        val iconBox = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(24f)
                setColor(Color.WHITE)
            }
            elevation = dpF(12f)
        }
        val iconRes = resources.getIdentifier("ic_icon", "mipmap", packageName)
        val iconDrawable = (if (iconRes != 0) {
            runCatching { resources.getDrawable(iconRes, theme) }.getOrNull()
        } else {
            null
        }) ?: runCatching { packageManager.getApplicationIcon(packageName) }.getOrNull()
        val icon = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setImageDrawable(iconDrawable)
        }
        iconBox.addView(icon, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))
        column.addView(iconBox, LinearLayout.LayoutParams(dp(88), dp(88)))

        column.addView(
            text("COMBO READER", 12f, ACCENT, bold = true, letterSpacing = 0.16f),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(28) },
        )
        column.addView(
            text("正在重启", 26f, TEXT_PRIMARY, bold = true),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) },
        )
        column.addView(
            text("正在应用新的插件补丁，请稍候", 14f, TEXT_SECONDARY),
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) },
        )

        val progress = ProgressBar(this, null, android.R.attr.progressBarStyle).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(ACCENT)
            minimumWidth = dp(32)
            minimumHeight = dp(32)
        }
        column.addView(progress, LinearLayout.LayoutParams(dp(32), dp(32)).apply { topMargin = dp(28) })

        val footer = text("ComboLite · Plugin Framework", 11f, TEXT_TERTIARY, letterSpacing = 0.06f)
        root.addView(
            footer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply { bottomMargin = dp(54) },
        )

        // 轻微入场动画：整体淡入 + 图标回调缩放。
        root.alpha = 0f
        iconBox.scaleX = 0.9f
        iconBox.scaleY = 0.9f
        root.animate().alpha(1f).setDuration(220L).start()
        iconBox.animate().scaleX(1f).scaleY(1f).setDuration(320L).start()

        return root
    }

    private fun text(
        value: String,
        sizeSp: Float,
        color: Int,
        bold: Boolean = false,
        letterSpacing: Float? = null,
    ): TextView = TextView(this).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        if (bold) {
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        }
        if (letterSpacing != null) {
            this.letterSpacing = letterSpacing
        }
        includeFontPadding = false
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun dpF(value: Float): Float = value * resources.displayMetrics.density
}
