package com.yg.comboreader.patch.api

import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.combo.core.model.LoadedPluginInfo
import com.combo.core.runtime.PluginManager
import com.combo.core.runtime.loader.IPluginFinder
import com.combo.core.runtime.loader.PluginClassLoader
import com.yg.comboreader.patch.RuntimeMixinEngine
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * 插件之间 mixin 的运行时支持。
 *
 * 补丁管理插件在 onLoad 里调用 [prepare] 建立索引；之后框架每次在插件实例化前通过
 * `PluginPatchHooks` 回调，补丁管理插件调用 [installIfNeeded]：
 *  - 只看已经成功加载的源插件，且源插件 `loadPriority` 必须高于目标插件；
 *  - 把源插件里目标属于这个插件的 @Mixin 类抽出来，生成一份只含该插件目标类的补丁 dex；
 *  - 在入口类加载前，把目标插件的 `PluginClassLoader` 换成 dexPath 前缀为补丁 dex 的实例。
 *
 * 这样目标插件首次加载入口类时拿到的就是打过补丁的版本，不需要重启整个 App。
 * 宿主补丁（目标类在宿主 APK 里）仍然走 PatchHost 的“下次启动生效”流程。
 */
object PluginPatchRuntime {

    private const val TAG = "PluginPatchRuntime"
    private const val META_LOAD_PRIORITY = "plugin.loadPriority"

    private val patches = ConcurrentHashMap<String, PatchEntry>()

    @Volatile
    private var snapshot: Snapshot? = null

    data class PatchEntry(
        val targetPluginId: String,
        val dexFile: File,
        val sourcePluginIds: List<String>,
    )

    data class Report(
        val targetCount: Int,
        val refCount: Int,
        val targets: Map<String, List<String>>,
    ) {
        override fun toString(): String =
            "目标插件 $targetCount 个，关系 $refCount 条，$targets"
    }

    private data class PluginRuntimeInfo(
        val pluginId: String,
        val apkPath: String,
        val versionName: String,
        val versionCode: Long,
        val priority: Int,
    )

    private data class Snapshot(
        val plugins: Map<String, PluginRuntimeInfo>,
        val index: PluginMixinIndex.Index,
    )

    /** 读取已启用插件的 APK，建立「源插件 → 目标插件」索引。重复调用安全。 */
    fun prepare(app: Application): Report {
        val installed = try {
            PluginManager.getAllInstallPlugins().filter { it.enabled }
        } catch (t: Throwable) {
            Log.w(TAG, "读取已安装插件失败", t)
            emptyList()
        }
        val apks = LinkedHashMap<String, File>()
        val infos = LinkedHashMap<String, PluginRuntimeInfo>()
        for (info in installed) {
            val apk = File(info.path)
            apks[info.id] = apk
            infos[info.id] = PluginRuntimeInfo(
                pluginId = info.id,
                apkPath = info.path,
                versionName = info.versionName,
                versionCode = info.versionCode,
                priority = readLoadPriority(app, info.path),
            )
        }
        val index = PluginMixinIndex.scan(apks)
        snapshot = Snapshot(infos, index)

        val targets = LinkedHashMap<String, MutableList<String>>()
        for (ref in index.refs()) {
            targets.getOrPut(ref.targetPluginId) { ArrayList() }.add(ref.sourcePluginId)
        }
        val report = Report(
            targetCount = targets.size,
            refCount = index.refs().size,
            targets = targets.mapValues { it.value.distinct() },
        )
        Log.i(TAG, "插件间 mixin 准备完成：$report")
        return report
    }

