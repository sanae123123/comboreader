package com.yg.comboreader.patch

import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.core.app.CoreComponentFactory

/**
 * 宿主补丁引导。
 *
 * 系统在创建 Application 之前调用 [instantiateClassLoader]，我们在这里把补丁 dex 排到
 * base APK 前面，返回一个新的 classloader。之后 HostApp、com.combo.core.*、插件类都从
 * 这个 loader 解析；没有补丁或任何一步失败时原样返回系统给的 loader。
 *
 * 这个类（以及它用到的 Boot 类）会被系统原来的 classloader 加载，所以这里不能引用
 * 任何 App 自己的类，否则新旧 loader 会各有一份同名类。
 */
class PatchFactory : CoreComponentFactory() {

    override fun instantiateClassLoader(cl: ClassLoader, aInfo: ApplicationInfo): ClassLoader =
        try {
            PatchBoot.create(cl, aInfo) ?: cl
        } catch (t: Throwable) {
            Log.w("PatchBoot", "补丁引导失败，回退原 loader", t)
            cl
        }
}
