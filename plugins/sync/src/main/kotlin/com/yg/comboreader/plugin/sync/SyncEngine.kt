package com.yg.comboreader.plugin.sync

import android.content.Context
import com.yg.comboreader.book.api.Book
import com.yg.comboreader.book.api.BookLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs

/**
 * 书架同步引擎。
 *
 * 可以配置多个备份目标（WebDAV / FTP / SFTP）。每次同步：
 *  1. 读取所有目标的 shelf.json，取 updatedAt 最新的一个作为基准（主目标）；
 *  2. 本地和主目标按原来的规则做三方合并、文件上传下载、删除墓碑；
 *  3. 把结果镜像到其余目标（缺的书 / 封面补传，墓碑对应的旧文件删掉，再写清单）。
 * 某个目标连不上只记一条失败，其它目标继续；只要至少有一个目标完成了这一轮同步，
 * 整轮就按成功处理（不能因为某个目标长期不可用，就一直把同步报成失败）。
 * 主目标写冲突（WebDAV ETag）会整轮重试。
 *
 * 远端目录：`shelf.json`、`books/<sha256>.<ext>`、`covers/<sha256>.img`。
 */
internal class SyncEngine(
    context: Context,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val mutex = Mutex()

    private val _status = MutableStateFlow(SyncStateStore.loadLastStatus(appContext))
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _testing = MutableStateFlow(SyncTestingState())
    val testing: StateFlow<SyncTestingState> = _testing.asStateFlow()

    private var closed = false

    /** 同步开始时由插件入口设置：拉起通知栏进度前台服务。 */
    var onSyncStart: (() -> Unit)? = null

    fun close() {
        closed = true
        scope.cancel()
    }

    /** 目标配置改过之后，上一次的连接测试结果就不再作数。 */
    fun invalidateTest(targetId: String) {
        val current = _testing.value
        if (current.results.containsKey(targetId)) {
            _testing.value = current.copy(results = current.results - targetId)
        }
    }

    fun syncNow() {
        if (closed) return
        scope.launch {
            if (!mutex.tryLock()) return@launch
            val runId = SyncNotificationHub.begin("正在检查同步目标…")
            runCatching { onSyncStart?.invoke() }
            try {
                _status.value = SyncStatus.Running("正在检查同步目标…")
                val config = SyncConfigStore.load(appContext)
                if (!config.isConfigured) throw IllegalStateException("先在下面配置至少一个同步目标")
                val outcome = withContext(Dispatchers.IO) {
                    sync(config) { step ->
                        _status.value = SyncStatus.Running(step.text)
                        SyncNotificationHub.update(runId, step.text, step.percent)
                    }
                }
                val now = System.currentTimeMillis()
                val ok = outcome.succeededTargets > 0
                SyncStateStore.saveLastStatus(appContext, ok, outcome.summary, now)
                _status.value = if (ok) {
                    SyncStatus.Done(outcome.summary, now)
                } else {
                    SyncStatus.Error(outcome.summary, now)
                }
                SyncNotificationHub.finish(runId, outcome.summary, failed = !ok)
            } catch (e: CancellationException) {
                SyncNotificationHub.finish(runId, "同步已取消", true)
                throw e
            } catch (t: Throwable) {
                val message = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                val now = System.currentTimeMillis()
                SyncStateStore.saveLastStatus(appContext, false, message, now)
                _status.value = SyncStatus.Error(message, now)
                SyncNotificationHub.finish(runId, message, true)
            } finally {
                mutex.unlock()
            }
        }
    }

    /** 逐个检查已经配置好的目标能不能进目录、读清单。 */
    fun testConnection() {
        if (closed) return
        scope.launch {
            if (!mutex.tryLock()) return@launch
            _testing.value = SyncTestingState(running = true)
            try {
                val config = SyncConfigStore.load(appContext)
                val indexed = config.targets.mapIndexedNotNull { index, target ->
                    if (target.isConfigured) index to target else null
                }
                if (indexed.isEmpty()) throw IllegalStateException("先填至少一个同步目标的地址和账号")
                val results = withContext(Dispatchers.IO) {
                    val out = LinkedHashMap<String, ConnectionTestResult>()
                    for ((_, target) in indexed) {
                        var remote: SyncRemote? = null
                        try {
                            remote = SyncRemoteFactory.open(appContext, target)
                            remote.ensureDirs()
                            remote.fetchManifest()
                            // 真正写一个探针文件再删掉：FTP 的数据通道 / 写权限有问题时，别只看控制连接就报成功
                            val probe = File(appContext.cacheDir, "sync-probe-${System.nanoTime()}.tmp")
                            probe.writeBytes(byteArrayOf(1))
                            val location = remote.bookUrl("sync-probe-${System.nanoTime()}", "tmp")
                            try {
                                remote.upload(location, probe)
                                remote.delete(location)
                            } finally {
                                probe.delete()
                            }
                            out[target.id] = ConnectionTestResult(true, "连接成功")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            out[target.id] = ConnectionTestResult(false, "连接失败：${t.brief()}")
                        } finally {
                            runCatching { remote?.close() }
                        }
                    }
                    out
                }
                _testing.value = SyncTestingState(results = results)
            } catch (e: CancellationException) {
                _testing.value = SyncTestingState()
                throw e
            } catch (t: Throwable) {
                _testing.value = SyncTestingState(
                    error = "连接测试失败：${t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName}",
                )
            } finally {
                mutex.unlock()
            }
        }
    }

    /**
     * 一轮同步。主目标写回清单时如果 ETag 对不上（另一台设备刚好也写了），
     * 重新读所有目标的清单、重新选最新、重新合并，最多试 3 次。
     */
    private suspend fun sync(config: SyncConfig, notify: (SyncStep) -> Unit): SyncOutcome {
        var attempt = 0
        while (true) {
            try {
                return syncOnce(config, notify)
            } catch (e: SyncConflictException) {
                attempt++
                if (attempt >= 3) {
                    throw IllegalStateException("远端书架正在被另一台设备修改，稍后再试")
                }
                notify(SyncStep("远端有更新，重新合并…"))
                delay(400)
            }
        }
    }

    private class Session(
        val target: SyncTarget,
        val index: Int,
        val remote: SyncRemote,
        val fetched: ManifestFetch,
        val manifest: Manifest,
    ) {
        val label: String get() = target.displayLabel(index)
    }

    private data class SyncOutcome(
        val summary: String,
        val succeededTargets: Int,
    )

    private suspend fun syncOnce(config: SyncConfig, notify: (SyncStep) -> Unit): SyncOutcome {
        BookLibrary.ensureLoaded(appContext)
        val indexed = config.targets.mapIndexedNotNull { index, target ->
            if (target.isConfigured) index to target else null
        }
        if (indexed.isEmpty()) throw IllegalStateException("先在下面配置至少一个同步目标")

        val failures = ArrayList<String>()
        val sessions = ArrayList<Session>()
        try {
            for ((index, target) in indexed) {
                val label = target.displayLabel(index)
                notify(SyncStep("正在检查 $label…"))
                var remote: SyncRemote? = null
                try {
                    remote = SyncRemoteFactory.open(appContext, target)
                    remote.ensureDirs()
                    val fetched = remote.fetchManifest()
                    val manifest = fetched.text?.let { Manifest.parse(it) } ?: Manifest()
                    sessions.add(Session(target, index, remote, fetched, manifest))
                } catch (e: CancellationException) {
                    runCatching { remote?.close() }
                    throw e
                } catch (t: Throwable) {
                    runCatching { remote?.close() }
                    failures.add("$label 连接失败：${t.brief()}")
                }
            }
            if (sessions.isEmpty()) {
                throw IllegalStateException("所有同步目标都连接失败：${failures.firstOrNull() ?: "未知错误"}")
            }
            val primary = sessions.maxByOrNull { it.manifest.stamp() }
                ?: throw IllegalStateException("没有可用的同步目标")
            notify(SyncStep("按最新的 ${primary.label} 合并…"))
            return syncWithPrimary(primary, sessions, failures, notify)
        } finally {
            sessions.forEach { runCatching { it.remote.close() } }
        }
    }

    private suspend fun syncWithPrimary(
        primary: Session,
        sessions: List<Session>,
        failures: MutableList<String>,
        notify: (SyncStep) -> Unit,
    ): SyncOutcome {
        val client = primary.remote
        val now = System.currentTimeMillis()
        val manifest = primary.manifest
        val remote = manifest.books
        val tombstones = manifest.deleted
        val snapshot = SyncStateStore.loadSnapshot(appContext)
        val hashCache = SyncStateStore.loadHashCache(appContext)

        // ---- 本地书架 + 内容哈希 ----
        notify(SyncStep("检查本地书架…"))
        val localBooks = BookLibrary.books.value
        val localByKey = LinkedHashMap<String, Book>()
        for (book in localBooks) {
            val file = File(book.filePath)
            if (!file.isFile) continue
            val key = hashOf(file, hashCache)
            if (!localByKey.containsKey(key)) localByKey[key] = book
        }

        // ---- 删除：先处理远端的墓碑，再对照快照找出本轮的本地删除 ----
        var deletedLocal = 0
        var deletedRemote = 0
        val filesToDelete = LinkedHashMap<String, String>()   // key -> format

        val tombIt = tombstones.entries.iterator()
        while (tombIt.hasNext()) {
            val entry = tombIt.next()
            val key = entry.key
            val at = entry.value
            val local = localByKey[key]
            val remoteEntry = remote[key]
            // 删掉之后又重新导入过同一本：本地或最新目标上有更新的 addedAt 就保留，撤掉墓碑
            if ((local != null && local.addedAt > at) ||
                (remoteEntry != null && remoteEntry.addedAt > at)
            ) {
                tombIt.remove()
            } else {
                if (local != null) {
                    runCatching { BookLibrary.remove(appContext, local.id) }
                    localByKey.remove(key)
                    deletedLocal++
                }
                snapshot.remove(key)
                remote.remove(key)
            }
        }

        val snapKeys = snapshot.keys.toList()
        for (key in snapKeys) {
            val local = localByKey[key]
            val r = remote[key]
            when {
                local == null && r != null -> {
                    // 本地删了：写墓碑，把远端条目也删掉
                    tombstones[key] = now
                    filesToDelete[key] = safeBookExt(r.format)
                    remote.remove(key)
                    snapshot.remove(key)
                    deletedRemote++
                }
                local == null && r == null -> snapshot.remove(key)
                // 本地还在、远端清单没有（又没有墓碑）：当作远端清单缺了这一条，稍后重新上传，
                // 不能因为清单丢了/被老版本覆盖就把本地书删掉。
            }
        }

        // 有墓碑的 key 不应再留在清单和快照里
        for (key in tombstones.keys) {
            remote.remove(key)
            snapshot.remove(key)
        }

        // ---- 只在本地的书：上传到主目标 ----
        val newLocalKeys = localByKey.keys.filter { it !in remote }
        var uploaded = 0
        for (key in newLocalKeys) {
            val local = localByKey[key] ?: continue
            val file = File(local.filePath)
            if (!file.isFile) continue
            notify(SyncStep("上传《${local.title}》…"))
            try {
                val format = safeBookExt(local.format)
                client.upload(client.bookUrl(key, format), file) { sent, total ->
                    val percent = if (total > 0) {
                        ((sent * 100) / total).toInt().coerceIn(0, 100)
                    } else {
                        null
                    }
                    val suffix = percent?.let { " $it%" } ?: "…"
                    notify(SyncStep("上传《${local.title}》$suffix", percent))
                }
                var hasCover = false
                local.coverPath?.let { path ->
                    val cover = File(path)
                    if (cover.isFile) {
                        client.upload(client.coverUrl(key), cover)
                        hasCover = true
                    }
                }
                remote[key] = RemoteBook(
                    key = key,
                    id = local.id,
                    title = local.title,
                    author = local.author,
                    format = format,
                    sizeBytes = file.length(),
                    progress = local.progress,
                    favorite = local.favorite,
                    addedAt = local.addedAt,
                    lastOpenedAt = local.lastOpenedAt,
                    hasCover = hasCover,
                )
                uploaded++
            } catch (t: Throwable) {
                failures.add("上传《${local.title}》失败：${t.brief()}")
            }
        }

        // ---- 只在主目标上的书：下载并收进本地书库 ----
        val newRemoteKeys = remote.keys.filter { it !in localByKey }
        var downloaded = 0
        for (key in newRemoteKeys) {
            val r = remote[key] ?: continue
            notify(SyncStep("下载《${r.title}》…"))
            val format = safeBookExt(r.format)
            val tmp = File(appContext.cacheDir, "sync-$key.$format")
            try {
                val ok = client.download(client.bookUrl(key, format), tmp)
                if (!ok) {
                    failures.add("下载《${r.title}》失败：远端没有文件")
                    continue
                }
                val coverBytes = if (r.hasCover) {
                    runCatching { client.getBytes(client.coverUrl(key)) }.getOrNull()
                } else {
                    null
                }
                val adopted = BookLibrary.adoptSynced(
                    appContext,
                    Book(
                        id = r.id,
                        title = r.title.ifBlank { "未命名" },
                        author = r.author,
                        format = format,
                        filePath = "",
                        coverPath = null,
                        sizeBytes = tmp.length(),
                        addedAt = r.addedAt,
                        progress = r.progress,
                        favorite = r.favorite,
                        lastOpenedAt = r.lastOpenedAt,
                    ),
                    tmp,
                    coverBytes,
                ).getOrThrow()
                localByKey[key] = adopted
                remote[key] = r.copy(id = adopted.id, hasCover = r.hasCover || adopted.coverPath != null)
                downloaded++
            } catch (t: Throwable) {
                failures.add("下载《${r.title}》失败：${t.brief()}")
            } finally {
                tmp.delete()
            }
        }

        // ---- 两边都有的书：合并进度 / 收藏 ----
        notify(SyncStep("合并阅读进度…"))
        val fresh = BookLibrary.books.value.associateBy { it.id }
        var merged = 0
        val coversToUpload = ArrayList<String>()
        for (key in localByKey.keys.toList()) {
            val local = localByKey[key] ?: continue
            val r = remote[key] ?: continue
            val cur = fresh[local.id] ?: local
            val s = snapshot[key]

            val mp: Float = when {
                s == null -> when {
                    r.lastOpenedAt > cur.lastOpenedAt -> r.progress
                    cur.lastOpenedAt > r.lastOpenedAt -> cur.progress
                    else -> maxOf(cur.progress, r.progress)
                }
                abs(cur.progress - s.progress) > EPS && abs(r.progress - s.progress) <= EPS -> cur.progress
                abs(r.progress - s.progress) > EPS && abs(cur.progress - s.progress) <= EPS -> r.progress
                abs(cur.progress - s.progress) > EPS && abs(r.progress - s.progress) > EPS ->
                    if (r.lastOpenedAt > cur.lastOpenedAt) r.progress else cur.progress
                else -> cur.progress
            }

            val mf: Boolean = if (s == null) {
                cur.favorite || r.favorite
            } else {
                val localChanged = cur.favorite != s.favorite
                val remoteChanged = r.favorite != s.favorite
                when {
                    localChanged && !remoteChanged -> cur.favorite
                    !localChanged && remoteChanged -> r.favorite
                    // 两边都改了：本地优先
                    else -> cur.favorite
                }
            }

            val ml = maxOf(cur.lastOpenedAt, r.lastOpenedAt)
            val localChanged = abs(cur.progress - mp) > EPS || cur.favorite != mf || cur.lastOpenedAt != ml
            if (localChanged) {
                runCatching { BookLibrary.applySynced(appContext, cur.id, mp, mf, ml) }
            }

            val cover = cur.coverPath?.let(::File)?.takeIf { it.isFile }
            val hasCover = r.hasCover || cover != null
            val next = r.copy(
                id = if (r.id.isBlank()) cur.id else r.id,
                title = cur.title.ifBlank { r.title },
                author = cur.author.ifBlank { r.author },
                format = safeBookExt(cur.format),
                sizeBytes = File(cur.filePath).length().takeIf { it > 0 } ?: r.sizeBytes,
                progress = mp,
                favorite = mf,
                addedAt = r.addedAt.takeIf { it > 0 } ?: cur.addedAt,
                lastOpenedAt = ml,
                hasCover = hasCover,
            )
            if (next != r) remote[key] = next
            if (cover != null && !r.hasCover) coversToUpload.add(key)
            snapshot[key] = SnapshotBook(mp, mf)
            if (localChanged || next != r) merged++
        }

        for (key in coversToUpload) {
            val r = remote[key] ?: continue
            val local = localByKey[key] ?: continue
            val cover = local.coverPath?.let(::File) ?: continue
            if (!cover.isFile) continue
            runCatching { client.upload(client.coverUrl(key), cover) }
                .onSuccess { remote[key] = r.copy(hasCover = true) }
                .onFailure {
                    remote[key] = r.copy(hasCover = false)
                    failures.add("上传《${local.title}》封面失败：${it.brief()}")
                }
        }

        // ---- 写回主目标清单 ----
        notify(SyncStep("写回 ${primary.label} 的书架…"))
        manifest.books = remote
        manifest.deleted = tombstones
        manifest.updatedAt = now
        val finalJson = manifest.toJson()
        client.putManifest(finalJson, primary.fetched.etag, primary.fetched.text != null)
        // 主目标清单写成功，这一轮就已经有一个目标真正同步完了
        var succeededTargets = 1

        // 清单写成功后才保存快照和哈希缓存
        SyncStateStore.saveSnapshot(appContext, snapshot)
        val alivePaths = BookLibrary.books.value.map { it.filePath }.toSet()
        hashCache.keys.retainAll(alivePaths)
        SyncStateStore.saveHashCache(appContext, hashCache)

        // 主目标上已经删掉的书，文件也清理掉
        for ((key, format) in filesToDelete) {
            runCatching { client.delete(client.bookUrl(key, format)) }
            runCatching { client.delete(client.coverUrl(key)) }
        }

        // ---- 镜像到其余目标 ----
        var mirrored = 0
        var mirrorUploads = 0
        for (session in sessions) {
            if (session === primary) continue
            notify(SyncStep("更新 ${session.label}…"))
            try {
                val targetRemote = session.remote
                val old = session.manifest
                for ((key, entry) in remote) {
                    val local = localByKey[key] ?: continue
                    val file = File(local.filePath)
                    val oldEntry = old.books[key]
                    val format = entry.format
                    if (oldEntry == null || safeBookExt(oldEntry.format) != format) {
                        if (!file.isFile) continue
                        targetRemote.upload(targetRemote.bookUrl(key, format), file)
                        mirrorUploads++
                    }
                    val cover = local.coverPath?.let(::File)?.takeIf { it.isFile }
                    if (entry.hasCover && oldEntry?.hasCover != true && cover != null) {
                        targetRemote.upload(targetRemote.coverUrl(key), cover)
                    }
                }
                for (key in tombstones.keys) {
                    val oldEntry = old.books[key] ?: continue
                    runCatching { targetRemote.delete(targetRemote.bookUrl(key, oldEntry.format)) }
                    runCatching { targetRemote.delete(targetRemote.coverUrl(key)) }
                }
                targetRemote.putManifest(finalJson, null, true)
                mirrored++
                succeededTargets++
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                failures.add("${session.label} 更新失败：${t.brief()}")
            }
        }

        // 主目标已经写成功，后面的设置同步再出意外也只能算作“有项目未完成”，不能把整轮翻成失败
        val settingsParts = try {
            syncSettingsAndTts(sessions, localByKey, failures, notify)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            failures.add("同步阅读设置与朗读断点失败：${t.brief()}")
            emptyList()
        }

        val parts = ArrayList<String>()
        if (uploaded > 0) parts.add("上传 $uploaded 本")
        if (downloaded > 0) parts.add("下载 $downloaded 本")
        if (merged > 0) parts.add("更新 $merged 本")
        if (deletedLocal > 0) parts.add("删除本地 $deletedLocal 本")
        if (deletedRemote > 0) parts.add("删除远端 $deletedRemote 本")
        if (mirrorUploads > 0) parts.add("补传到备份 $mirrorUploads 本")
        if (mirrored > 0) parts.add("更新 $mirrored 个备份目标")
        parts.addAll(settingsParts)
        val baseSummary = if (parts.isEmpty()) {
            "基准：${primary.label} · 已是最新"
        } else {
            "基准：${primary.label} · " + parts.joinToString("，")
        }
        val summary = if (failures.isEmpty()) {
            baseSummary
        } else {
            "$baseSummary；另有 ${failures.size} 项未完成：${failures.first()}"
        }
        return SyncOutcome(summary = summary, succeededTargets = succeededTargets)
    }

    /**
     * 阅读设置 + 每本书的朗读断点。
     *
     * 设置文件放在同步目录根上的 settings.json，所有目标都有一份：
     * - 阅读设置按「最后一次修改时间」取最新；
     * - 朗读断点按每本书的 updatedAt 逐本合并，按书内容 sha256 索引，不依赖本地书 id；
     * - 合并结果写回本机，并覆盖到所有能读到设置文件的目标。
     *
     * 设置文件写入必须用覆盖写，不能走支持断点续传的 upload（否则新旧 JSON 会被拼在一起）。
     */
    private fun syncSettingsAndTts(
        sessions: List<Session>,
        booksByKey: Map<String, Book>,
        failures: MutableList<String>,
        notify: (SyncStep) -> Unit,
    ): List<String> {
        notify(SyncStep("同步阅读设置与朗读断点…"))
        data class ReadResult(val session: Session, val raw: String?, val readOk: Boolean)

        val localSettings = SettingsSyncStore.readLocalSettings(appContext)
        val localTts = SettingsSyncStore.readLocalTtsMarks(appContext, booksByKey)
        val readResults = ArrayList<ReadResult>()
        val remotes = ArrayList<SettingsSyncStore.RemoteSettings>()

        for (session in sessions) {
            val raw: String? = try {
                session.remote.getBytes(session.remote.settingsUrl())?.toString(Charsets.UTF_8)
            } catch (t: Throwable) {
                failures.add("${session.label} 读取设置失败：${t.brief()}")
                readResults.add(ReadResult(session, null, false))
                continue
            }
            if (raw == null) {
                readResults.add(ReadResult(session, null, true))
                continue
            }
            val parsed = SettingsSyncStore.parseRemote(raw)
            if (parsed == null) {
                failures.add("${session.label} 设置文件解析失败")
                readResults.add(ReadResult(session, raw, true))
                continue
            }
            remotes.add(parsed)
            readResults.add(ReadResult(session, raw, true))
        }

        val bestRemote = remotes.filter { it.settings != null }.maxByOrNull { it.updatedAt }
        var settingsApplied = false
        val finalUpdatedAt: Long
        var finalSettings: JSONObject
        if (bestRemote != null && bestRemote.settings != null && bestRemote.updatedAt > localSettings.updatedAt) {
            SettingsSyncStore.applySettings(appContext, bestRemote.settings, bestRemote.updatedAt)
            finalUpdatedAt = bestRemote.updatedAt
            finalSettings = SettingsSyncStore.readLocalSettings(appContext).settings
            settingsApplied = finalSettings.toString() != localSettings.settings.toString()
        } else {
            finalSettings = localSettings.settings
            val now = System.currentTimeMillis()
            finalUpdatedAt = if (localSettings.updatedAt > 0L) localSettings.updatedAt else now
            if (finalUpdatedAt != localSettings.updatedAt) {
                SettingsSyncStore.setUpdatedAt(appContext, finalUpdatedAt)
            }
        }

        val finalTts = SettingsSyncStore.mergeTts(localTts, remotes)
        val ttsContentChanged = finalTts.any { (key, mark) ->
            val local = localTts[key]
            local == null ||
                local.chapterIndex != mark.chapterIndex ||
                local.lineIndex != mark.lineIndex ||
                local.text != mark.text
        }
        SettingsSyncStore.applyTtsMarks(appContext, booksByKey, finalTts)

        val finalJson = SettingsSyncStore.buildFile(finalSettings, finalUpdatedAt, finalTts)
        val bytes = finalJson.toByteArray(Charsets.UTF_8)
        var uploadedTargets = 0
        for (read in readResults) {
            if (!read.readOk) continue
            if (read.raw == finalJson) continue
            try {
                read.session.remote.putBytes(read.session.remote.settingsUrl(), bytes)
                uploadedTargets++
            } catch (t: Throwable) {
                failures.add("${read.session.label} 写入设置失败：${t.brief()}")
            }
        }

        val parts = ArrayList<String>()
        if (settingsApplied) parts.add("阅读设置已更新")
        if (ttsContentChanged) parts.add("朗读断点已更新")
        if (uploadedTargets > 0 && !settingsApplied && !ttsContentChanged) {
            parts.add("设置与朗读断点已同步")
        }
        return parts
    }

    /** 书文件内容的 sha256；大小和修改时间都没变就复用缓存。 */
    private fun hashOf(file: File, cache: MutableMap<String, HashEntry>): String {
        val size = file.length()
        val mtime = file.lastModified()
        val cached = cache[file.path]
        if (cached != null && cached.size == size && cached.mtime == mtime) return cached.hash
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        cache[file.path] = HashEntry(size, mtime, hash)
        return hash
    }

    private fun Throwable.brief(): String = message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName

    private companion object {
        const val EPS = 0.0005f
    }
}

