package com.yg.comboreader.plugin.sync

import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress

/**
 * FTP 后端（明文 FTP，二进制传输）。
 * ensureDirs() 之后工作目录固定在远程目录根上，后续所有位置都是相对这个根的路径。
 *
 * 数据连接方式自动选：先试 EPSV，再试 PASV，两种被动命令都不支持时退回主动模式（PORT / EPRT）。
 * 传输中断（网络抖动、进程被冻结、本地读取出错）后控制连接会留在半截状态，后面的命令都会收到
 * 服务端上一笔传输的迟到回复（常见表现就是 "FTP 500 Unknown command"）。所以任何一次传输失败
 * 都会断开重连；上传会从远端已收到的字节数接着传，并用 SIZE 校验最终大小。
 */
internal class FtpRemote(private val settings: SyncTarget) : SyncRemote {

    private val ftp = FTPClient()
    private val host: String
    private val port: Int
    private var dirsReady = false

    init {
        val hostPort = settings.hostPort()
        host = hostPort.first
        port = hostPort.second
    }

    private fun ensureConnected() {
        if (ftp.isConnected) return
        ftp.setControlEncoding("UTF-8")
        ftp.setAutodetectUTF8(true)
        ftp.setConnectTimeout(15_000)
        ftp.setDefaultTimeout(60_000)
        // 有 IPv4 地址就优先连 IPv4：IPv6 被动模式只能走 EPSV，部分服务器不支持
        val addresses = InetAddress.getAllByName(host)
        val address = addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
            ?: throw IOException("FTP 服务器地址解析失败：$host")
        ftp.connect(address, port)
        val loggedIn = try {
            ftp.login(settings.user, settings.password)
        } catch (e: IOException) {
            runCatching { ftp.disconnect() }
            throw e
        }
        if (!loggedIn) {
            val detail = describeReply()
            runCatching { ftp.disconnect() }
            throw IOException("FTP 登录失败（$detail）")
        }
        ftp.setFileType(FTP.BINARY_FILE_TYPE)
        ftp.setRemoteVerificationEnabled(false)
        chooseDataMode()
        ftp.setDataTimeout(60_000)
        dirsReady = false
    }

    /** EPSV / PASV 哪个能用就用哪个；两个都不行就改成主动模式。 */
    private fun chooseDataMode() {
        val epsv = runCatching { ftp.epsv() }.getOrDefault(-1)
        if (epsv == FTPReply.ENTERING_EPSV_MODE) {
            ftp.setUseEPSVwithIPv4(true)
            ftp.enterLocalPassiveMode()
            return
        }
        val pasv = runCatching { ftp.pasv() }.getOrDefault(-1)
        if (pasv == FTPReply.ENTERING_PASSIVE_MODE) {
            ftp.setUseEPSVwithIPv4(false)
            ftp.enterLocalPassiveMode()
            return
        }
        // 主动模式：让服务器连回来，适合只支持 PORT / EPRT 的老服务器或局域网
        ftp.enterLocalActiveMode()
    }

    private fun resetConnection() {
        runCatching { if (ftp.isConnected) ftp.disconnect() }
        dirsReady = false
    }

    private fun prepare() {
        ensureConnected()
        if (!dirsReady) ensureDirs()
    }

    override fun ensureDirs() {
        ensureConnected()
        if (dirsReady) return
        enterDir(settings.remoteDir)
        for (sub in listOf("books", "covers")) {
            if (ftp.changeWorkingDirectory(sub)) {
                ftp.changeToParentDirectory()
                continue
            }
            if (!ftp.makeDirectory(sub) && !ftp.changeWorkingDirectory(sub)) {
                throw IOException("FTP 建目录失败：$sub（${describeReply()}）")
            }
            if (!ftp.changeWorkingDirectory(sub)) {
                throw IOException("FTP 进入目录失败：$sub（${describeReply()}）")
            }
            ftp.changeToParentDirectory()
        }
        dirsReady = true
    }

