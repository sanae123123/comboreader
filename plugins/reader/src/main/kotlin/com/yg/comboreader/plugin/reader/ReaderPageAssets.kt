package com.yg.comboreader.plugin.reader

import com.yg.comboreader.book.api.BookServer
import java.util.zip.ZipFile

/**
 * 阅读页的静态文件跟着阅读器插件走。
 *
 * `index.html` / `reader.css` / `reader.js` / `jquery-3.7.1.min.js` 编在插件 APK 的 `assets/reader/` 里；
 * 宿主只提供 HTTP 路由，不占这份资源。插件 onLoad 时把读取器注册给 [BookServer]，
 * 卸载时注销；文件内容按文件名缓存一次，避免每翻一页都重读 zip。
 */
internal object ReaderPageAssets {

    private const val ASSET_DIR = "assets/reader/"
    private val SAFE_NAME = Regex("[A-Za-z0-9._-]+")

    private var apkPath: String? = null
    private val cache = HashMap<String, ByteArray>()
    private var provider: BookServer.PageAssets? = null

    @Synchronized
    fun install(path: String) {
        apkPath = path
        cache.clear()
        val assets = object : BookServer.PageAssets {
            override fun read(name: String): ByteArray? = ReaderPageAssets.read(name)
        }
        provider = assets
        BookServer.registerPageAssets(assets)
    }

    @Synchronized
    fun uninstall() {
        provider?.let { BookServer.unregisterPageAssets(it) }
        provider = null
        cache.clear()
        apkPath = null
    }

    /** 只认 assets/reader 下的平铺文件名，不接子目录，也不让 `..` 之类的东西混进来。 */
    @Synchronized
    private fun read(name: String): ByteArray? {
        if (!SAFE_NAME.matches(name) || name.contains("..")) return null
        cache[name]?.let { return it }
        val path = apkPath ?: return null
        val bytes = runCatching {
            ZipFile(path).use { zip ->
                val entry = zip.getEntry(ASSET_DIR + name) ?: return@use null
                zip.getInputStream(entry).use { it.readBytes() }
            }
        }.getOrNull() ?: return null
        cache[name] = bytes
        return bytes
    }
}
