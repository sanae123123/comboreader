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

            if (ext == "epub") {
                val meta = EpubMeta.read(target)
                meta.title?.let { title = it }
                meta.author?.let { author = it }
                meta.coverBytes?.let { bytes ->
                    val cover = File(File(app.filesDir, DIR_COVERS).apply { mkdirs() }, "$id.img")
                    if (runCatching { cover.writeBytes(bytes) }.isSuccess) {
                        coverPath = cover.absolutePath
                    }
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