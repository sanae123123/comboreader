package com.yg.comboreader.plugin.sync

import android.content.Context
import org.json.JSONObject

/** 上次成功同步时一本书的进度 / 收藏，用来做跨设备的三方合并和本地删除检测。 */
internal data class SnapshotBook(
    val progress: Float,
    val favorite: Boolean,
)

/** 书文件哈希缓存：按路径 + 大小 + 修改时间判断能不能直接复用。 */
internal data class HashEntry(
    val size: Long,
    val mtime: Long,
    val hash: String,
)

/** 同步引擎的状态，设置面板直接展示。 */
internal sealed interface SyncStatus {
    data object Idle : SyncStatus
    data class Running(val message: String) : SyncStatus
    data class Done(val message: String, val at: Long) : SyncStatus
    data class Error(val message: String, val at: Long) : SyncStatus
}

/** 单个备份目标的连接测试结果。 */
internal data class ConnectionTestResult(
    val ok: Boolean,
    val message: String,
)

/**
 * 连接测试状态。results 按目标 id 对应，设置面板把结果直接挂在各自的卡片上；
 * error 是整个测试流程本身出错（比如一个目标都没配置）。
 */
internal data class SyncTestingState(
    val running: Boolean = false,
    val results: Map<String, ConnectionTestResult> = emptyMap(),
    val error: String? = null,
)

internal object SyncStateStore {
    private const val PREFS = "combo_sync_state"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun loadSnapshot(context: Context): MutableMap<String, SnapshotBook> {
        val out = LinkedHashMap<String, SnapshotBook>()
        val raw = prefs(context).getString("snapshot", null) ?: return out
        runCatching {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val book = obj.optJSONObject(key) ?: continue
                out[key] = SnapshotBook(
                    progress = book.optDouble("p", 0.0).toFloat().coerceIn(0f, 1f),
                    favorite = book.optBoolean("f", false),
                )
            }
        }
        return out
    }

    fun saveSnapshot(context: Context, snapshot: Map<String, SnapshotBook>) {
        val obj = JSONObject()
        snapshot.forEach { (key, book) ->
            obj.put(
                key,
                JSONObject()
                    .put("p", book.progress.toDouble())
                    .put("f", book.favorite),
            )
        }
        prefs(context).edit().putString("snapshot", obj.toString()).apply()
    }

    fun loadHashCache(context: Context): MutableMap<String, HashEntry> {
        val out = LinkedHashMap<String, HashEntry>()
        val raw = prefs(context).getString("hash_cache", null) ?: return out
        runCatching {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val path = keys.next()
                val entry = obj.optJSONObject(path) ?: continue
                val hash = entry.optString("hash", "")
                if (hash.isEmpty()) continue
                out[path] = HashEntry(
                    size = entry.optLong("size", -1L),
                    mtime = entry.optLong("mtime", -1L),
                    hash = hash,
                )
            }
        }
        return out
    }

    fun saveHashCache(context: Context, cache: Map<String, HashEntry>) {
        val obj = JSONObject()
        cache.forEach { (path, entry) ->
            obj.put(
                path,
                JSONObject()
                    .put("size", entry.size)
                    .put("mtime", entry.mtime)
                    .put("hash", entry.hash),
            )
        }
        prefs(context).edit().putString("hash_cache", obj.toString()).apply()
    }

    fun loadLastStatus(context: Context): SyncStatus {
        val p = prefs(context)
        val at = p.getLong("last_at", 0L)
        if (at <= 0L) return SyncStatus.Idle
        val message = p.getString("last_message", "").orEmpty()
        return if (p.getBoolean("last_ok", true)) {
            SyncStatus.Done(message, at)
        } else {
            SyncStatus.Error(message, at)
        }
    }

    fun saveLastStatus(context: Context, ok: Boolean, message: String, at: Long) {
        prefs(context).edit()
            .putBoolean("last_ok", ok)
            .putString("last_message", message)
            .putLong("last_at", at)
            .apply()
    }
}
