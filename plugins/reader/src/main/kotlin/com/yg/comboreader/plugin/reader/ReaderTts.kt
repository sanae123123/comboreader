package com.yg.comboreader.plugin.reader

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import com.combo.core.utils.startPluginService
import com.yg.comboreader.book.api.Book
import com.yg.comboreader.book.api.BookContent
import com.yg.comboreader.book.api.BookLibrary
import com.yg.comboreader.book.api.Chapter
import com.yg.comboreader.tts.api.TtsConfigStore
import com.yg.comboreader.tts.api.TtsEngine
import com.yg.comboreader.tts.api.TtsEngineRegistry
import com.yg.comboreader.tts.api.TtsEnv
import com.yg.comboreader.tts.api.TtsOutput
import com.yg.comboreader.tts.api.TtsRequest
import com.yg.comboreader.tts.api.TtsVoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 阅读页的朗读：把当前话的纯文本切成「歌词行」，每一行单独交给已注册的 TTS 引擎
 * 合成并播放，同时往前预合成几句；播放位置按当前这一句更新，系统媒体进度条也按句走。
 *
 * 引擎、音色都来自 tts-api 的插件注册表，阅读器不认识具体实现。实例是全进程共享的
 * （[ReaderTtsHub]），朗读时由 [ReaderPlaybackService] 挂上前台服务 / 系统媒体会话，
 * 所以离开阅读页后仍能后台播放；换书 / 换话会由界面显式停止。
 */
