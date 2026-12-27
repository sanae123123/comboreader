package com.yg.comboreader

import android.content.Context
import android.os.Build
import android.util.Log
import com.combo.core.model.PluginCrashInfo
import com.combo.core.runtime.PluginManager
import com.combo.core.runtime.ValidationStrategy
import com.combo.core.runtime.app.BaseHostApplication
import com.combo.core.security.crash.IPluginCrashCallback
import com.combo.core.security.crash.PluginCrashHandler
import com.yg.comboreader.patch.LegacyPatchInstaller
import timber.log.Timber

/**
 * 宿主只做三件事：起框架、配代理、装崩溃隔离。
 * 它**不认识任何具体功能**，TTS 引擎、以后的阅读器本体都以插件形式接入。
 */
class HostApp : BaseHostApplication(), IPluginCrashCallback {

    override fun attachBaseContext(base: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            try {
                // Android 7/8 没有 AppComponentFactory，只能在 Application 回调里
                // 反射把补丁 dex 插到 App 自己的 PathClassLoader 最前面。
                LegacyPatchInstaller.install(base.applicationInfo, base.classLoader)
            } catch (t: Throwable) {
                Log.w("HostApp", "低版本补丁注入失败，继续无补丁启动", t)
            }
        }
        super.attachBaseContext(base)
    }

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
    }

    override fun onFrameworkSetup(): suspend () -> Unit = {
        // 插件里的 Activity 通过这个宿主 Activity 代理启动
        PluginManager.proxyManager.setHostActivity(MainActivity::class.java)
        // 插件里的 Service（朗读播放）通过这个代理启动；需要同样在 Manifest 里占坑
        PluginManager.proxyManager.setServicePool(listOf(HostPluginService::class.java))
        // 插件与宿主同签，走严格校验；异签插件直接被拒
        PluginManager.setValidationStrategy(ValidationStrategy.Strict)
        PluginCrashHandler.setGlobalClashCallback(this@HostApp)
    }

    override fun onClassCastException(info: PluginCrashInfo): Boolean {
        Timber.e(info.throwable, "插件 ClassCastException: ${info.culpritPluginId}")
        return false
    }

    override fun onDependencyException(info: PluginCrashInfo): Boolean {
        Timber.e(info.throwable, "插件依赖缺失: ${info.culpritPluginId}")
        return false
    }

    override fun onResourceNotFoundException(info: PluginCrashInfo): Boolean {
        Timber.e(info.throwable, "插件资源缺失: ${info.culpritPluginId}")
        return false
    }

    override fun onApiIncompatibleException(info: PluginCrashInfo): Boolean {
        Timber.e(info.throwable, "插件 API 不兼容: ${info.culpritPluginId}")
        return false
    }

    override fun onOtherPluginException(info: PluginCrashInfo): Boolean {
        Timber.e(info.throwable, "插件异常: ${info.culpritPluginId}")
        return false
    }
}
