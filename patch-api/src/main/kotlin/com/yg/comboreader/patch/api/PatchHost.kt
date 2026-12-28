package com.yg.comboreader.patch.api

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.combo.core.runtime.PluginManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * 插件 ↔ 宿主的 mixin 注册入口。
 *
 * 插件在 onLoad 里调用 [ensure]：宿主检查这个插件是否已经注册/生效了 mixin
 * （版本、版本码、内容哈希都要匹配）。没有或不匹配时，宿主从插件 APK 的
 * classes*.dex 里提取带 @Mixin 的类生成补丁 dex（旧版 assets/mixin.dex 仍然兼容），
 * 写到 files/mixins/ 并登记到 manifest.json；
 * 下次进程启动时由应用启动阶段的 RuntimeMixinEngine 应用。
 *
 * 目标类属于其他插件的 @Mixin 不在这里登记成宿主补丁（那样只会要求一次无意义的重启）；
 * 它们由补丁管理插件在目标插件实例化前直接写进该插件的类加载路径。
 *
 * 一次启动会加载多个插件，每个带 mixin 的插件都会各自调用 [ensure]。注册本身只登记
 * 并排一次「待重启」；宿主在一批插件加载完成后调用
 * [flushRelaunch]，把这一批注册合并成一次重启。没有宿主调 flush 时（例如运行时单独
 * 启用插件）由定时兜底触发，同样只触发一次。
 *
 * 手动启动插件后宿主可以先 [cancelPendingRelaunch] 取消兜底，再问用户是否立即重启；
 * [requiresRestart] 表示某个插件的宿主 mixin 已登记但尚未生效。
 *
 * 状态返回值：
 *   APPLIED                 本次启动已经生效
 *   PENDING_RESTART         已注册且版本匹配，等下次重启生效
 *   REGISTERED_NEXT_RESTART 本次刚注册，等下次重启生效
 *   NO_MIXIN                插件 APK 里没有 @Mixin 类，也没有 assets/mixin.dex（如之前有登记，会被移除）
 *   SKIPPED_NO_TARGET       引擎已处理，但没有一个目标类/注入点命中；逐项跳过，不再要求重启
 *   NO_HOST_ID / REGISTER_FAILED
 */
object PatchHost {

    private const val TAG = "PatchHost"
    private const val HOST_ID_META = "com.yg.comboreader.patch.HOST_ID"
    /** 旧版插件把预编译好的补丁包放在 assets/mixin.dex；新插件直接编进 classes*.dex。 */
    private const val LEGACY_MIXIN_ASSET = "mixin.dex"
    private const val MIXIN_DIR = "mixins"

    /**
     * 读宿主 APK 的 HOST_ID。
     *
     * 进程里拿到的 ApplicationInfo 通常是没带 GET_META_DATA 加载的，metaData 会是 null；
     * 这时再向 PackageManager 请求一次带 GET_META_DATA 的 ApplicationInfo。
     */
    private fun readHostId(app: Application): String? {
        val direct = app.applicationInfo.metaData?.getString(HOST_ID_META)
        if (!direct.isNullOrEmpty()) {
            return direct
        }
        return try {
            val pm = app.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(
                    app.packageName,
                    PackageManager.ApplicationInfoFlags.of(
                        PackageManager.GET_META_DATA.toLong(),
                    ),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(app.packageName, PackageManager.GET_META_DATA)
            }
            info.metaData?.getString(HOST_ID_META)
        } catch (t: Throwable) {
            Log.w(TAG, "从 PackageManager 读取宿主 HOST_ID 失败", t)
            null
        }
    }

    /** 本次进程启动后，哪些插件的宿主 mixin 已登记但还没生效。 */
    private val restartRequiredPlugins = HashSet<String>()

