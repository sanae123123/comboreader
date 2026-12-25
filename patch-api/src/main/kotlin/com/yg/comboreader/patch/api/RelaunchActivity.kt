package com.yg.comboreader.patch.api

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log

/**
 * 重启器：声明在独立进程（android:process=":relaunch"）里的透明 Activity。
 *
 * 主进程在可见状态下启动它 → 它拿到主进程 pid → 等自己的窗口可见后 kill 主进程 →
 * 从自己的可见窗口启动主界面（BAL 放行）→ 结束自己。
 *
 * 为什么不用 AlarmManager + PendingIntent：进程已经死了之后，系统会以 BAL_BLOCK
 * 拦下 Activity 启动（Android 14+，实测 Android 16 也会拦）。这里启动 Activity 的是
 * 一个真正可见的 Activity，所以不受该限制。
 */
class RelaunchActivity : Activity() {

    companion object {
        const val EXTRA_MAIN_PID = "main_pid"
        private const val TAG = "RelaunchActivity"
    }

    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 透明、无内容；只提供一次可见窗口。
    }

    override fun onResume() {
        super.onResume()
        if (started) {
            return
        }
        started = true
        // 等窗口真正可见（系统判定本 UID 有可见 Activity 之后）再启动主界面。
        window.decorView.postDelayed({ relaunchNow() }, 200)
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

        // 给系统一点时间处理启动请求，然后结束自己这个 :relaunch 进程。
        Handler(Looper.getMainLooper()).postDelayed({
            finish()
            Process.killProcess(Process.myPid())
        }, 300)
    }
}