private data class SyncStep(val text: String, val percent: Int? = null)

private data class RemoteBook(
    val key: String,
    val id: String,
    val title: String,
    val author: String,
    val format: String,
    val sizeBytes: Long,
    val progress: Float,
    val favorite: Boolean,
    val addedAt: Long,
    val lastOpenedAt: Long,
    val hasCover: Boolean,
)

private class Manifest(
    var books: LinkedHashMap<String, RemoteBook> = LinkedHashMap(),
    var deleted: LinkedHashMap<String, Long> = LinkedHashMap(),
    var updatedAt: Long = 0L,
) {
    /** 比较新旧用的时间戳；老版本清单没写 updatedAt 但有内容时，不能当成空目标。 */
    fun stamp(): Long = updatedAt.takeIf { it > 0L }
        ?: if (books.isNotEmpty() || deleted.isNotEmpty()) 1L else 0L

    fun toJson(): String {
        val obj = JSONObject()
        obj.put("version", 1)
        obj.put("updatedAt", updatedAt)
        val arr = JSONArray()
        books.values.forEach { b ->
            arr.put(
                JSONObject()
                    .put("key", b.key)
                    .put("id", b.id)
                    .put("title", b.title)
                    .put("author", b.author)
                    .put("format", b.format)
                    .put("sizeBytes", b.sizeBytes)
                    .put("progress", b.progress.toDouble())
                    .put("favorite", b.favorite)
                    .put("addedAt", b.addedAt)
                    .put("lastOpenedAt", b.lastOpenedAt)
                    .put("hasCover", b.hasCover),
            )
        }
        obj.put("books", arr)
        val del = JSONArray()
        deleted.forEach { (key, at) -> del.put(JSONObject().put("key", key).put("at", at)) }
        obj.put("deleted", del)
        return obj.toString()
    }

    companion object {
        fun parse(raw: String): Manifest {
            val obj = JSONObject(raw)
            val books = LinkedHashMap<String, RemoteBook>()
            val arr = obj.optJSONArray("books") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val key = o.optString("key").lowercase()
                if (key.isBlank()) continue
                books[key] = RemoteBook(
                    key = key,
                    id = o.optString("id", ""),
                    title = o.optString("title", "未命名"),
                    author = o.optString("author", ""),
                    format = safeBookExt(o.optString("format", "txt")),
                    sizeBytes = o.optLong("sizeBytes", 0L),
                    progress = o.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f),
                    favorite = o.optBoolean("favorite", false),
                    addedAt = o.optLong("addedAt", 0L),
                    lastOpenedAt = o.optLong("lastOpenedAt", 0L),
                    hasCover = o.optBoolean("hasCover", false),
                )
            }
            val deleted = LinkedHashMap<String, Long>()
            val del = obj.optJSONArray("deleted") ?: JSONArray()
            for (i in 0 until del.length()) {
                val o = del.optJSONObject(i) ?: continue
                val key = o.optString("key").lowercase()
                if (key.isNotBlank()) deleted[key] = o.optLong("at", 0L)
            }
            return Manifest(books, deleted, obj.optLong("updatedAt", 0L))
        }
    }
}