    @Synchronized
    fun ensure(
        app: Application,
        pluginId: String,
        pluginVersion: String,
        pluginVersionCode: Long,
        pluginApkPath: String,
    ): String {
        val dir = File(app.filesDir, MIXIN_DIR)
        dir.mkdirs()
        val hostId = readHostId(app)
        if (hostId.isNullOrEmpty()) {
            Log.w(
                TAG,
                "宿主没有 HOST_ID meta-data，无法确认版本（package=${app.packageName}）",
            )
            return "NO_HOST_ID"
        }

        val mixinBytes = readPluginMixin(pluginApkPath)
        val manifestFile = File(dir, "manifest.json")
        val manifest = readOrResetManifest(manifestFile, app.filesDir, hostId)

        if (mixinBytes == null) {
            if (removeManifestEntry(manifest, pluginId, dir, manifestFile)) {
                Log.i(TAG, "插件 $pluginId 没有 mixin，已移除旧条目")
            }
            restartRequiredPlugins.remove(pluginId)
            return "NO_MIXIN"
        }

        val sha = sha256(mixinBytes)
        val entry = findEntry(manifest, pluginId)
        val manifestMatches = entry != null &&
            entry.optBoolean("enabled", true) &&
            entry.optString("pluginVersion") == pluginVersion &&
            entry.optLong("pluginVersionCode") == pluginVersionCode &&
            entry.optString("sha256") == sha

        if (manifestMatches) {
            when (val applied = appliedResult(dir, hostId, pluginId, pluginVersion, pluginVersionCode, sha)) {
                true -> {
                    restartRequiredPlugins.remove(pluginId)
                    return "APPLIED"
                }
                false -> {
                    // 引擎处理过这个包，但目标类/注入点一个都没命中；已经按 Fabric 式逐个跳过，
                    // 不要再让它反复触发重启。
                    restartRequiredPlugins.remove(pluginId)
                    return "SKIPPED_NO_TARGET"
                }
                null -> Unit
            }
            restartRequiredPlugins.add(pluginId)
            return "PENDING_RESTART"
        }

        // 注册：把 dex 写进宿主目录、登记清单；下次启动由启动前的引擎应用。
        val dexName = "plugin-${safeId(pluginId)}.dex"
        val dexFile = File(dir, dexName)
        try {
            if (!(dexFile.isFile && sha256(dexFile) == sha)) {
                dexFile.writeBytes(mixinBytes)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "写 mixin dex 失败: ${dexFile.absolutePath}", t)
            return "REGISTER_FAILED"
        }

        val oldDex = entry?.optString("dex", "")
        if (!oldDex.isNullOrEmpty() && oldDex != dexName) {
            File(dir, oldDex).delete()
        }

        val newEntry = JSONObject()
            .put("id", pluginId)
            .put("pluginVersion", pluginVersion)
            .put("pluginVersionCode", pluginVersionCode)
            .put("dex", dexName)
            .put("sha256", sha)
            .put("priority", 100)
            .put("enabled", true)
        upsertEntry(manifest, newEntry)
        writeManifest(manifestFile, manifest)
        Log.i(
            TAG,
            "已注册插件 mixin：$pluginId ($pluginVersion#$pluginVersionCode) -> $dexName，等待合并重启"
        )
        restartRequiredPlugins.add(pluginId)
        // 只登记待重启；宿主在一批插件加载完后统一调 flushRelaunch。
        scheduleRelaunch(app)
        return "REGISTERED_NEXT_RESTART"
    }

    // ------------------------------------------------------------ 重启批处理

    private const val RELAUNCH_FALLBACK_MS = 5000L
    private const val RELAUNCH_GRACE_MS = 250L
    private const val RELAUNCH_IDLE = 0
    private const val RELAUNCH_QUEUED = 1
    private const val RELAUNCH_FIRED = 2

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var relaunchState = RELAUNCH_IDLE
    private var pendingRelaunch: Runnable? = null

    /** 当前这批插件加载是否登记了需要重启才能生效的补丁。 */
    @Synchronized
    fun isRelaunchPending(): Boolean = relaunchState == RELAUNCH_QUEUED

    /**
     * 指定插件本次登记的宿主 mixin 是否还没生效。
     * 手动启动后宿主用它决定要不要提示用户重启；失败或没有宿主 mixin 时为 false。
     */
    @Synchronized
    fun requiresRestart(pluginId: String): Boolean = pluginId in restartRequiredPlugins

    /**
     * 取消还没触发的兜底自动重启。用户选择“稍后”或者要先弹框询问时调用；
     * 已经登记到 files/mixins 的补丁不受影响，下次冷启动仍会生效。
     */
    @Synchronized
    fun cancelPendingRelaunch() {
        if (relaunchState != RELAUNCH_QUEUED) return
        pendingRelaunch?.let { mainHandler.removeCallbacks(it) }
        pendingRelaunch = null
        relaunchState = RELAUNCH_IDLE
        Log.i(TAG, "已取消待执行的自动重启，等待用户选择")
    }

