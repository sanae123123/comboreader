package com.yg.comboreader.patch

import android.content.pm.ApplicationInfo
import android.util.Log
import com.yg.comboreader.BuildConfig
import com.yg.comboreader.patch.api.PatchSettings
import dalvik.system.DexClassLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 补丁引导的实际逻辑：读 `files/patches/manifest.json`，校验后准备补丁 dex。
 *
 * 两种入口：
 *  - Android 9+：`PatchFactory` 在 AppComponentFactory 阶段调用 [create]，把补丁 dex
 *    和 base APK 一起放进新的 DexClassLoader。
 *  - Android 7/8：`HostApp.attachBaseContext` 调 [LegacyPatchInstaller]，把同一批补丁
 *    dex 反射前置到 App 自己的 PathClassLoader。
 *
 * 清单格式：
 * {
 *   "hostId": "0.1.0#1",
 *   "patches": [
 *     { "id": "demo", "dex": "patch-demo.dex", "sha256": "…", "priority": 100, "enabled": true }
 *   ]
 * }
 * hostId 与宿主 manifest 里的 HOST_ID meta-data 对齐。运行时 mixin 默认允许跨版本
 * 逐个注入点尝试（见 PatchSettings），静态补丁 dex 仍要求 hostId 严格匹配。
 *
 * 补丁是「运行时数据」：宿主启动之后可以下载/替换这个目录里的文件，下次进程启动生效。
 */
internal object PatchBoot {

    private const val TAG = "PatchBoot"
    private const val HOST_ID_META = "com.yg.comboreader.patch.HOST_ID"

    /**
     * 读宿主版本标识。进程启动时 ApplicationInfo 通常没有带 GET_META_DATA，
     * metaData 读不到；这时用编译期写进 BuildConfig 的同一个值兜底（常量会被内联）。
     */
    private fun readHostId(ai: ApplicationInfo): String? {
        val fromManifest = ai.metaData?.getString(HOST_ID_META)
        if (!fromManifest.isNullOrEmpty()) {
            return fromManifest
        }
        return BuildConfig.HOST_PATCH_ID.takeIf { it.isNotEmpty() }
    }

    fun create(cl: ClassLoader, ai: ApplicationInfo): ClassLoader? {
        val patchDexes = prepare(ai)
        if (patchDexes.isEmpty()) {
            return null
        }
        val paths = ArrayList<String>(patchDexes.size + 2)
        for (dex in patchDexes) {
            paths.add(dex.absolutePath)
        }
        paths.add(ai.sourceDir)
        ai.splitSourceDirs?.let { paths.addAll(it) }

        val optDir = File(ai.dataDir, "code_cache/patch-opt").apply { mkdirs() }
        val loader = DexClassLoader(
            paths.joinToString(File.pathSeparator),
            optDir.absolutePath,
            ai.nativeLibraryDir,
            cl.parent,
        )
        Log.i(TAG, "补丁 loader 就绪：${patchDexes.joinToString { it.name }}")
        return loader
    }