internal class ReaderTts(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = TtsConfigStore(context)

    private val _settings = MutableStateFlow(ReaderTtsSettingsStore.load(context))
    val settings: StateFlow<ReaderTtsSettings> = _settings.asStateFlow()

    // 同步插件把远端的语速 / 音调 / 停顿写到本机时，朗读面板和后续合成立即用新值
    private val ttsSettingsPrefs = context.applicationContext
        .getSharedPreferences("reader_tts_settings", Context.MODE_PRIVATE)
    private val ttsSettingsListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            _settings.value = ReaderTtsSettingsStore.load(context)
        }

    init {
        ttsSettingsPrefs.registerOnSharedPreferenceChangeListener(ttsSettingsListener)
    }

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    /** 当前话按句 / 长句断点切出来的行，也是歌词式面板展示的内容 */
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    /** 正在朗读的行（从 0 开始） */
    private val _currentLine = MutableStateFlow(0)
    val currentLine: StateFlow<Int> = _currentLine.asStateFlow()

    /** 当前这一句的播放进度（毫秒），系统媒体播放器的进度条按它走 */
    private val _sentenceProgress = MutableStateFlow(ReaderSentenceProgress(0L, 0L))
    val sentenceProgress: StateFlow<ReaderSentenceProgress> = _sentenceProgress.asStateFlow()

    /** 面板打开后正在取正文 */
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    /** 正在朗读的书 / 话，供前台播放服务和媒体会话展示；完整停止时清空 */
    private val _nowPlaying = MutableStateFlow<ReaderNowPlaying?>(null)
    val nowPlaying: StateFlow<ReaderNowPlaying?> = _nowPlaying.asStateFlow()

    /** 出错时回调（主线程），界面拿去弹 Toast */
    var onError: ((String) -> Unit)? = null

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> mainHandler.post { pause() }
        }
    }

    private var lastBook: Book? = null
    private var lastChapter: Chapter? = null
    private var lastEngineId: String? = null
    private var lastVoiceId: String? = null

    private var job: Job? = null
    private var loadJob: Job? = null
    private var loadedKey: Pair<String, Int>? = null
    private var loadGeneration = 0
    private var generation = 0
    private var pendingStartLine = 0
    private var player: MediaPlayer? = null
    /** 书库进度按行同步，串行化避免旧进度晚到盖掉新进度 */
    private val progressMutex = Mutex()

    /**
     * 朗读面板打开时先把正文取出来显示（还没开始读也能看到这一话的内容）。
     * 同一话已经取过就不重复读 zip。
     */
    fun load(book: Book, chapter: Chapter) {
        val key = book.id to chapter.index
        if (loadedKey == key && _lines.value.isNotEmpty()) return
        loadJob?.cancel()
        if (loadedKey != key) {
            // 换了一话：先清掉上一话的歌词，别在取正文期间露出旧内容
            _lines.value = emptyList()
            _currentLine.value = 0
            pendingStartLine = 0
        }
        val gen = ++loadGeneration
        _loading.value = true
        loadJob = scope.launch {
            try {
                val split = withContext(Dispatchers.IO) {
                    splitLines(BookContent.load(context, book, chapter))
                }
                if (gen != loadGeneration) return@launch
                loadedKey = key
                _lines.value = split
                // 上次停在这一话的话，直接从那一行接着读
                val restored = restoredLine(book, chapter, split)
                _currentLine.value = restored
                pendingStartLine = restored
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (gen == loadGeneration) {
                    loadedKey = key
                    _lines.value = emptyList()
                    _currentLine.value = 0
                }
            } finally {
                if (gen == loadGeneration) _loading.value = false
            }
        }
    }

    /**
     * 更新语速 / 音调 / 句间停顿。存盘，下一次合成和下一句的停顿马上用新值。
     */
    fun updateSettings(value: ReaderTtsSettings) {
        val safe = value.normalized()
        _settings.value = safe
        ReaderTtsSettingsStore.save(context, safe)
    }

    /**
     * 开始 / 停止朗读。[engineId] / [voiceId] 来自朗读面板选中的引擎和音色；
     * 没给或已不可用时退回第一个配置齐全的引擎。
     */
    fun toggle(book: Book, chapter: Chapter, engineId: String? = null, voiceId: String? = null) {
        if (job?.isActive == true) {
            stop()
        } else {
            start(book, chapter, engineId, voiceId)
        }
    }

    /**
     * 点击歌词跳转：把当前行设到 [lineIndex]，阅读页由界面同步滚过去。
     * 正在朗读就从这一行重新开始；没在朗读则只记下起点，下次「开始朗读」从这一行读。
     */
    fun seekTo(
        lineIndex: Int,
        book: Book,
        chapter: Chapter,
        engineId: String? = null,
        voiceId: String? = null,
    ) {
        val last = _lines.value.lastIndex
        if (last < 0) return
        val target = lineIndex.coerceIn(0, last)
        val wasSpeaking = job?.isActive == true
        if (wasSpeaking) stopPlayback()
        _currentLine.value = target
        pendingStartLine = target
        rememberLine(book, chapter, _lines.value, target)
        if (wasSpeaking) start(book, chapter, engineId, voiceId)
    }

    private fun start(book: Book, chapter: Chapter, engineId: String?, voiceId: String?) {
        val picked = pickEngine(engineId, voiceId)
        if (picked == null) {
            onError?.invoke("没有可用的朗读引擎，请先在设置 → 朗读里配置")
            return
        }
        if (!requestAudioFocus()) {
            onError?.invoke("当前无法获取音频播放焦点")
            return
        }
        lastBook = book
        lastChapter = chapter
        lastEngineId = engineId
        lastVoiceId = voiceId

        val firstStart = _nowPlaying.value == null
        _nowPlaying.value = ReaderNowPlaying(
            bookId = book.id,
            chapterIndex = chapter.index,
            bookTitle = book.title,
            chapterTitle = chapter.title,
        )
        val key = book.id to chapter.index
        val gen = ++generation
        _speaking.value = true
        if (firstStart) {
            // 挂上前台播放服务，系统媒体控制里才会出现这一条朗读；起不来也只是没有通知栏
            runCatching {
                context.startPluginService(ReaderPlaybackService::class.java, ReaderPlaybackService.INSTANCE_ID)
            }
        }
        job = scope.launch {
            var failed = false
            var producer: Job? = null
            var queue: Channel<TtsOutput>? = null
            var contentLines: List<String> = emptyList()
            var resumeLine: Int? = null
            try {
                val lines = ensureLines(book, chapter, key)
                contentLines = lines
                if (lines.isEmpty()) {
                    failed = true
                    onError?.invoke("这一话没有可朗读的正文")
                    return@launch
                }
                val startAt = pendingStartLine.coerceIn(0, lines.lastIndex)
                pendingStartLine = startAt
                resumeLine = startAt
                _currentLine.value = startAt
                _sentenceProgress.value = ReaderSentenceProgress(0L, 0L)
                // 朗读起点就记下来：中途被杀进程也不会又从头开始
                rememberLine(book, chapter, lines, startAt)

                // 一句话一段音频：合成协程往前预合成几段，播放协程按顺序一句一句放
                val buffer = Channel<TtsOutput>(capacity = PREFETCH)
                queue = buffer
                producer = launch {
                    try {
                        for (index in startAt until lines.size) {
                            coroutineContext.ensureActive()
                            val output = synthesize(picked, lines[index], _settings.value)
                            try {
                                coroutineContext.ensureActive()
                                buffer.send(output)
                            } catch (t: Throwable) {
                                // 没送出去的段（尤其是系统 TTS 的 wav）当场删掉
                                deleteIfAudio(output)
                                throw t
                            }
                            if (output is TtsOutput.Error) break
                        }
                    } finally {
                        buffer.close()
                    }
                }

                for (index in startAt until lines.size) {
                    coroutineContext.ensureActive()
                    val out = buffer.receiveCatching().getOrNull()
                    if (out == null) {
                        resumeLine = index
                        failed = true
                        onError?.invoke("朗读失败：没有音频输出")
                        return@launch
                    }
                    if (out is TtsOutput.Error) {
                        resumeLine = index
                        failed = true
                        onError?.invoke("朗读失败：${out.message}")
                        return@launch
                    }
                    val source = when (out) {
                        is TtsOutput.AudioFile -> out.file.absolutePath
                        is TtsOutput.RemoteUrl -> out.url
                        is TtsOutput.Error -> {
                            // 上面已经拦掉了，这里只是让 when 穷尽
                            return@launch
                        }
                    }

                    _currentLine.value = index
                    pendingStartLine = index
                    resumeLine = index
                    _sentenceProgress.value = ReaderSentenceProgress(0L, 0L)
                    if (index != startAt) rememberLine(book, chapter, lines, index)
                    // 这一句播放期间按 MediaPlayer 的位置更新句内进度
                    val poll = launch { pollProgress() }
                    try {
                        play(source)
                    } finally {
                        poll.cancel()
                        // 系统 TTS 的 wav 一句一删，不在 cache 里越攒越多
                        deleteIfAudio(out)
                    }
                    // 句间停顿：每句放完等一会儿，再放下一句
                    val pauseMs = _settings.value.pauseMs
                    if (index < lines.lastIndex && pauseMs > 0) {
                        delay(pauseMs.toLong())
                    }
                }
                // 整话读完，下一次「开始朗读」从头来
                pendingStartLine = 0
                // 断点也回到开头（书库进度留在刚读完的位置）
                ReaderTtsMarkStore.save(
                    context,
                    book.id,
                    ReaderTtsMark(chapter.index, 0, lines.firstOrNull().orEmpty()),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                failed = true
                if (contentLines.isNotEmpty()) {
                    resumeLine = _currentLine.value.coerceIn(0, contentLines.lastIndex)
                }
                onError?.invoke("朗读出错：${t.message ?: t.javaClass.simpleName}")
            } finally {
                // 取消预取，把已经合成但没有播到的 wav 也删掉
                producer?.cancel()
                queue?.let { pending ->
                    pending.close()
                    while (true) {
                        val out = pending.tryReceive().getOrNull() ?: break
                        deleteIfAudio(out)
                    }
                }
                // stop() 会自己清状态；只有自然结束 / 自己失败时才由这里收尾
                if (gen == generation) {
                    // 异常停下来的那一句留在断点上，下次「开始朗读」从那里接，
                    // 不能沿用开场时的旧 pendingStartLine，否则会跳回起始位置。
                    if (failed && contentLines.isNotEmpty()) {
                        val retry = (resumeLine ?: _currentLine.value)
                            .coerceIn(0, contentLines.lastIndex)
                        pendingStartLine = retry
                        rememberLine(book, chapter, contentLines, retry)
                    }
                    stopPlayer()
                    job = null
                    _speaking.value = false
                    abandonAudioFocus()
                    if (failed) _nowPlaying.value = null
                }
            }
        }
    }

    /** 暂停：停掉当前音频但保留媒体会话 / 通知，下次从当前行继续。 */
    fun pause() {
        if (job?.isActive == true) stopPlayback()
    }

    /** 从系统媒体控制（通知 / 锁屏 / 耳机）继续上次的朗读。 */
    fun resume() {
        if (job?.isActive == true) return
        val book = lastBook ?: return
        val chapter = lastChapter ?: return
        start(book, chapter, lastEngineId, lastVoiceId)
    }

    /** 完整停止：清掉媒体会话，前台播放服务随之退出。 */
    fun stop() {
        stopPlayback()
        _nowPlaying.value = null
    }

    fun release() {
        stop()
        scope.cancel()
    }

    private fun stopPlayback() {
        if (job?.isActive == true) pendingStartLine = _currentLine.value
        generation++
        job?.cancel()
        job = null
        stopPlayer()
        _speaking.value = false
        abandonAudioFocus()
    }

    private fun requestAudioFocus(): Boolean {
        val manager = audioManager ?: return true
        @Suppress("DEPRECATION")
        return manager.requestAudioFocus(
            focusListener,
            AudioManager.STREAM_MUSIC,
            AudioManager.AUDIOFOCUS_GAIN,
        ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        @Suppress("DEPRECATION")
        audioManager?.abandonAudioFocus(focusListener)
    }

    private data class Picked(val engine: TtsEngine, val env: TtsEnv, val voice: TtsVoice)

    private fun pickEngine(engineId: String?, voiceId: String?): Picked? {
        val engines = TtsEngineRegistry.snapshot()
        val preferred = engineId?.let { id -> engines.firstOrNull { it.id == id } }
        val order = if (preferred == null) engines else listOf(preferred) + engines.filter { it.id != preferred.id }
        order.forEach { engine ->
            val env = TtsEnv(
                appContext = context.applicationContext,
                config = store.read(engine.id, engine.configFields),
                workDir = store.workDir(context, engine.id),
            )
            if (!engine.isReady(env)) return@forEach
            val voice = if (engine.id == preferred?.id) {
                engine.voices.firstOrNull { it.id == voiceId } ?: engine.voices.firstOrNull()
            } else {
                engine.voices.firstOrNull()
            } ?: return@forEach
            return Picked(engine, env, voice)
        }
        return null
    }

    private suspend fun ensureLines(book: Book, chapter: Chapter, key: Pair<String, Int>): List<String> {
        if (loadedKey == key && _lines.value.isNotEmpty()) return _lines.value
        loadJob?.cancel()
        if (loadedKey != key) {
            _lines.value = emptyList()
            _currentLine.value = 0
            pendingStartLine = 0
        }
        loadGeneration++
        _loading.value = true
        try {
            val split = withContext(Dispatchers.IO) {
                splitLines(BookContent.load(context, book, chapter))
            }
            loadedKey = key
            _lines.value = split
            val restored = restoredLine(book, chapter, split)
            _currentLine.value = restored
            pendingStartLine = restored
            return split
        } finally {
            _loading.value = false
        }
    }

    /**
     * 上次停在这一话的话，从保存的那一行接着读。
     * 切行规则变过（比如过滤纯符号段）导致行号对不上时，按保存的行文本找最近的同一句。
     */
    private fun restoredLine(book: Book, chapter: Chapter, lines: List<String>): Int {
        if (lines.isEmpty()) return 0
        val mark = ReaderTtsMarkStore.load(context, book.id) ?: return 0
        if (mark.chapterIndex != chapter.index) return 0
        val saved = mark.lineIndex.coerceIn(0, lines.lastIndex)
        if (mark.lineText.isEmpty() || lines[saved] == mark.lineText) return saved
        var best = -1
        var bestDist = Int.MAX_VALUE
        for (i in lines.indices) {
            if (lines[i] != mark.lineText) continue
            val dist = abs(i - saved)
            if (dist < bestDist) {
                best = i
                bestDist = dist
            }
        }
        return if (best >= 0) best else saved
    }

    /** 记下 TTS 断点，并把书库进度同步到这一句（退出阅读页后台朗读后，再进书也落在同一话）。 */
    private fun rememberLine(book: Book, chapter: Chapter, lines: List<String>, lineIndex: Int) {
        val text = lines.getOrNull(lineIndex) ?: return
        ReaderTtsMarkStore.save(context, book.id, ReaderTtsMark(chapter.index, lineIndex, text))
        val snapshot = lines
        scope.launch {
            progressMutex.withLock {
                val totalChapters = runCatching { BookContent.chapters(context, book).size }.getOrDefault(0)
                if (totalChapters <= 0) return@withLock
                val totalChars = snapshot.sumOf { it.length }.coerceAtLeast(1)
                val before = snapshot.subList(0, lineIndex.coerceIn(0, snapshot.size)).sumOf { it.length }
                val progress = ((chapter.index + before.toFloat() / totalChars) / totalChapters)
                    .coerceIn(0f, 1f)
                runCatching { BookLibrary.updateProgress(context, book.id, progress) }
            }
        }
    }

    /** 本地文件（系统 TTS 产出的 wav）和远端直链都能放；等这一段落完才继续合成下一段。 */
    private suspend fun play(source: String) {
        stopPlayer()
        val mp = MediaPlayer()
        player = mp
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                mp.setAudioAttributes(audioAttributes)
                mp.setDataSource(source)
                mp.setOnPreparedListener { if (cont.isActive) it.start() }
                mp.setOnCompletionListener { if (cont.isActive) cont.resume(Unit) }
                mp.setOnErrorListener { _, what, extra ->
                    if (cont.isActive) {
                        cont.resumeWithException(IllegalStateException("播放失败（$what/$extra）"))
                    }
                    true
                }
                cont.invokeOnCancellation {
                    runCatching { if (mp.isPlaying) mp.stop() }
                    runCatching { mp.release() }
                }
                mp.prepareAsync()
            }
        } finally {
            if (player === mp) {
                runCatching { if (mp.isPlaying) mp.stop() }
                runCatching { mp.release() }
                player = null
            }
        }
    }

    /** 一句话合成一段音频；引擎抛异常也收敛成 TtsOutput.Error，交给播放协程处理。 */
    private suspend fun synthesize(picked: Picked, text: String, settings: ReaderTtsSettings): TtsOutput =
        try {
            withContext(Dispatchers.IO) {
                picked.engine.synthesize(
                    picked.env,
                    TtsRequest(
                        text = text,
                        voiceId = picked.voice.id,
                        speed = ((settings.speed - 1f) * 500f).roundToInt().coerceIn(-500, 500),
                        pitch = settings.pitch.coerceIn(0.5f, 2.0f),
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            TtsOutput.Error(t.message ?: t.javaClass.simpleName, t)
        }

    /** 系统 TTS 产出的 wav 用完即删，不留在 cacheDir 里占空间。 */
    private fun deleteIfAudio(output: TtsOutput) {
        if (output is TtsOutput.AudioFile) {
            runCatching { output.file.delete() }
        }
    }

    /** 约 5 次 / 秒，更新当前这一句的播放进度；系统媒体进度条按这个走。 */
    private suspend fun pollProgress() {
        while (true) {
            delay(200)
            val mp = player ?: continue
            val duration = runCatching { mp.duration }.getOrDefault(0)
            if (duration <= 0) continue
            val position = runCatching { mp.currentPosition }.getOrDefault(0).coerceIn(0, duration)
            _sentenceProgress.value = ReaderSentenceProgress(position.toLong(), duration.toLong())
        }
    }

    private fun stopPlayer() {
        val mp = player
        player = null
        if (mp != null) {
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
        }
    }

    // ---------- 文本切行 / 分段 ----------

    /** 先按句末标点切句，太长的句子再在逗号 / 顿号附近断开，保证一行适合歌词式展示。 */
    private fun splitLines(raw: String): List<String> {
        val text = raw.replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return emptyList()
        val sentences = Regex("[^。！？!?…；;]+[。！？!?…；;]*")
            .findAll(text)
            .map { it.value.trim() }
            .filter { it.isNotEmpty() }
            .toList()
            .ifEmpty { listOf(text) }

        val out = ArrayList<String>()
        sentences.forEach { sentence ->
            var rest = sentence
            while (rest.length > MAX_LINE) {
                val window = rest.substring(0, MAX_LINE)
                val punctuationBreak = window.indexOfLast { it in "，,、：:—" }
                val cut = if (punctuationBreak >= MAX_LINE / 3) punctuationBreak + 1 else MAX_LINE
                val head = rest.substring(0, cut).trim()
                if (head.isNotEmpty()) out.add(head)
                rest = rest.substring(cut).trim()
            }
            if (rest.isNotEmpty()) out.add(rest)
        }
        // 纯符号 / 纯空白的段落（如 "***"、"……"、"◇◇◇" 这类分隔）不交给 TTS：
        // 有的接口遇到这种文本会直接报错，整话朗读就断在这里了。
        // 至少要有一个字母、数字或汉字才算能念的内容。
        return out.filter { line -> line.any { it.isLetterOrDigit() } }
    }

    private companion object {
        /** 歌词式展示一行最多多少字；超过就在标点处 / 硬断 */
        const val MAX_LINE = 24

        /** 一句话一段音频，合成协程最多往前预合成几句 */
        const val PREFETCH = 3
    }
}

/** 正在朗读的书 / 话，媒体会话和通知用。 */
internal data class ReaderNowPlaying(
    val bookId: String,
    val chapterIndex: Int,
    val bookTitle: String,
    val chapterTitle: String,
)

/** 当前这一句音频的播放位置 / 总时长（毫秒）。 */
internal data class ReaderSentenceProgress(
    val positionMs: Long,
    val durationMs: Long,
)

/**
 * 进程内唯一的朗读引擎：阅读界面和前台播放服务共享同一份状态。
 * 阅读页退出后不释放，朗读可以继续走到后台 / 锁屏。
 */
internal object ReaderTtsHub {
    @Volatile
    private var instance: ReaderTts? = null

    fun get(context: Context): ReaderTts =
        instance ?: synchronized(this) {
            instance ?: ReaderTts(context.applicationContext).also { instance = it }
        }

    fun peek(): ReaderTts? = instance
}