    /**
     * 目标插件实例化前调用。返回 true 表示已经换上带补丁的 PluginClassLoader。
     */
    fun installIfNeeded(
        app: Application,
        targetPluginId: String,
        apkPath: String,
        classLoader: ClassLoader,
    ): Boolean {
        val snap = snapshot ?: run {
            prepare(app)
            snapshot
        } ?: return false
        val target = snap.plugins[targetPluginId] ?: return false
        val refs = snap.index.refsForTarget(targetPluginId)
        if (refs.isEmpty()) {
            return false
        }

        val loadedIds = try {
            PluginManager.getAllPluginInstances().keys
        } catch (t: Throwable) {
            Log.w(TAG, "读取已加载插件失败", t)
            emptySet()
        }
        val eligibleSources = refs.asSequence()
            .filter { it.sourcePluginId != targetPluginId }
            .filter { it.sourcePluginId in loadedIds }
            .filter { (snap.plugins[it.sourcePluginId]?.priority ?: Int.MIN_VALUE) > target.priority }
            .map { it.sourcePluginId }
            .distinct()
            .toList()
        if (eligibleSources.isEmpty()) {
            Log.i(TAG, "目标插件 $targetPluginId 没有已加载且优先级更高的 mixin 源，跳过")
            return false
        }

        val orderedSources = eligibleSources.sortedWith(
            compareByDescending<String> { snap.plugins[it]?.priority ?: 0 }.thenBy { it },
        )
        val workDir = File(app.codeCacheDir, "plugin-mixin")
        val sourceDir = File(workDir, "sources").apply { mkdirs() }
        val dexDir = File(workDir, "dex").apply { mkdirs() }
        val bundles = ArrayList<RuntimeMixinEngine.Bundle>()
        for (sourceId in orderedSources) {
            val source = snap.plugins[sourceId] ?: continue
            val targetClasses = refs.filter { it.sourcePluginId == sourceId }
                .map { it.targetClass }
                .toSet()
            val mixinBytes = try {
                MixinDexExtractor.extract(File(source.apkPath), targetClasses, emptySet())
            } catch (t: Throwable) {
                Log.w(TAG, "提取 ${sourceId} 的 mixin 失败", t)
                null
            } ?: continue
            val sha = sha256(mixinBytes)
            val mixinDex = File(
                sourceDir,
                "${safeId(targetPluginId)}-${safeId(sourceId)}-${sha.take(12)}.dex",
            )
            if (!mixinDex.isFile) {
                mixinDex.writeBytes(mixinBytes)
            }
            bundles.add(
                RuntimeMixinEngine.Bundle(
                    sourceId,
                    source.versionName,
                    source.versionCode,
                    mixinDex.absolutePath,
                    sha,
                    source.priority,
                ),
            )
        }
        if (bundles.isEmpty()) {
            Log.i(TAG, "目标插件 $targetPluginId 没有可用的 mixin 源补丁")
            return false
        }

        val tempOut = File(dexDir, "${safeId(targetPluginId)}-${System.nanoTime()}.tmp.dex")
        val result = try {
            RuntimeMixinEngine.applyToPlugin(apkPath, bundles, tempOut)
        } catch (t: Throwable) {
            Log.w(TAG, "生成插件补丁失败: $targetPluginId", t)
            null
        }
        if (result?.patchDex == null || result.appliedIds.isEmpty()) {
            tempOut.delete()
            Log.i(TAG, "目标插件 $targetPluginId 的 mixin 没有命中目标类")
            return false
        }
        val sha = sha256(tempOut)
        val finalFile = File(dexDir, "${safeId(targetPluginId)}-${sha.take(16)}.dex")
        if (!finalFile.isFile) {
            if (!tempOut.renameTo(finalFile)) {
                tempOut.delete()
                Log.w(TAG, "插件补丁 dex 落盘失败: ${finalFile.absolutePath}")
                return false
            }
        } else {
            tempOut.delete()
        }
        try {
            finalFile.setReadOnly()
        } catch (t: Throwable) {
            Log.w(TAG, "设置插件补丁只读失败: ${finalFile.absolutePath}", t)
        }

        val replacement = swapClassLoader(app, targetPluginId, apkPath, classLoader, finalFile) ?: return false
        patches[targetPluginId] = PatchEntry(targetPluginId, finalFile, orderedSources)
        Log.i(
            TAG,
            "目标插件 $targetPluginId 已应用插件间 mixin：源=$orderedSources，补丁=${finalFile.name}，loader=${replacement.javaClass.simpleName}",
        )
        return true
    }

    /** 返回已经挂上的插件补丁，调试/UI 用。 */
    fun patchOf(pluginId: String): PatchEntry? = patches[pluginId]

    private fun swapClassLoader(
        app: Application,
        targetPluginId: String,
        apkPath: String,
        oldClassLoader: ClassLoader,
        patchDex: File,
    ): PluginClassLoader? {
        val old = oldClassLoader as? PluginClassLoader
        if (old == null) {
            Log.w(TAG, "目标插件 $targetPluginId 的 ClassLoader 不是 PluginClassLoader，跳过注入")
            return null
        }
        val loaded = try {
            PluginManager.getPluginInfo(targetPluginId)
        } catch (t: Throwable) {
            Log.w(TAG, "读取目标插件运行信息失败: $targetPluginId", t)
            null
        }
        if (loaded == null || loaded.classLoader !== old) {
            Log.w(TAG, "目标插件 $targetPluginId 的 LoadedPluginInfo/ClassLoader 不匹配，跳过注入")
            return null
        }
        val finder = try {
            val field = PluginClassLoader::class.java.getDeclaredField("pluginFinder")
            field.isAccessible = true
            field.get(old) as? IPluginFinder
        } catch (t: Throwable) {
            Log.w(TAG, "读取 PluginFinder 失败，仍继续但不跨插件找类", t)
            null
        }
        val nativeLib = File(File(apkPath).parentFile, "lib/${Build.SUPPORTED_ABIS[0]}")
        val libPath = if (nativeLib.isDirectory) nativeLib.absolutePath else null
        // API 24/25 的 DexClassLoader 还要求非空 optimizedDirectory；API 26+ 已忽略该参数。
        val optimizedDirectory = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            File(app.codeCacheDir, "plugin-mixin-opt/${safeId(targetPluginId)}")
                .apply { mkdirs() }
                .absolutePath
        } else {
            null
        }
        val replacement = try {
            PluginClassLoader(
                targetPluginId,
                patchDex.absolutePath + File.pathSeparator + apkPath,
                optimizedDirectory,
                libPath,
                old.parent,
                finder,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "创建带补丁的 PluginClassLoader 失败: $targetPluginId", t)
            return null
        }
        try {
            val field = LoadedPluginInfo::class.java.getDeclaredField("classLoader")
            field.isAccessible = true
            field.set(loaded, replacement)
        } catch (t: Throwable) {
            Log.w(TAG, "替换 LoadedPluginInfo.classLoader 失败: $targetPluginId", t)
            return null
        }
        return replacement
    }

    private fun readLoadPriority(app: Application, apkPath: String): Int {
        return try {
            val pm = app.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    apkPath,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkPath, PackageManager.GET_META_DATA)
            }
            when (val value = info?.applicationInfo?.metaData?.get(META_LOAD_PRIORITY)) {
                is Number -> value.toInt()
                is String -> value.trim().toIntOrNull() ?: 0
                else -> 0
            }
        } catch (t: Throwable) {
            Log.w(TAG, "读取插件加载优先级失败: $apkPath", t)
            0
        }
    }

    private fun safeId(id: String): String = id.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun sha256(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun sha256(file: File): String = sha256(file.readBytes())
}