    /**
     * 生成/收集本次启动可用的补丁 dex，返回顺序就是优先级：runtime-patch 最前，
     * 然后是 files/patches 里的静态补丁（priority 大的在前）。
     *
     * Android 9+ 由 [create] 放进新的 DexClassLoader；Android 7/8 没有
     * AppComponentFactory，由 LegacyPatchInstaller 反射前置到 App 的 PathClassLoader。
     */
    internal fun prepare(ai: ApplicationInfo): List<File> {
        val hostId = readHostId(ai)
        Log.i(TAG, "宿主 HOST_ID：$hostId")
        val dir = File(ai.dataDir, "files/patches")
        // 优先级高的在前；DexClassLoader 按 dexPath 顺序解析同名类。
        val items = loadStaticItems(ai, dir).sortedByDescending { it.priority }
        val staticDexes = items.map { it.dex }

        // 运行时 mixin：读 files/mixins 的清单/dex，在设备上生成叠加在静态补丁之上的 runtime-patch.dex。
        val mixinDir = File(ai.dataDir, "files/mixins")
        val appliedFile = File(mixinDir, "applied.json")
        appliedFile.delete()
        val bundles = loadMixinBundles(mixinDir, hostId)
        val result = try {
            RuntimeMixinEngine.apply(ai.dataDir, ai.sourceDir, ai.splitSourceDirs, staticDexes, bundles)
        } catch (t: Throwable) {
            Log.w(TAG, "运行时 mixin 失败，跳过", t)
            null
        }
        if (result != null) {
            writeAppliedState(
                appliedFile,
                hostId,
                bundles,
                result.appliedIds,
                result.processedIds,
            )
        }
        val runtimePatch = result?.patchDex
        if (items.isEmpty() && runtimePatch == null) {
            Log.i(TAG, "没有可用补丁")
            return emptyList()
        }
        val patchDexes = ArrayList<File>(items.size + 1)
        if (runtimePatch != null) {
            try {
                runtimePatch.setReadOnly()
            } catch (e: Throwable) {
                Log.w(TAG, "设置 runtime-patch 只读失败", e)
            }
            // 运行时 mixin 叠在静态补丁之上，排最前。
            patchDexes.add(runtimePatch)
            Log.i(TAG, "运行时 mixin 补丁：${runtimePatch.absolutePath}")
        }
        for (item in items) {
            // Android 14+ 动态加载的 dex 文件要求只读。
            try {
                if (!item.dex.setReadOnly()) {
                    Log.w(TAG, "补丁 ${item.id} 的 dex 无法设为只读")
                }
            } catch (e: Throwable) {
                Log.w(TAG, "补丁 ${item.id} 设置只读失败", e)
            }
            patchDexes.add(item.dex)
        }
        return patchDexes
    }

    /**
     * 读 files/mixins 里的 mixin 包。
     * - 有 manifest.json：只认清单里 enabled 且 sha 对得上的条目；
     *   hostId 不符时默认仍尝试应用，由引擎逐个目标类/注入点跳过不匹配项，
     *   只有关闭了 [PatchSettings.allowHostMismatch] 才整批跳过；
     * - 没有 manifest.json：老式兼容，目录里所有 *.dex 都算一个包。
     */
    private fun loadMixinBundles(dir: File, hostId: String?): List<RuntimeMixinEngine.Bundle> {
        if (!dir.isDirectory) {
            return emptyList()
        }
        val manifestFile = File(dir, "manifest.json")
        if (manifestFile.isFile) {
            return try {
                val root = JSONObject(manifestFile.readText())
                val expect = root.optString("hostId", "")
                if (hostId.isNullOrEmpty() || expect != hostId) {
                    val allowMismatch = dir.parentFile?.let {
                        PatchSettings.allowHostMismatch(it)
                    } ?: true
                    if (!allowMismatch) {
                        Log.w(TAG, "mixin 清单 hostId 不匹配且未开启兼容尝试，跳过：$expect vs $hostId")
                        return emptyList()
                    }
                    Log.w(TAG, "mixin 清单 hostId 不匹配，继续逐个尝试注入点：$expect vs $hostId")
                }
                val arr = root.optJSONArray("entries") ?: return emptyList()
                val bundles = ArrayList<RuntimeMixinEngine.Bundle>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    if (!obj.optBoolean("enabled", true)) continue
                    val id = obj.optString("id", "")
                    val dexName = obj.optString("dex", "")
                    if (id.isEmpty() || dexName.isEmpty()) continue
                    val dex = File(dir, dexName)
                    if (!dex.isFile) {
                        Log.w(TAG, "mixin 条目 $id 的 dex 不存在：${dex.absolutePath}")
                        continue
                    }
                    var sha = obj.optString("sha256", "").lowercase()
                    if (sha.isEmpty()) {
                        sha = sha256(dex)
                    } else if (sha != sha256(dex)) {
                        Log.w(TAG, "mixin 条目 $id 的 sha256 不匹配，跳过")
                        continue
                    }
                    bundles.add(
                        RuntimeMixinEngine.Bundle(
                            id,
                            obj.optString("pluginVersion", ""),
                            obj.optLong("pluginVersionCode", 0L),
                            dex.absolutePath,
                            sha,
                            obj.optInt("priority", 100),
                        )
                    )
                }
                bundles.sortedByDescending { it.priority }
            } catch (t: Throwable) {
                Log.w(TAG, "mixin 清单解析失败，跳过全部 mixin", t)
                emptyList()
            }
        }

