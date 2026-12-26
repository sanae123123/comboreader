package com.yg.comboreader.patch

import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import dalvik.system.DexClassLoader
import java.io.File

/**
 * Android 7.0–8.1 的补丁入口。
 *
 * 这些版本没有 `android:appComponentFactory`，所以拿不到“Application 创建前”的
 * classloader。改为在 `HostApp.attachBaseContext` 里生成补丁 dex，然后反射拿到 App
 * 自己的 `BaseDexClassLoader.pathList.dexElements`，把补丁 Element 排到最前面。
 *
 * 只能影响注入之后才首次加载的类（例如 PluginLifecycleManager）；Application /
 * BaseHostApplication 这类已经加载的类无法替换。API 28+ 不走这里。
 */
internal object LegacyPatchInstaller {

    private const val TAG = "LegacyPatchInstaller"

    @Volatile
    private var installed = false

    /** 防止 DexClassLoader 被 GC 提前回收；它只提供 dexElements，不会作为类定义者保留。 */
    @Volatile
    private var patchLoader: DexClassLoader? = null

    fun install(ai: ApplicationInfo, targetLoader: ClassLoader) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return
        }
        if (installed) {
            Log.i(TAG, "低版本补丁已经注入，跳过重复调用")
            return
        }
        val patchDexes = PatchBoot.prepare(ai)
        if (patchDexes.isEmpty()) {
            Log.i(TAG, "低版本没有可用补丁")
            return
        }
        try {
            val optDir = File(ai.dataDir, "code_cache/legacy-patch-opt").apply { mkdirs() }
            val loader = DexClassLoader(
                patchDexes.joinToString(File.pathSeparator) { it.absolutePath },
                optDir.absolutePath,
                ai.nativeLibraryDir,
                targetLoader.parent,
            )
            val baseDexClass = Class.forName("dalvik.system.BaseDexClassLoader")
            val pathListField = baseDexClass.getDeclaredField("pathList").apply { isAccessible = true }
            val targetPathList = pathListField.get(targetLoader)
                ?: throw IllegalStateException("target classloader has no pathList")
            val elementsField = targetPathList.javaClass.getDeclaredField("dexElements")
                .apply { isAccessible = true }
            val targetElements = elementsField.get(targetPathList) as Array<*>
            val patchPathList = pathListField.get(loader)
                ?: throw IllegalStateException("patch classloader has no pathList")
            val patchElements = elementsField.get(patchPathList) as Array<*>
            if (patchElements.isEmpty()) {
                Log.w(TAG, "补丁 loader 没有 dexElements，跳过注入")
                return
            }

            val componentType = targetElements.javaClass.componentType
                ?: throw IllegalStateException("dexElements has no component type")
            val merged = java.lang.reflect.Array.newInstance(
                componentType,
                patchElements.size + targetElements.size,
            )
            for (i in patchElements.indices) {
                java.lang.reflect.Array.set(merged, i, patchElements[i])
            }
            for (i in targetElements.indices) {
                java.lang.reflect.Array.set(merged, patchElements.size + i, targetElements[i])
            }
            elementsField.set(targetPathList, merged)
            patchLoader = loader
            installed = true
            Log.i(
                TAG,
                "已通过反射把 ${patchElements.size} 个补丁 dex 前置到 App PathClassLoader；" +
                    "补丁=${patchDexes.joinToString { it.name }}",
            )
        } catch (t: Throwable) {
            Log.w(TAG, "低版本反射注入补丁失败，应用继续无补丁运行", t)
        }
    }
}