    /** 进入远程目录；不存在就逐级创建（开头的 `/` 表示从服务器根目录开始）。 */
    private fun enterDir(dir: String) {
        val path = dir.trimEnd('/')
        if (path.isNotEmpty() && ftp.changeWorkingDirectory(path)) return
        if (path.isEmpty()) return

        val absolute = path.startsWith("/")
        if (absolute) {
            if (!ftp.changeWorkingDirectory("/")) {
                throw IOException("FTP 无法进入服务器根目录（${describeReply()}）")
            }
        }
        val parts = path.split('/').filter { it.isNotEmpty() }
        for (part in parts) {
            if (ftp.changeWorkingDirectory(part)) continue
            if (!ftp.makeDirectory(part)) {
                if (!ftp.changeWorkingDirectory(part)) {
                    throw IOException("FTP 建目录失败：$path（${describeReply()}）")
                }
            } else if (!ftp.changeWorkingDirectory(part)) {
                throw IOException("FTP 进入目录失败：$path（${describeReply()}）")
            }
        }
    }

    override fun fetchManifest(): ManifestFetch {
        prepare()
        return ManifestFetch(readTextOrNull("shelf.json"), null)
    }

    override fun putManifest(json: String, etag: String?, exists: Boolean) {
        writeBytes("shelf.json", json.toByteArray(Charsets.UTF_8), "FTP 写入清单失败")
    }

    override fun putBytes(location: String, bytes: ByteArray) {
        writeBytes(location, bytes, "FTP 写入 $location 失败")
    }

    /** 覆盖写（不能续传），失败会重连重试，写完用 SIZE 核对。 */
    private fun writeBytes(location: String, bytes: ByteArray, failure: String) {
        var attempt = 0
        var last: Throwable? = null
        while (attempt < MAX_RETRIES) {
            attempt++
            try {
                prepare()
                val ok = ByteArrayInputStream(bytes).use { ftp.storeFile(location, it) }
                if (!ok) throw IOException("$failure（${describeReply()}）")
                val remote = fileSizeOrNull(location)
                if (remote != null && remote != bytes.size.toLong()) {
                    throw IOException("$failure（写入 ${remote} / ${bytes.size} 字节）")
                }
                return
            } catch (e: IOException) {
                last = e
                resetConnection()
                if (attempt >= MAX_RETRIES) break
                backoff(attempt)
            }
        }
        throw IOException(last?.message ?: failure, last)
    }

    override fun getBytes(location: String): ByteArray? {
        prepare()
        try {
            val stream = ftp.retrieveFileStream(location) ?: run {
                if (ftp.replyCode == 550) return null
                throw IOException("FTP 读取失败：$location（${describeReply()}）")
            }
            val bytes = stream.use { it.readBytes() }
            if (!ftp.completePendingCommand()) {
                throw IOException("FTP 读取未完成：$location（${describeReply()}）")
            }
            return bytes
        } catch (e: IOException) {
            resetConnection()
            throw e
        }
    }

    override fun download(location: String, target: File): Boolean {
        prepare()
        target.parentFile?.mkdirs()
        try {
            val ok = target.outputStream().use { ftp.retrieveFile(location, it) }
            if (ok) return true
            if (ftp.replyCode == 550) return false
            throw IOException("FTP 下载失败：$location（${describeReply()}）")
        } catch (e: IOException) {
            resetConnection()
            throw e
        }
    }

    override fun upload(location: String, file: File) = upload(location, file, null)

    /**
     * 先看远端大小：已完整就跳过；短一截就 REST + STOR 接着传；超过本地大小就删掉重传。
     * 每次传输失败都会断开重连后重试，最多 [MAX_RETRIES] 次。结束后用 SIZE 再核对一遍。
     */
    override fun upload(location: String, file: File, onProgress: ((Long, Long) -> Unit)?) {
        val total = file.length()
        var attempt = 0
        var last: Throwable? = null
        while (attempt < MAX_RETRIES) {
            attempt++
            try {
                prepare()
                var current = fileSizeOrNull(location)
                if (current == total) {
                    onProgress?.invoke(total, total)
                    return
                }
                if (current != null && current > total) {
                    if (!ftp.deleteFile(location) && ftp.replyCode != 550) {
                        throw IOException("FTP 清理旧文件失败：$location（${describeReply()}）")
                    }
                    current = null
                }
                val offset = current ?: 0L
                if (offset > 0) onProgress?.invoke(offset, total)
                file.inputStream().use { input ->
                    if (offset > 0) skipFully(input, offset)
                    val source: InputStream = if (onProgress == null) {
                        input
                    } else {
                        CountingInputStream(input, offset, total, onProgress)
                    }
                    ftp.setRestartOffset(offset)
                    val ok = try {
                        ftp.storeFile(location, source)
                    } finally {
                        ftp.setRestartOffset(0)
                    }
                    if (!ok) throw IOException("FTP 上传失败：$location（${describeReply()}）")
                }
                val after = fileSizeOrNull(location)
                if (after != null && after != total) {
                    throw IOException("FTP 上传不完整：$location（${after} / $total 字节）")
                }
                onProgress?.invoke(total, total)
                return
            } catch (e: IOException) {
                last = e
                resetConnection()
                if (attempt >= MAX_RETRIES) break
                backoff(attempt)
            }
        }
        throw IOException(last?.message ?: "FTP 上传失败：$location", last)
    }

