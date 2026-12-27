package com.yg.comboreader.plugin.sync

import android.content.Context
import java.io.File

/**
 * 同步后端的统一接口。引擎只认这几个动作，后端自己决定是走 WebDAV 的 URL、
 * 还是 FTP / SFTP 的远程路径；[bookUrl] / [coverUrl] 返回的“位置”原样传回给其它方法。
 */
internal interface SyncRemote {
    /** 建好远程目录（远程目录本身 + books/ + covers/），已存在就跳过。 */
    fun ensureDirs()

    /** 读远端清单；还没同步过时 text 为 null。etag 仅 WebDAV 提供，用来做条件写。 */
    fun fetchManifest(): ManifestFetch

    /** 写回清单。etag / exists 只有 WebDAV 会用，其它后端直接覆盖。 */
    fun putManifest(json: String, etag: String?, exists: Boolean)

    /** 读一个小文件（封面）；不存在返回 null。 */
    fun getBytes(location: String): ByteArray?

    /** 下载到本地文件；远端不存在返回 false。 */
    fun download(location: String, target: File): Boolean

    fun upload(location: String, file: File)

    /**
     * 上传并汇报进度（已发送字节数 / 总字节数）。
     * 不关心进度的后端沿用默认实现，只在结束时汇报一次 100%；FTP 后端会逐段汇报并支持续传。
     */
    fun upload(location: String, file: File, onProgress: ((Long, Long) -> Unit)?) {
        upload(location, file)
        onProgress?.invoke(file.length(), file.length())
    }

    /** 删除远端文件；不存在不算错。 */
    fun delete(location: String)

    fun bookUrl(key: String, format: String): String

    fun coverUrl(key: String): String

    /** 设置与朗读断点文件（settings.json）的位置。 */
    fun settingsUrl(): String

    /** 覆盖写一个小文件；不能走可续传的 upload，否则会把旧内容拼在新内容后面。 */
    fun putBytes(location: String, bytes: ByteArray)

    fun close()
}

internal object SyncRemoteFactory {
    fun open(context: Context, settings: SyncTarget): SyncRemote =
        when (settings.normalizedProtocol) {
            "ftp" -> FtpRemote(settings)
            "sftp" -> SftpRemote(settings, context)
            else -> WebDavClient(settings)
        }
}
