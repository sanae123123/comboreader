package com.yg.comboreader.plugin.sync

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID

/** 一个同步 / 备份目标：WebDAV、FTP、SFTP 三选一。 */
internal data class SyncTarget(
    /** 本机显示名，只用来在列表和同步记录里区分目标，不会上传。 */
    val name: String = "",
    /** WebDAV 填根地址；FTP / SFTP 填主机（可带端口或协议头）。 */
    val url: String = "",
    val user: String = "",
    val password: String = "",
    val folder: String = "ComboReader",
    val protocol: String = "webdav",
    /** 0 = 用协议默认端口（FTP 21 / SFTP 22）；WebDAV 的端口写在地址里。 */
    val port: Int = 0,
    val id: String = "",
) {
    val normalizedProtocol: String
        get() = when (protocol.trim().lowercase()) {
            "ftp" -> "ftp"
            "sftp" -> "sftp"
            else -> "webdav"
        }

    val defaultPort: Int
        get() = when (normalizedProtocol) {
            "ftp" -> 21
            "sftp" -> 22
            else -> 0
        }

    val protocolLabel: String
        get() = when (normalizedProtocol) {
            "ftp" -> "FTP"
            "sftp" -> "SFTP"
            else -> "WebDAV"
        }

    /** 从地址里拆出主机和端口；`host`、`host:port`、`sftp://host:port` 都认。 */
    fun hostPort(): Pair<String, Int> {
        val raw = url.trim()
        val parsed = runCatching { URI(if (raw.contains("://")) raw else "x://$raw") }.getOrNull()
        val host = (parsed?.host ?: raw.substringBefore('/').substringBefore(':'))
            .removePrefix("[")
            .removeSuffix("]")
        val uriPort = parsed?.port?.takeIf { it > 0 } ?: 0
        val picked = when {
            port > 0 -> port
            uriPort > 0 -> uriPort
            else -> defaultPort
        }
        return host to picked
    }

    /** WebDAV：远程目录挂在服务器地址下面，去掉首尾斜杠。 */
    val normalizedFolder: String
        get() = folder.trim().trim('/').ifBlank { "ComboReader" }

    /** FTP / SFTP：保留开头的 `/`（绝对路径），去掉末尾斜杠。 */
    val remoteDir: String
        get() = folder.trim().trimEnd('/').ifBlank { "ComboReader" }

    val isConfigured: Boolean
        get() = when (normalizedProtocol) {
            "webdav" -> url.isNotBlank() && user.isNotBlank()
            else -> hostPort().first.isNotBlank() && user.isNotBlank()
        }

    /** 列表卡片上的标题：填了名字用名字，没填就叫「目标 N」。 */
    fun title(index: Int): String = name.trim().ifBlank { "目标 ${index + 1}" }

    /** 同步记录里的完整显示名，例如「家里 NAS（SFTP）」或「目标 2（SFTP）」。 */
    fun displayLabel(index: Int): String = "${title(index)}（$protocolLabel）"

    /** 协议徽标里的短文字。 */
    val badgeLabel: String
        get() = when (normalizedProtocol) {
            "webdav" -> "DAV"
            "ftp" -> "FTP"
            else -> "SFTP"
        }
}

/** 整份同步配置：多个备份目标 + 是否启动时自动同步。 */
internal data class SyncConfig(
    val targets: List<SyncTarget> = emptyList(),
    val autoSync: Boolean = true,
) {
    val configuredTargets: List<SyncTarget>
        get() = targets.filter { it.isConfigured }

    val isConfigured: Boolean
        get() = configuredTargets.isNotEmpty()
}

internal object SyncConfigStore {
    private const val PREFS = "combo_sync_settings"

    fun newTargetId(): String = UUID.randomUUID().toString().replace("-", "").take(10)

    fun load(context: Context): SyncConfig {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val auto = prefs.getBoolean("auto_sync", true)
        val raw = prefs.getString("targets", null)
        if (raw != null) {
            val parsed = runCatching { parseTargets(raw) }.getOrNull()
            if (parsed != null) return SyncConfig(parsed, auto)
        }
        // 旧版只有一个目标的字段：迁成第一个目标，已经填过的值保留。
        val legacy = SyncTarget(
            name = "",
            url = prefs.getString("url", "").orEmpty(),
            user = prefs.getString("user", "").orEmpty(),
            password = prefs.getString("password", "").orEmpty(),
            folder = prefs.getString("folder", "ComboReader").orEmpty(),
            protocol = prefs.getString("protocol", "webdav").orEmpty(),
            port = prefs.getInt("port", 0),
            id = newTargetId(),
        )
        return SyncConfig(listOf(legacy), auto)
    }

    fun save(context: Context, config: SyncConfig) {
        val array = JSONArray()
        config.targets.forEach { t ->
            array.put(
                JSONObject()
                    .put("name", t.name)
                    .put("id", t.id)
                    .put("url", t.url)
                    .put("user", t.user)
                    .put("password", t.password)
                    .put("folder", t.folder)
                    .put("protocol", t.protocol)
                    .put("port", t.port),
            )
        }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("targets", array.toString())
            .putBoolean("auto_sync", config.autoSync)
            // 旧版单目标字段已经迁进 targets 了，别留着以后误读
            .remove("url")
            .remove("user")
            .remove("password")
            .remove("folder")
            .remove("protocol")
            .remove("port")
            .apply()
    }

    private fun parseTargets(raw: String): List<SyncTarget> {
        val array = JSONArray(raw)
        val out = ArrayList<SyncTarget>()
        val seen = HashSet<String>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            var id = o.optString("id", "")
            if (id.isBlank() || !seen.add(id)) {
                id = newTargetId()
                seen.add(id)
            }
            out.add(
                SyncTarget(
                    name = o.optString("name", ""),
                    url = o.optString("url", ""),
                    user = o.optString("user", ""),
                    password = o.optString("password", ""),
                    folder = o.optString("folder", "ComboReader"),
                    protocol = o.optString("protocol", "webdav"),
                    port = o.optInt("port", 0),
                    id = id,
                ),
            )
        }
        return out
    }
}
