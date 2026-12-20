package com.yg.comboreader

import com.combo.core.model.PluginCrashInfo
import com.combo.core.runtime.PluginManager
import com.combo.core.runtime.ValidationStrategy
import com.combo.core.runtime.app.BaseHostApplication
import com.combo.core.security.crash.IPluginCrashCallback
import com.combo.core.security.crash.PluginCrashHandler
import timber.log.Timber

/**
 * 宿主只做三件事：起框架、配代理、装崩溃隔离。
 * 它**不认识任何具体功能**，TTS 引擎、以后的阅读器本体都以插件形式接入。
 */
class HostApp : BaseHostApplication(), IPluginCrashCallback {

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
    }

    override fun onFrameworkSetup(): suspend () -> Unit = {
        // 插件里的 Activity 通过这个宿主 Activity 代理启动
        PluginManager.proxyManager.setHostActivity(MainActivity::class.java)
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