    /**
     * 宿主在一批插件加载完后调用：把这一批 [ensure] 登记的 mixin 合并成一次重启。
     * 没有待重启时什么都不做；重复调用安全。
     */
    fun flushRelaunch(context: Context) {
        synchronized(this) {
            if (relaunchState != RELAUNCH_QUEUED) return
            pendingRelaunch?.let { mainHandler.removeCallbacks(it) }
            pendingRelaunch = null
        }
        Log.i(TAG, "插件加载完成，合并 mixin 注册后重启")
        val appContext = context.applicationContext
        // 留一点时间给 onLoad 里异步发起的登记；期间状态仍是 QUEUED，新登记不会另排重启。
        mainHandler.postDelayed({ fireRelaunch(appContext) }, RELAUNCH_GRACE_MS)
    }

    @Synchronized
    private fun scheduleRelaunch(context: Context) {
        if (relaunchState != RELAUNCH_IDLE) return
        relaunchState = RELAUNCH_QUEUED
        val appContext = context.applicationContext
        val runnable = Runnable { fireRelaunch(appContext) }
        pendingRelaunch = runnable
        mainHandler.postDelayed(runnable, RELAUNCH_FALLBACK_MS)
        Log.i(TAG, "已登记待重启；等宿主合并本批 mixin 注册（兜底 ${RELAUNCH_FALLBACK_MS}ms）")
    }

    private fun fireRelaunch(context: Context) {
        synchronized(this) {
            if (relaunchState != RELAUNCH_QUEUED) return
            relaunchState = RELAUNCH_FIRED
            pendingRelaunch = null
        }
        startRelaunch(context)
    }

    /**
     * 触发一次应用自重启：启动独立进程里的 [RelaunchActivity]（重启界面），由它结束主进程
     * 并重新拉起主界面。Android 14+ 上从已死亡进程用 AlarmManager 拉 Activity 会被 BAL 拦，
     * 所以这里用「可见的 Activity 在另一个进程里启动主界面」的方式。
     * 宿主或插件也可以直接调用；本进程内只会真正触发一次，后续调用会被忽略。
     */
    fun relaunch(app: Application) {
        synchronized(this) {
            if (relaunchState == RELAUNCH_FIRED) return
            relaunchState = RELAUNCH_FIRED
            pendingRelaunch?.let { mainHandler.removeCallbacks(it) }
            pendingRelaunch = null
        }
        startRelaunch(app)
    }

