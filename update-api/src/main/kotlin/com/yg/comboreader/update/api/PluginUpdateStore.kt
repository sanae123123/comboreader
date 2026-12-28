package com.yg.comboreader.update.api

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 记录「这个插件是单独从 Release 更新下来的」。
 *
 * 宿主每次启动都会把 assets 里的内置插件同步到已安装列表。插件级更新成功之后，
 * 如果宿主版本没变，就不能让旧宿主里的内置 APK 把刚更新好的插件盖回去；
 * 这里记下更新时的宿主版本，宿主同步时据此保留独立更新的插件。
 *
 * 一旦宿主自己升级（版本名变化），新宿主里的插件就是这一版自带的版本，
 * 同步时照常覆盖并清掉记录。
 */
data class PluginUpdateOverride(
    val pluginId: String,
    val hostVersion: String,
    val release: String,
    val versionCode: Long,
    val versionName: String,
    val sha256: String,
    val installedAt: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("hostVersion", hostVersion)
        .put("release", release)
        .put("versionCode", versionCode)
        .put("versionName", versionName)
        .put("sha256", sha256)
        .put("installedAt", installedAt)

    companion object {
        fun fromJson(pluginId: String, obj: JSONObject): PluginUpdateOverride? {
            val hostVersion = obj.optString("hostVersion")
            if (hostVersion.isBlank()) return null
            return PluginUpdateOverride(
                pluginId = pluginId,
                hostVersion = hostVersion,
                release = obj.optString("release"),
                versionCode = obj.optLong("versionCode", 0L),
                versionName = obj.optString("versionName"),
                sha256 = obj.optString("sha256"),
                installedAt = obj.optLong("installedAt", 0L),
            )
        }
    }
}

object PluginUpdateStore {

    private const val TAG = "PluginUpdateStore"
    private const val FILE_NAME = "plugin-updates.json"
    private const val KEY_SCHEMA = "schema"
    private const val KEY_OVERRIDES = "overrides"
    private const val SCHEMA = 1

    /** 当前宿主版本名，用来判断内置插件同步时该不该保留独立更新。 */
    fun hostVersion(context: Context): String {
        val app = context.applicationContext
        return runCatching {
            val pm = app.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(app.packageName, 0)
            }
            info.versionName.orEmpty()
        }.getOrDefault("")
    }

    /** 宿主要不要跳过 assets 里的同名插件（只跳过同一宿主版本下独立更新的插件）。 */
    fun shouldKeepIndependentUpdate(
        context: Context,
        pluginId: String,
        currentHostVersion: String = hostVersion(context),
    ): Boolean {
        if (currentHostVersion.isBlank()) return false
        return overrides(context)[pluginId]?.hostVersion == currentHostVersion
    }

    @Synchronized
    fun overrides(context: Context): Map<String, PluginUpdateOverride> {
        val file = file(context)
        if (!file.isFile) return emptyMap()
        return runCatching {
            val root = JSONObject(file.readText())
            val obj = root.optJSONObject(KEY_OVERRIDES) ?: return emptyMap()
            val result = LinkedHashMap<String, PluginUpdateOverride>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val item = obj.optJSONObject(key) ?: continue
                PluginUpdateOverride.fromJson(key, item)?.let { result[key] = it }
            }
            result
        }.onFailure { Log.w(TAG, "读取独立更新记录失败", it) }.getOrDefault(emptyMap())
    }

    /**
     * 单独安装某个插件后记账。默认记下当前宿主版本，之后只要宿主不升级，
     * 内置插件同步就不会用 assets 里的旧 APK 覆盖它。
     */
    @Synchronized
    fun markInstalled(
        context: Context,
        pluginId: String,
        versionCode: Long,
        versionName: String,
        sha256: String = "",
        release: String = "",
        hostVersion: String = hostVersion(context),
    ) {
        if (pluginId.isBlank()) return
        val current = overrides(context).toMutableMap()
        current[pluginId] = PluginUpdateOverride(
            pluginId = pluginId,
            hostVersion = hostVersion,
            release = release,
            versionCode = versionCode,
            versionName = versionName,
            sha256 = sha256,
            installedAt = System.currentTimeMillis(),
        )
        write(context, current)
        Log.i(TAG, "记录独立更新：$pluginId $versionName#$versionCode（宿主 $hostVersion）")
    }

    @Synchronized
    fun clear(context: Context, pluginId: String) {
        val current = overrides(context).toMutableMap()
        if (current.remove(pluginId) != null) {
            write(context, current)
        }
    }

    @Synchronized
    fun clearAll(context: Context) {
        val file = file(context)
        if (file.exists()) file.delete()
    }

    fun sha256(file: File): String = file.inputStream().use(::sha256)

    fun sha256(bytes: ByteArray): String = sha256(bytes.inputStream())

    private fun sha256(input: java.io.InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
    }

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, FILE_NAME)

    private fun write(context: Context, overrides: Map<String, PluginUpdateOverride>) {
        val target = file(context)
        target.parentFile?.mkdirs()
        val root = JSONObject()
            .put(KEY_SCHEMA, SCHEMA)
            .put(KEY_OVERRIDES, JSONObject().apply {
                for ((id, item) in overrides) put(id, item.toJson())
            })
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.writeText(root.toString())
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }
}
