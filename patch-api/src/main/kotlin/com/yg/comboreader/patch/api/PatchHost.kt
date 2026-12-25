package com.yg.comboreader.patch.api

import android.app.Application
import android.content.Intent
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * 插件 ↔ 宿主的 mixin 注册入口。
 *
 * 插件在 onLoad 里调用 [ensure]：宿主检查这个插件是否已经注册/生效了 mixin
 * （版本、版本码、内容哈希都要匹配）。没有或不匹配时，宿主把插件 APK 里的
 * assets/mixin.dex 复制到 files/mixins/ 并登记到 manifest.json；
 * 下次进程启动时由应用启动阶段的 RuntimeMixinEngine 应用。
 *
 * 状态返回值：
 *   APPLIED                 本次启动已经生效
 *   PENDING_RESTART         已注册且版本匹配，等下次重启生效
 *   REGISTERED_NEXT_RESTART 本次刚注册，等下次重启生效
 *   NO_MIXIN                插件 APK 里没有 assets/mixin.dex（如之前有登记，会被移除）
 *   NO_HOST_ID / REGISTER_FAILED
 */
object PatchHost {

    private const val TAG = "PatchHost"
    private const val HOST_ID_META = "com.yg.comboreader.patch.HOST_ID"
    private const val MIXIN_ASSET = "mixin.dex"
    private const val MIXIN_DIR = "mixins"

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
        val hostId = app.applicationInfo.metaData?.getString(HOST_ID_META)
        if (hostId.isNullOrEmpty()) {
            Log.w(TAG, "宿主没有 HOST_ID meta-data，无法确认版本")
            return "NO_HOST_ID"
        }

        val mixinBytes = readPluginMixin(pluginApkPath)
        val manifestFile = File(dir, "manifest.json")
        val manifest = readOrResetManifest(manifestFile, hostId)

        if (mixinBytes == null) {
            if (removeManifestEntry(manifest, pluginId, dir, manifestFile)) {
                Log.i(TAG, "插件 $pluginId 没有 mixin，已移除旧条目")
            }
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
            if (isApplied(dir, hostId, pluginId, pluginVersion, pluginVersionCode, sha)) {
                return "APPLIED"
            }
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
            "已注册插件 mixin：$pluginId ($pluginVersion#$pluginVersionCode) -> $dexName，自动重启生效"
        )
        // 刚刚完成注册：安排一次自重启，让下次启动的引擎应用它。
        relaunch(app)
        return "REGISTERED_NEXT_RESTART"
    }

    /**
     * 触发一次应用自重启：启动独立进程里的 [RelaunchActivity]（透明），由它结束主进程
     * 并重新拉起主界面。Android 14+ 上从已死亡进程用 AlarmManager 拉 Activity 会被 BAL 拦，
     * 所以这里用「可见的透明 Activity 在另一个进程里启动主界面」的方式。
     * 宿主或插件都可以调用；ensure 刚注册完 mixin 时会在内部调用它。
     */
    fun relaunch(app: Application) {
        try {
            val ctx = app.applicationContext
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
            ZipFile(file).use { zip ->
                val entry = zip.getEntry("assets/$MIXIN_ASSET") ?: return null
                zip.getInputStream(entry).use { it.readBytes() }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "读取插件 mixin 失败: $apkPath", t)
            null
        }
    }

    private fun readOrResetManifest(file: File, hostId: String): JSONObject {
        if (file.isFile) {
            try {
                val root = JSONObject(file.readText())
                if (root.optString("hostId", "") == hostId) {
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

    private fun isApplied(
        dir: File,
        hostId: String,
        pluginId: String,
        pluginVersion: String,
        pluginVersionCode: Long,
        sha: String,
    ): Boolean {
        val file = File(dir, "applied.json")
        if (!file.isFile) {
            return false
        }
        return try {
            val root = JSONObject(file.readText())
            if (root.optString("hostId", "") != hostId) {
                return false
            }
            val entries = root.optJSONArray("entries") ?: return false
            for (i in 0 until entries.length()) {
                val obj = entries.optJSONObject(i) ?: continue
                if (obj.optString("id") == pluginId &&
                    obj.optString("pluginVersion") == pluginVersion &&
                    obj.optLong("pluginVersionCode", 0L) == pluginVersionCode &&
                    obj.optString("sha256") == sha
                ) {
                    return true
                }
            }
            false
        } catch (t: Throwable) {
            Log.w(TAG, "读 applied.json 失败", t)
            false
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
