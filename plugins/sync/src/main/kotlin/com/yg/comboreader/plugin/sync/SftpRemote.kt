package com.yg.comboreader.plugin.sync

import android.content.Context
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * SFTP 后端（JSch）：密码认证，首次连接记住主机密钥，之后对不上就报错。
 * 远程目录保留开头的 `/` 时按绝对路径处理，否则相对登录后的家目录。
 */
internal class SftpRemote(private val settings: SyncTarget, context: Context) : SyncRemote {

    private val appContext = context.applicationContext
    private val jsch = JSch()
    private var session: Session? = null
    private var channel: ChannelSftp? = null
    private var dirsReady = false
    private val root: String = settings.remoteDir

    private fun connect() {
        if (channel?.isConnected == true) return
        runCatching { channel?.disconnect() }
        runCatching { session?.disconnect() }
        channel = null
        session = null

        val (host, port) = settings.hostPort()
        val s = jsch.getSession(settings.user, host, port)
        s.setPassword(settings.password)
        s.setConfig("StrictHostKeyChecking", "yes")
        s.hostKeyRepository = TofuHostKeys(appContext)
        s.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        try {
            s.connect(20_000)
        } catch (e: JSchException) {
            runCatching { s.disconnect() }
            throw IOException("SFTP 连接失败：${friendly(e)}", e)
        }
        runCatching { s.setServerAliveInterval(30_000) }
        val ch = try {
            (s.openChannel("sftp") as ChannelSftp).also { it.connect(20_000) }
        } catch (e: JSchException) {
            runCatching { s.disconnect() }
            throw IOException("SFTP 打开通道失败：${friendly(e)}", e)
        }
        session = s
        channel = ch
        dirsReady = false
    }

    private fun friendly(e: Throwable): String =
        e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

    private fun prepare() {
        connect()
        if (!dirsReady) ensureDirs()
    }

    private fun ch(): ChannelSftp = channel ?: throw IOException("SFTP 未连接")

    override fun ensureDirs() {
        connect()
        if (dirsReady) return
        val c = ch()
        ensureDir(c, root)
        ensureDir(c, join(root, "books"))
        ensureDir(c, join(root, "covers"))
        dirsReady = true
    }

    private fun ensureDir(ch: ChannelSftp, path: String) {
        val absolute = path.startsWith("/")
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return
        var current = if (absolute) "/" else ""
        for (segment in segments) {
            current = when {
                current.isEmpty() -> segment
                current == "/" -> "/$segment"
                else -> "$current/$segment"
            }
            val attrs = statOrNull(ch, current)
            if (attrs != null) {
                if (!attrs.isDir) throw IOException("SFTP 路径不是目录：$current")
                continue
            }
            try {
                ch.mkdir(current)
            } catch (e: SftpException) {
                // 可能被并发建出来了
                val again = statOrNull(ch, current)
                if (again == null || !again.isDir) {
                    throw IOException("SFTP 建目录失败：$current（${e.message}）", e)
                }
            }
        }
    }

    private fun statOrNull(ch: ChannelSftp, path: String): SftpATTRS? = try {
        ch.stat(path)
    } catch (e: SftpException) {
        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) null
        else throw IOException("SFTP 查询失败：$path（${e.message}）", e)
    }

    private fun readOrNull(ch: ChannelSftp, path: String): ByteArray? = try {
        ch.get(path).use { it.readBytes() }
    } catch (e: SftpException) {
        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) null
        else throw IOException("SFTP 读取失败：$path（${e.message}）", e)
    }

    override fun fetchManifest(): ManifestFetch {
        prepare()
        val bytes = readOrNull(ch(), join(root, "shelf.json"))
        return ManifestFetch(bytes?.toString(Charsets.UTF_8), null)
    }

    override fun putManifest(json: String, etag: String?, exists: Boolean) {
        prepare()
        try {
            ch().put(
                ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)),
                join(root, "shelf.json"),
                ChannelSftp.OVERWRITE,
            )
        } catch (e: SftpException) {
            throw IOException("SFTP 写入清单失败：${e.message}", e)
        }
    }

    override fun getBytes(location: String): ByteArray? {
        prepare()
        return readOrNull(ch(), location)
    }

    override fun download(location: String, target: File): Boolean {
        prepare()
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        return try {
            ch().get(location, target.absolutePath)
            true
        } catch (e: SftpException) {
            if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return false
            throw IOException("SFTP 下载失败：$location（${e.message}）", e)
        }
    }

    override fun upload(location: String, file: File) {
        prepare()
        try {
            ch().put(file.absolutePath, location, ChannelSftp.OVERWRITE)
        } catch (e: SftpException) {
            throw IOException("SFTP 上传失败：$location（${e.message}）", e)
        }
    }

    override fun putBytes(location: String, bytes: ByteArray) {
        prepare()
        try {
            ch().put(ByteArrayInputStream(bytes), location, ChannelSftp.OVERWRITE)
        } catch (e: SftpException) {
            throw IOException("SFTP 写入文件失败：$location（${e.message}）", e)
        }
    }

    override fun delete(location: String) {
        prepare()
        try {
            ch().rm(location)
        } catch (e: SftpException) {
            if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return
            throw IOException("SFTP 删除失败：$location（${e.message}）", e)
        }
    }

    override fun bookUrl(key: String, format: String): String =
        join(join(root, "books"), "$key.${safeBookExt(format)}")

    override fun coverUrl(key: String): String = join(join(root, "covers"), "$key.img")

    override fun settingsUrl(): String = join(root, "settings.json")

    override fun close() {
        runCatching { channel?.disconnect() }
        runCatching { session?.disconnect() }
        channel = null
        session = null
        dirsReady = false
    }

    private fun join(base: String, name: String): String {
        val b = base.trimEnd('/')
        return if (b.isEmpty()) name else "$b/$name"
    }
}

/** 首次连接记住主机密钥，之后对不上就报错（TOFU）。 */
private class TofuHostKeys(context: Context) : HostKeyRepository {
    private val prefs = context.applicationContext
        .getSharedPreferences("combo_sync_hostkeys", Context.MODE_PRIVATE)

    override fun check(host: String, key: ByteArray): Int {
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(key)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val stored = prefs.getString(host, null)
        if (stored == null) {
            prefs.edit().putString(host, fingerprint).apply()
            return HostKeyRepository.OK
        }
        return if (stored == fingerprint) HostKeyRepository.OK else HostKeyRepository.CHANGED
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit

    override fun remove(host: String?, type: String?) = Unit

    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit

    override fun getKnownHostsRepositoryID(): String = "combo-sync"

    override fun getHostKey(): Array<HostKey>? = null

    override fun getHostKey(host: String?, type: String?): Array<HostKey>? = null
}

/** 清空已经信任的 SFTP 主机密钥；换过服务器 / 重装过系统后可以让下次同步重新信任。 */
internal fun clearTrustedSftpHostKeys(context: Context) {
    context.applicationContext
        .getSharedPreferences("combo_sync_hostkeys", Context.MODE_PRIVATE)
        .edit()
        .clear()
        .apply()
}
