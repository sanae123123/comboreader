package com.yg.comboreader.book.api

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * 书库。宿主侧的单例，界面插件读写它，数据落在 filesDir 里。
 *
 * 和 TtsEngineRegistry / ScreenRegistry 同一个套路：运行时可变、可持久化，
 * 不在任何编译期列表里写死。
 */
object BookLibrary {

    private const val INDEX_FILE = "library.json"
    private const val DIR_BOOKS = "books"
    private const val DIR_COVERS = "covers"

    private val _books = MutableStateFlow<List<Book>>(emptyList())
    val books: StateFlow<List<Book>> = _books.asStateFlow()

    private var loaded = false
    private val lock = Any()

    /** 首次使用前调一次，读盘 */
    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            _books.value = readIndex(context.applicationContext)
            loaded = true
        }
    }

    fun refresh(context: Context) {
        synchronized(lock) {
            _books.value = readIndex(context.applicationContext)
        }
    }

    /**
     * 导入一本。文件拷进私有目录，epub 顺手抽标题/作者/封面。
     */
    suspend fun import(context: Context, uri: Uri): Result<Book> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            ensureLoaded(app)

            val displayName = queryDisplayName(app, uri) ?: "未命名"
            val ext = displayName.substringAfterLast('.', "").lowercase().ifEmpty { "txt" }
            val id = UUID.randomUUID().toString().replace("-", "").take(12)

            val target = File(File(app.filesDir, DIR_BOOKS).apply { mkdirs() }, "$id.$ext")
            app.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { input.copyTo(it) }
            } ?: error("打不开这个文件")

            var title = displayName.substringBeforeLast('.').trim().ifEmpty { "未命名" }
            var author = ""
            var coverPath: String? = null

            // 元数据也交给格式解析插件；没有解析器时退回文件名 / 空作者。
            val meta = BookContent.metadata(app, target, ext)
            meta?.title?.let { title = it }
            meta?.author?.let { author = it }
            meta?.coverBytes?.let { bytes ->
                val cover = File(File(app.filesDir, DIR_COVERS).apply { mkdirs() }, "$id.img")
                if (runCatching { cover.writeBytes(bytes) }.isSuccess) {
                    coverPath = cover.absolutePath
                }
            }

            val book = Book(
                id = id,
                title = title,
                author = author,
                format = ext,
                filePath = target.absolutePath,
                coverPath = coverPath,
                sizeBytes = target.length(),
                addedAt = System.currentTimeMillis(),
            )

            synchronized(lock) {
                _books.value = listOf(book) + _books.value
                writeIndex(app, _books.value)
            }
            book
        }
    }

    /**
     * 同步插件用：把远端拿到的书收进本地书库。
     *
     * [source] 会复制进私有 books 目录；[book] 里的 filePath / coverPath 会被忽略，
     * 用本地路径重新落盘。[book.id] 还没被占用就沿用，否则重新生成一个，避免和本地已有的书撞 id。
     * 封面可选：[coverBytes] 不为空时写到本地的 covers 目录。
     */
    suspend fun adoptSynced(
        context: Context,
        book: Book,
        source: File,
        coverBytes: ByteArray? = null,
    ): Result<Book> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            ensureLoaded(app)
            if (!source.isFile) error("同步文件不存在")
            val ext = book.format.trim().lowercase()
                .takeIf { it.matches(Regex("[a-z0-9]+")) } ?: "txt"
            synchronized(lock) {
                val localId = book.id.takeIf { id ->
                    id.isNotBlank() && _books.value.none { it.id == id }
                } ?: UUID.randomUUID().toString().replace("-", "").take(12)
                val target = File(File(app.filesDir, DIR_BOOKS).apply { mkdirs() }, "$localId.$ext")
                source.copyTo(target, overwrite = true)

                var coverPath: String? = null
                if (coverBytes != null && coverBytes.isNotEmpty()) {
                    val cover = File(File(app.filesDir, DIR_COVERS).apply { mkdirs() }, "$localId.img")
                    if (runCatching { cover.writeBytes(coverBytes) }.isSuccess) {
                        coverPath = cover.absolutePath
                    }
                }

                val added = Book(
                    id = localId,
                    title = book.title.trim().ifEmpty { "未命名" },
                    author = book.author,
                    format = ext,
                    filePath = target.absolutePath,
                    coverPath = coverPath,
                    sizeBytes = target.length(),
                    addedAt = book.addedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                    progress = book.progress.coerceIn(0f, 1f),
                    favorite = book.favorite,
                    lastOpenedAt = book.lastOpenedAt,
                )
                _books.value = listOf(added) + _books.value
                writeIndex(app, _books.value)
                added
            }
        }
    }

    /**
     * 同步插件用：把远端合并后的阅读进度 / 收藏写回本地这本书，并沿用合并后的 lastOpenedAt
     * （updateProgress 会把时间刷成当前，不能直接拿来做跨设备合并）。
     * 返回是否真的有字段变化。
     */
    suspend fun applySynced(
        context: Context,
        bookId: String,
        progress: Float,
        favorite: Boolean,
        lastOpenedAt: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        ensureLoaded(app)
        synchronized(lock) {
            var changed = false
            val updated = _books.value.map { book ->
                if (book.id != bookId) return@map book
                val next = book.copy(
                    progress = progress.coerceIn(0f, 1f),
                    favorite = favorite,
                    lastOpenedAt = lastOpenedAt,
                )
                if (next != book) changed = true
                next
            }
            if (changed) {
                _books.value = updated
                writeIndex(app, updated)
            }
            changed
        }
    }

    suspend fun remove(context: Context, bookId: String) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        ensureLoaded(app)
        synchronized(lock) {
            val target = _books.value.firstOrNull { it.id == bookId } ?: return@withContext
            runCatching { File(target.filePath).delete() }
            target.coverPath?.let { runCatching { File(it).delete() } }
            _books.value = _books.value.filterNot { it.id == bookId }
            writeIndex(app, _books.value)
        }
    }

    suspend fun setFavorite(context: Context, bookId: String, favorite: Boolean) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        ensureLoaded(app)
        synchronized(lock) {
            _books.value = _books.value.map { if (it.id == bookId) it.copy(favorite = favorite) else it }
            writeIndex(app, _books.value)
        }
    }

    suspend fun updateProgress(context: Context, bookId: String, progress: Float) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        ensureLoaded(app)
        synchronized(lock) {
            _books.value = _books.value.map {
                if (it.id == bookId) {
                    it.copy(
                        progress = progress.coerceIn(0f, 1f),
                        lastOpenedAt = System.currentTimeMillis(),
                    )
                } else {
                    it
                }
            }
            writeIndex(app, _books.value)
        }
    }

    // ---------- 落盘 ----------

    private fun indexFile(context: Context) = File(context.filesDir, INDEX_FILE)

    private fun readIndex(context: Context): List<Book> {
        val file = indexFile(context)
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val path = o.optString("filePath")
                if (path.isEmpty() || !File(path).exists()) return@mapNotNull null
                Book(
                    id = o.optString("id"),
                    title = o.optString("title", "未命名"),
                    author = o.optString("author", ""),
                    format = o.optString("format", "txt"),
                    filePath = path,
                    coverPath = o.optString("coverPath").takeIf { it.isNotEmpty() && File(it).exists() },
                    sizeBytes = o.optLong("sizeBytes"),
                    addedAt = o.optLong("addedAt"),
                    progress = o.optDouble("progress", 0.0).toFloat(),
                    favorite = o.optBoolean("favorite", false),
                    lastOpenedAt = o.optLong("lastOpenedAt"),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun writeIndex(context: Context, books: List<Book>) {
        runCatching {
            val array = JSONArray()
            books.forEach { b ->
                array.put(
                    JSONObject()
                        .put("id", b.id)
                        .put("title", b.title)
                        .put("author", b.author)
                        .put("format", b.format)
                        .put("filePath", b.filePath)
                        .put("coverPath", b.coverPath ?: "")
                        .put("sizeBytes", b.sizeBytes)
                        .put("addedAt", b.addedAt)
                        .put("progress", b.progress.toDouble())
                        .put("favorite", b.favorite)
                        .put("lastOpenedAt", b.lastOpenedAt),
                )
            }
            indexFile(context).writeText(array.toString())
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }.getOrNull() ?: uri.lastPathSegment
}