    override fun delete(location: String) {
        prepare()
        try {
            if (ftp.deleteFile(location)) return
            if (ftp.replyCode == 550) return
            throw IOException("FTP 删除失败：$location（${describeReply()}）")
        } catch (e: IOException) {
            resetConnection()
            throw e
        }
    }

    override fun bookUrl(key: String, format: String): String =
        "books/" + key + "." + safeBookExt(format)

    override fun coverUrl(key: String): String = "covers/" + key + ".img"

    override fun settingsUrl(): String = "settings.json"

    override fun close() {
        if (ftp.isConnected) {
            runCatching { ftp.logout() }
            runCatching { ftp.disconnect() }
        }
        dirsReady = false
    }

    private fun readTextOrNull(path: String): String? =
        getBytesRaw(path)?.toString(Charsets.UTF_8)

    /** 给 readTextOrNull 用，不重复走 prepare（调用方已经 prepare 过）。 */
    private fun getBytesRaw(path: String): ByteArray? {
        try {
            val stream = ftp.retrieveFileStream(path) ?: run {
                if (ftp.replyCode == 550) return null
                throw IOException("FTP 读取失败：$path（${describeReply()}）")
            }
            val bytes = stream.use { it.readBytes() }
            if (!ftp.completePendingCommand()) {
                throw IOException("FTP 读取未完成：$path（${describeReply()}）")
            }
            return bytes
        } catch (e: IOException) {
            resetConnection()
            throw e
        }
    }

    /** SIZE 能取到就返回字节数；文件不存在或服务器不支持 SIZE 时返回 null。 */
    private fun fileSizeOrNull(location: String): Long? =
        ftp.getSize(location)?.trim()?.toLongOrNull()

    private fun skipFully(input: InputStream, bytes: Long) {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else if (input.read() < 0) {
                throw IOException("本地文件在续传偏移处提前结束")
            } else {
                remaining--
            }
        }
    }

    private fun backoff(attempt: Int) {
        runCatching { Thread.sleep(250L * attempt) }
    }

    private fun describeReply(): String {
        val text = ftp.replyString?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        return when {
            text.isEmpty() -> "FTP ${ftp.replyCode}"
            text.startsWith(ftp.replyCode.toString()) -> "FTP $text"
            else -> "FTP ${ftp.replyCode}：$text"
        }
    }

    /** 只负责数进度；storeFile 失败时由外层断开重连，并从 SIZE 算出的偏移接着传。 */
    private class CountingInputStream(
        private val source: InputStream,
        start: Long,
        private val total: Long,
        private val onProgress: (Long, Long) -> Unit,
    ) : InputStream() {
        private var sent = start
        private var lastPercent =
            if (start <= 0 || total <= 0) -1 else ((start * 100) / total).toInt().coerceIn(0, 100)

        override fun read(): Int {
            val byte = source.read()
            if (byte >= 0) report(1)
            return byte
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val n = source.read(buffer, offset, length)
            if (n > 0) report(n.toLong())
            return n
        }

        private fun report(n: Long) {
            sent += n
            if (total <= 0) return
            val percent = ((sent * 100) / total).toInt().coerceIn(0, 100)
            if (percent != lastPercent) {
                lastPercent = percent
                onProgress(sent, total)
            }
        }

        override fun close() = source.close()

        override fun available(): Int = source.available()
    }

    private companion object {
        const val MAX_RETRIES = 3
    }
}
