package com.yg.comboreader.plugin.sync

import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** 书文件扩展名：只留字母数字，空的兜底 bin。 */
internal fun safeBookExt(format: String): String {
    val ext = format.trim().lowercase().filter { it in 'a'..'z' || it in '0'..'9' }
    return ext.ifEmpty { "bin" }
}

/** 远端清单读/写之间被另一台设备改过了（ETag 对不上），整轮同步重来。 */
internal class SyncConflictException : IOException("远端书架刚被另一台设备改过")

internal data class ManifestFetch(
    val text: String?,
    val etag: String?,
)

private fun encodeSegment(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")

private fun buildRoot(settings: SyncTarget): String {
    val base = settings.url.trim().trimEnd('/')
    val folder = settings.normalizedFolder
    val encoded = folder.split('/').filter { it.isNotBlank() }.joinToString("/") { encodeSegment(it) }
    return if (encoded.isEmpty()) "$base/" else "$base/$encoded/"
}

/**
 * WebDAV 客户端：用宿主已经带的 OkHttp（Coil 的传递依赖），只用到 MKCOL / GET / PUT / DELETE。
 * 目录结构：{base}/{folder}/shelf.json、books/、covers/。
 */
internal class WebDavClient(private val settings: SyncTarget) : SyncRemote {

    private val rootUrl: String = buildRoot(settings)

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun manifestUrl(): String = rootUrl + "shelf.json"

    override fun bookUrl(key: String, format: String): String =
        rootUrl + "books/" + key + "." + safeBookExt(format)

    override fun coverUrl(key: String): String = rootUrl + "covers/" + key + ".img"

    override fun settingsUrl(): String = rootUrl + "settings.json"

    /** 目录不存在就建；已存在时 WebDAV 通常回 405，不算错。 */
    override fun ensureDirs() {
        mkcol(rootUrl)
        mkcol(rootUrl + "books/")
        mkcol(rootUrl + "covers/")
    }

    /** 读远端清单；还没同步过（404）时 text 为 null。etag 拿来防止把别的设备的修改盖掉。 */
    override fun fetchManifest(): ManifestFetch {
        val req = request(manifestUrl()).get().build()
        return http.newCall(req).execute().use { response ->
            if (response.code == 404) return ManifestFetch(null, null)
            if (!response.isSuccessful) throw failure(response)
            // If-Match 只认强 ETag；弱 ETag（W/"…"）拿来做条件请求会永远 412，干脆不用
            val etag = response.header("ETag")?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("W/") }
            ManifestFetch(response.body?.string(), etag)
        }
    }

    fun getManifest(): String? = fetchManifest().text

    /**
     * 写回清单。带 ETag 时用 If-Match，避免把另一台设备刚写的清单直接盖掉；
     * 远端还没有清单时用 If-None-Match: *，并发创建冲突就重来。服务端回 412 抛 [SyncConflictException]。
     */
    override fun putManifest(json: String, etag: String?, exists: Boolean) {
        val body = json.toRequestBody("application/json; charset=utf-8".toMediaType())
        val builder = request(manifestUrl())
        if (etag != null) {
            builder.header("If-Match", etag)
        } else if (!exists) {
            builder.header("If-None-Match", "*")
        }
        http.newCall(builder.put(body).build()).execute().use { response ->
            if (response.code == 412) throw SyncConflictException()
            if (!response.isSuccessful) throw failure(response)
        }
    }

    override fun getBytes(url: String): ByteArray? {
        val req = request(url).get().build()
        return http.newCall(req).execute().use { response ->
            if (response.code == 404) return null
            if (!response.isSuccessful) throw failure(response)
            response.body?.bytes()
        }
    }

    /** 下载到 [target]；远端没有这个文件返回 false。 */
    override fun download(url: String, target: File): Boolean {
        val req = request(url).get().build()
        return http.newCall(req).execute().use { response ->
            if (response.code == 404) return false
            if (!response.isSuccessful) throw failure(response)
            val body = response.body ?: throw IOException("WebDAV 返回了空响应")
            target.parentFile?.mkdirs()
            body.byteStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
            }
            true
        }
    }

    override fun upload(url: String, file: File) {
        val body = file.asRequestBody("application/octet-stream".toMediaType())
        val req = request(url).put(body).build()
        http.newCall(req).execute().use { response ->
            if (!response.isSuccessful) throw failure(response)
        }
    }

    override fun putBytes(location: String, bytes: ByteArray) {
        val body = bytes.toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = request(location).put(body).build()
        http.newCall(req).execute().use { response ->
            if (!response.isSuccessful) throw failure(response)
        }
    }

    override fun delete(url: String) {
        val req = request(url).delete().build()
        http.newCall(req).execute().use { response ->
            if (!response.isSuccessful && response.code != 404) throw failure(response)
        }
    }

    private fun mkcol(url: String) {
        // 空体 + Content-Length: 0；OkHttp 的 method() 支持自定义方法
        val req = request(url).method("MKCOL", ByteArray(0).toRequestBody(null)).build()
        http.newCall(req).execute().use { response ->
            // 200/201/204 新建成功；405 目录已存在；301/302 交给后续请求按实际地址走
            if (response.code !in 200..299 && response.code != 405 &&
                response.code != 301 && response.code != 302
            ) {
                throw failure(response)
            }
        }
    }

    private fun request(url: String): Request.Builder {
        val builder = Request.Builder().url(url)
        if (settings.user.isNotBlank()) {
            builder.header("Authorization", Credentials.basic(settings.user, settings.password))
        }
        builder.header("User-Agent", "ComboReaderSync/1.0")
        return builder
    }

    override fun close() {
        // OkHttpClient 不用显式关闭；连接池会自己回收空闲连接
    }

    private fun failure(response: Response): IOException {
        val code = response.code
        val body = runCatching { response.body?.string() }.getOrNull().orEmpty()
        val detail = body.replace(Regex("\\s+"), " ").trim().take(160)
        val hint = when (code) {
            401 -> "WebDAV 账号或密码不对"
            403 -> "WebDAV 没有权限"
            404 -> "远程路径不存在"
            405 -> "WebDAV 不允许这个操作"
            409 -> "远程目录的上一层不存在"
            507 -> "WebDAV 空间不足"
            else -> "WebDAV 请求失败"
        }
        return IOException(if (detail.isEmpty()) "$hint（HTTP $code）" else "$hint（HTTP $code）：$detail")
    }
}
