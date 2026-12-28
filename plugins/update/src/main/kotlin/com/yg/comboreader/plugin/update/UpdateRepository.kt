package com.yg.comboreader.plugin.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

internal data class RemoteHost(
    val versionCode: Long,
    val versionName: String,
    val apkName: String,
    val size: Long,
    val sha256: String,
    val downloadUrl: String,
)

internal data class RemotePlugin(
    val id: String,
    val module: String,
    val name: String,
    val versionCode: Long,
    val versionName: String,
    val apkName: String,
    val size: Long,
    val sha256: String,
    val downloadUrl: String,
)

internal data class RemoteRelease(
    val tag: String,
    val title: String,
    val notes: String,
    val pageUrl: String,
    val publishedAt: String,
    val host: RemoteHost?,
    val plugins: List<RemotePlugin>,
)

internal class UpdateException(message: String, val httpCode: Int? = null) : Exception(message)

/**
 * 读取 GitHub 上最新 Release 的 plugin-updates.json，并按清单下载 APK。
 *
 * 不走 GitHub REST API：直接请求
 * `https://github.com/<owner>/<repo>/releases/latest/download/plugin-updates.json`，
 * 再按清单里的 tag 拼出各附件的下载地址。这样不会撞上匿名 API 每小时 60 次的限流，
 * 也不用保存任何 token。宿主和每个插件都是 Release 里的独立附件；插件更新时只下载
 * 对应插件 APK，不需要下载宿主大包。
 */
internal class UpdateRepository(
    private val owner: String = "sanae123123",
    private val repo: String = "comboreader",
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.MINUTES)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun fetchLatestRelease(): RemoteRelease = withContext(Dispatchers.IO) {
        val manifestUrl = "$GITHUB/$owner/$repo/releases/latest/download/$MANIFEST_NAME"
        val manifestText = try {
            getText(manifestUrl, "application/octet-stream", "最新 Release 的 $MANIFEST_NAME")
        } catch (e: UpdateException) {
            if (e.httpCode == 404) {
                throw UpdateException(
                    "最新 Release 里没有 $MANIFEST_NAME。发布时请用 tools/prepare_release.py 生成并上传这个清单。"
                )
            }
            throw e
        }
        val manifest = runCatching { JSONObject(manifestText) }
            .getOrElse { throw UpdateException("读取 $MANIFEST_NAME 失败：${it.message ?: "格式错误"}") }

        val schema = manifest.optInt("schema", 1)
        if (schema > 1) throw UpdateException("更新清单版本过新（schema=$schema），请先升级宿主")

        val tag = manifest.optString("release").trim()
        if (tag.isEmpty()) throw UpdateException("更新清单缺少 release 字段")

        val host = manifest.optJSONObject("host")?.let { parseHost(it, tag) }
        val plugins = ArrayList<RemotePlugin>()
        val array = manifest.optJSONArray("plugins") ?: JSONArray()
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: continue
            val id = obj.optString("id").trim()
            if (id.isEmpty()) continue
            val apkName = obj.optString("apk").trim()
            plugins.add(
                RemotePlugin(
                    id = id,
                    module = obj.optString("module").trim(),
                    name = obj.optString("name").trim().ifEmpty { id },
                    versionCode = obj.optLong("versionCode", 0L),
                    versionName = obj.optString("versionName").trim(),
                    apkName = apkName,
                    size = obj.optLong("size", 0L),
                    sha256 = obj.optString("sha256").trim(),
                    downloadUrl = if (apkName.isBlank()) "" else releaseAssetUrl(tag, apkName),
                )
            )
        }

        RemoteRelease(
            tag = tag,
            title = manifest.optString("title").trim().ifEmpty { tag },
            notes = manifest.optString("notes").trim(),
            pageUrl = releasePageUrl(tag),
            publishedAt = manifest.optString("publishedAt").trim(),
            host = host,
            plugins = plugins.distinctBy { it.id },
        )
    }

    /**
     * 下载到 target 并核对 SHA-256。校验失败会删掉文件并抛 [UpdateException]；
     * 成功时返回 target。
     */
    suspend fun download(
        url: String,
        target: File,
        expectedSha256: String,
    ): File = withContext(Dispatchers.IO) {
        if (url.isBlank()) throw UpdateException("发布清单里没有这个文件的下载地址")
        if (expectedSha256.isBlank()) throw UpdateException("发布清单里没有这个文件的 SHA-256")
        if (!url.startsWith("https://")) throw UpdateException("拒绝从非 HTTPS 地址下载")

        target.parentFile?.mkdirs()
        target.delete()
        try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/octet-stream")
                .build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw UpdateException(failureMessage(response), response.code)
                val body = response.body ?: throw UpdateException("下载响应为空")
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                body.byteStream().use { input ->
                    target.outputStream().use { output ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            total += read
                        }
                    }
                }
                if (total <= 0L) throw UpdateException("下载到的文件是空的")
                val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                if (!actual.equals(expectedSha256, ignoreCase = true)) {
                    throw UpdateException("下载校验失败：SHA-256 与发布清单不一致")
                }
            }
            target
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
    }

    private fun getText(url: String, accept: String, label: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", accept)
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                if (response.code == 404) {
                    throw UpdateException("$label 不存在（HTTP 404）", response.code)
                }
                if (!response.isSuccessful) throw UpdateException(failureMessage(response), response.code)
                response.body?.string() ?: throw UpdateException("GitHub 返回了空响应")
            }
        } catch (e: UpdateException) {
            throw e
        } catch (e: IOException) {
            throw UpdateException("网络连接失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun parseHost(obj: JSONObject, tag: String): RemoteHost {
        val apkName = obj.optString("apk").trim()
        return RemoteHost(
            versionCode = obj.optLong("versionCode", 0L),
            versionName = obj.optString("versionName").trim(),
            apkName = apkName,
            size = obj.optLong("size", 0L),
            sha256 = obj.optString("sha256").trim(),
            downloadUrl = if (apkName.isBlank()) "" else releaseAssetUrl(tag, apkName),
        )
    }

    private fun releaseAssetUrl(tag: String, assetName: String): String =
        GITHUB.toHttpUrl().newBuilder()
            .addPathSegment(owner)
            .addPathSegment(repo)
            .addPathSegment("releases")
            .addPathSegment("download")
            .addPathSegment(tag)
            .addPathSegment(assetName)
            .build()
            .toString()

    private fun releasePageUrl(tag: String): String =
        GITHUB.toHttpUrl().newBuilder()
            .addPathSegment(owner)
            .addPathSegment(repo)
            .addPathSegment("releases")
            .addPathSegment("tag")
            .addPathSegment(tag)
            .build()
            .toString()

    private fun failureMessage(response: Response): String {
        val text = runCatching { response.body?.string() }.getOrNull().orEmpty()
        val detail = text.replace(Regex("\\s+"), " ").trim().take(160)
        return when (response.code) {
            403 -> "GitHub 拒绝访问（HTTP 403）" +
                if (detail.isNotEmpty()) "：$detail" else ""
            429 -> "GitHub 下载被限流（HTTP 429）" +
                if (detail.isNotEmpty()) "：$detail" else ""
            else -> "GitHub 返回 HTTP ${response.code}" + if (detail.isNotEmpty()) "：$detail" else ""
        }
    }

    private companion object {
        const val GITHUB = "https://github.com"
        const val MANIFEST_NAME = "plugin-updates.json"
        const val USER_AGENT = "ComboReaderUpdateChecker/1.0"
    }
}