    private fun startRelaunch(context: Context) {
        val ctx = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startRelaunch(ctx) }
            return
        }
        try {
            val intent = Intent(ctx, RelaunchActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                .putExtra(RelaunchActivity.EXTRA_MAIN_PID, android.os.Process.myPid())
            ctx.startActivity(intent)
            Log.i(TAG, "已启动 :relaunch 重启器，主进程将被结束并重新拉起")
        } catch (t: Throwable) {
            Log.w(TAG, "启动重启器失败", t)
        }
    }

    // ---------------------------------------------------------------- 文件/JSON

    private fun readPluginMixin(apkPath: String): ByteArray? {
        val file = File(apkPath)
        if (!file.isFile) {
            return null
        }
        return try {
            // 兼容旧版插件：如果还有 assets/mixin.dex，优先使用它。
            val legacy = ZipFile(file).use { zip ->
                val entry = zip.getEntry("assets/$LEGACY_MIXIN_ASSET")
                if (entry == null) {
                    null
                } else {
                    zip.getInputStream(entry).use { it.readBytes() }
                }
            }
            if (legacy != null) {
                Log.i(TAG, "使用旧版 assets/$LEGACY_MIXIN_ASSET: $apkPath")
                legacy
            } else {
                // 新版：mixin 类直接编在插件 classes*.dex 里，提取 @Mixin 类重新打成补丁 dex。
                // 目标是其他插件类的 mixin 留给补丁管理插件做跨插件补丁，不登记成宿主补丁。
                MixinDexExtractor.extract(file, null, pluginOwnedClasses())
            }
        } catch (t: Throwable) {
            Log.w(TAG, "读取插件 mixin 失败: $apkPath", t)
            null
        }
    }

    /**
     * 所有属于插件的类名。用来区分「打宿主的 mixin」和「打另一个插件的 mixin」：
     * 目标类只要在某个插件 APK 里，就不是宿主补丁的职责范围。
     */
    private fun pluginOwnedClasses(): Set<String> =
        try {
            val plugins = PluginManager.getAllInstallPlugins()
            val apks = LinkedHashMap<String, File>()
            for (plugin in plugins) {
                apks[plugin.id] = File(plugin.path)
            }
            PluginMixinIndex.scan(apks).pluginClasses()
        } catch (t: Throwable) {
            Log.w(TAG, "读取插件类索引失败，暂不做宿主/插件目标区分", t)
            emptySet()
        }

    private fun readOrResetManifest(file: File, filesDir: File, hostId: String): JSONObject {
        if (file.isFile) {
            try {
                val root = JSONObject(file.readText())
                if (root.optString("hostId", "") == hostId) {
                    return root
                }
                if (PatchSettings.allowHostMismatch(filesDir)) {
                    // 保留旧条目，交给启动阶段的引擎在新宿主上逐个注入点尝试。
                    // 清单里的 hostId 不改写：关闭兼容尝试后仍能按旧版本语义整批跳过。
                    Log.i(TAG, "mixin 清单 hostId 变化，保留旧条目继续尝试：${root.optString("hostId")} -> $hostId")
                    return root
                }
                Log.i(TAG, "mixin 清单 hostId 变化，重置清单")
            } catch (t: Throwable) {
                Log.w(TAG, "mixin 清单解析失败，重置", t)
            }
        }
        return JSONObject().put("hostId", hostId).put("entries", JSONArray())
    }

    private fun writeManifest(file: File, manifest: JSONObject) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(manifest.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(manifest.toString())
                tmp.delete()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "写 mixin 清单失败", t)
        }
    }

    private fun findEntry(manifest: JSONObject, pluginId: String): JSONObject? {
        val entries = manifest.optJSONArray("entries") ?: return null
        for (i in 0 until entries.length()) {
            val obj = entries.optJSONObject(i) ?: continue
            if (obj.optString("id") == pluginId) {
                return obj
            }
        }
        return null
    }

    private fun upsertEntry(manifest: JSONObject, entry: JSONObject) {
        val old = manifest.optJSONArray("entries") ?: JSONArray()
        val out = JSONArray()
        val id = entry.optString("id")
        for (i in 0 until old.length()) {
            val obj = old.optJSONObject(i) ?: continue
            if (obj.optString("id") == id) {
                continue
            }
            out.put(obj)
        }
        out.put(entry)
        manifest.put("entries", out)
    }

    private fun removeManifestEntry(
        manifest: JSONObject,
        pluginId: String,
        dir: File,
        manifestFile: File,
    ): Boolean {
        val entries = manifest.optJSONArray("entries") ?: return false
        val out = JSONArray()
        var removed = false
        for (i in 0 until entries.length()) {
            val obj = entries.optJSONObject(i) ?: continue
            if (obj.optString("id") == pluginId) {
                removed = true
                val oldDex = obj.optString("dex", "")
                if (oldDex.isNotEmpty()) {
                    File(dir, oldDex).delete()
                }
            } else {
                out.put(obj)
            }
        }
        if (removed) {
            manifest.put("entries", out)
            writeManifest(manifestFile, manifest)
        }
        return removed
    }

    /**
     * 读 applied.json 中这个插件 mixin 的处理结果。
     * true=至少一处注入生效；false=处理过但没有命中；null=没有记录（需要重启应用）。
     */
    private fun appliedResult(
        dir: File,
        hostId: String,
        pluginId: String,
        pluginVersion: String,
        pluginVersionCode: Long,
        sha: String,
    ): Boolean? {
        val file = File(dir, "applied.json")
        if (!file.isFile) {
            return null
        }
        return try {
            val root = JSONObject(file.readText())
            if (root.optString("hostId", "") != hostId) {
                return null
            }
            val entries = root.optJSONArray("entries") ?: return null
            for (i in 0 until entries.length()) {
                val obj = entries.optJSONObject(i) ?: continue
                if (obj.optString("id") == pluginId &&
                    obj.optString("pluginVersion") == pluginVersion &&
                    obj.optLong("pluginVersionCode", 0L) == pluginVersionCode &&
                    obj.optString("sha256") == sha
                ) {
                    return obj.optBoolean("applied", true)
                }
            }
            null
        } catch (t: Throwable) {
            Log.w(TAG, "读 applied.json 失败", t)
            null
        }
    }

    // ---------------------------------------------------------------- 小工具

    private fun safeId(id: String): String = id.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun sha256(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun sha256(file: File): String = sha256(file.readBytes())
}