        // 老式兼容：没有清单时，目录里所有 dex 都当成 mixin 包。
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".dex") } ?: return emptyList()
        return files.map { f ->
            RuntimeMixinEngine.Bundle("legacy:${f.name}", "", 0L, f.absolutePath, sha256(f), 0)
        }
    }

    /**
     * 把本次启动处理过的 mixin 包写成 files/mixins/applied.json，供插件查询状态。
     *
     * [processedIds] 表示引擎已经读入并尝试过的包；其中完全没有注入点命中的包也会记录，
     * 避免插件反复要求重启。`applied` 字段标明这个包是否至少有一处真正生效。
     */
    private fun writeAppliedState(
        file: File,
        hostId: String?,
        bundles: List<RuntimeMixinEngine.Bundle>,
        appliedIds: Set<String>,
        processedIds: Set<String>,
    ) {
        if (hostId.isNullOrEmpty()) {
            file.delete()
            return
        }
        try {
            val entries = JSONArray()
            for (bundle in bundles) {
                if (!processedIds.contains(bundle.id)) continue
                val obj = JSONObject()
                obj.put("id", bundle.id)
                obj.put("pluginVersion", bundle.pluginVersion)
                obj.put("pluginVersionCode", bundle.pluginVersionCode)
                obj.put("dex", File(bundle.dexPath).name)
                obj.put("sha256", bundle.sha256)
                obj.put("applied", appliedIds.contains(bundle.id))
                entries.put(obj)
            }
            val root = JSONObject().put("hostId", hostId).put("entries", entries)
            file.parentFile?.mkdirs()
            file.writeText(root.toString())
        } catch (t: Throwable) {
            Log.w(TAG, "写入 mixin 生效状态失败", t)
        }
    }

    /** 读静态补丁清单；没有清单、版本不符或有条目校验失败时都只是少加载，不影响运行时 mixin。 */
    private fun loadStaticItems(ai: ApplicationInfo, dir: File): List<Item> {
        val manifestFile = File(dir, "manifest.json")
        if (!manifestFile.isFile) {
            Log.i(TAG, "没有补丁清单：${manifestFile.absolutePath}")
            return emptyList()
        }
        return try {
            val root = JSONObject(manifestFile.readText())
            val expectId = root.optString("hostId", "")
            val hostId = readHostId(ai)
            if (expectId.isEmpty() || hostId.isNullOrEmpty() || expectId != hostId) {
                Log.w(TAG, "补丁宿主版本不匹配：补丁清单 $expectId，本机 $hostId")
                return emptyList()
            }
            val arr = root.optJSONArray("patches") ?: return emptyList()
            val items = ArrayList<Item>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (!obj.optBoolean("enabled", true)) continue
                val id = obj.optString("id", "patch-$i")
                val name = obj.optString("dex", "")
                if (name.isEmpty()) {
                    Log.w(TAG, "补丁 $id 缺少 dex 字段，跳过")
                    continue
                }
                val dex = File(dir, name)
                if (!dex.isFile) {
                    Log.w(TAG, "补丁 $id 的 dex 不存在：${dex.absolutePath}")
                    continue
                }
                val expectSha = obj.optString("sha256", "").lowercase()
                if (expectSha.isNotEmpty()) {
                    val actual = sha256(dex)
                    if (actual != expectSha) {
                        Log.w(TAG, "补丁 $id 的 sha256 不匹配，跳过")
                        continue
                    }
                }
                items.add(Item(obj.optInt("priority", 0), id, dex))
            }
            if (items.isEmpty()) {
                Log.w(TAG, "清单里没有可用补丁")
            }
            items
        } catch (t: Throwable) {
            Log.w(TAG, "补丁清单解析失败，跳过静态补丁", t)
            emptyList()
        }
    }

    private data class Item(val priority: Int, val id: String, val dex: File)

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
