package bg.pdftospeech

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.PowerManager
import android.os.SystemClock
import bg.pdftospeech.data.Book
import bg.pdftospeech.data.Library
import bg.pdftospeech.ocr.BookRecognizer
import bg.pdftospeech.ocr.PageImages
import bg.pdftospeech.ocr.PdfPageImages
import bg.pdftospeech.ocr.ScanPageImages
import bg.pdftospeech.ocr.ScanStore
import bg.pdftospeech.pdf.CoverRenderer
import bg.pdftospeech.pdf.PdfTextExtractor
import bg.pdftospeech.text.BookTextBuilder
import bg.pdftospeech.text.PositionMapper
import bg.pdftospeech.text.Sentence
import bg.pdftospeech.text.Stress
import bg.pdftospeech.tts.AndroidTtsEngine
import bg.pdftospeech.tts.BgmttsEngine
import bg.pdftospeech.tts.EngineStatus
import bg.pdftospeech.tts.SpeechEngine
import bg.pdftospeech.tts.SpeechListener
import bg.pdftospeech.tts.SpeechStyle
import bg.pdftospeech.tts.VoiceOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LoadStage { OPENING, TEXT, RECOGNIZING, IMPORTING }

data class ReaderState(
    val book: Book? = null,
    val loading: Boolean = false,
    val loadPage: Int = 0,
    val loadTotal: Int = 0,
    val loadStage: LoadStage = LoadStage.OPENING,
    /** Rough time left for text recognition, once it can be told. */
    val loadMinutesLeft: Int? = null,
    val sentences: List<Sentence> = emptyList(),
    val current: Int = 0,
    val playing: Boolean = false,
    /** Play was pressed and the first sound has not come out yet. */
    val buffering: Boolean = false,
    /** The PDF has no text layer (scanned pages). */
    val noText: Boolean = false,
    val error: String? = null,
)

/**
 * The open book and its playback. Lives as long as the app process, so reading goes on while the
 * screen is off or another app is in front; [PlaybackService] shows its controls in a notification.
 */
class ReaderController(private val app: Application) : SpeechListener {
    private val scope = MainScope()
    private val library = Library(app)
    private val extractor = PdfTextExtractor(app)
    private val scans = ScanStore(app)

    private val _books = MutableStateFlow(library.books())
    val books: StateFlow<List<Book>> = _books

    private val _state = MutableStateFlow(ReaderState())
    val state: StateFlow<ReaderState> = _state

    private val _engineStatus = MutableStateFlow(EngineStatus.INITIALIZING)
    val engineStatus: StateFlow<EngineStatus> = _engineStatus

    private val _voices = MutableStateFlow<List<VoiceOption>>(emptyList())
    val voices: StateFlow<List<VoiceOption>> = _voices

    private val _rate = MutableStateFlow(library.speechRate)
    val rate: StateFlow<Float> = _rate

    /** Selected voice: "neural:<id>" for the built-in neural voices, "system:<name>" for the phone's own. */
    private val _voice = MutableStateFlow(library.voiceName?.takeIf { it.startsWith(NEURAL) || it.startsWith(SYSTEM) } ?: DEFAULT_VOICE)
    val voice: StateFlow<String> = _voice

    private val _fontSize = MutableStateFlow(library.fontSize.coerceIn(MIN_FONT, MAX_FONT))
    val fontSize: StateFlow<Int> = _fontSize

    private val _theme = MutableStateFlow(library.theme)
    val theme: StateFlow<String> = _theme

    /** When the sleep timer will pause reading ([SystemClock.elapsedRealtime] time), or null when it is off. */
    private val _sleepAt = MutableStateFlow<Long?>(null)
    val sleepAt: StateFlow<Long?> = _sleepAt
    private var sleepJob: Job? = null

    private val _style = MutableStateFlow(library.style)
    val style: StateFlow<SpeechStyle> = _style

    /** The reader's stress corrections: lower-case word -> position of the stressed vowel. */
    private val _stress = MutableStateFlow(library.stress)
    val stress: StateFlow<Map<String, Int>> = _stress

    /** Grows by one whenever a cover picture is drawn, so the list of books shows it. */
    private val _covers = MutableStateFlow(0)
    val covers: StateFlow<Int> = _covers

    private val neuralEngine = BgmttsEngine(app)
    private var systemEngine: SpeechEngine? = null
    private var systemJobs: List<Job> = emptyList()
    private var loadJob: Job? = null

    /** A sample asked for while the voice was still loading. */
    private var pendingSample: (() -> Unit)? = null

    /** Index of the last sentence handed to the engine. */
    private var queuedUpTo = -1

    private val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        )
        .setOnAudioFocusChangeListener { change -> onAudioFocusChange(change) }
        .build()

    /** Playback was stopped by a short interruption and should go on when it ends. */
    private var resumeOnFocusGain = false

    /** Keeps the processor awake while reading with the screen off; sentences are synthesized as we go. */
    private val wakeLock: PowerManager.WakeLock =
        (app.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "chetec:reading")

    /** Text recognition of a whole book takes minutes; it must not stop when the screen goes off. */
    private val ocrLock: PowerManager.WakeLock =
        (app.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "chetec:ocr")

    private val usesNeural: Boolean get() = _voice.value.startsWith(NEURAL)
    private val engine: SpeechEngine? get() = if (usesNeural) neuralEngine else systemEngine

    init {
        neuralEngine.listener = this
        neuralEngine.setRate(_rate.value)
        neuralEngine.setStyle(_style.value)
        neuralEngine.setVoice(_voice.value.removePrefix(NEURAL))
        if (usesNeural) neuralEngine.ensureLoaded()
        scope.launch { neuralEngine.status.collect { refreshEngineState() } }
        startSystemEngine()
        scope.launch { library.books().forEach { drawCover(it.uri) } }
    }

    fun coverFile(book: Book) = library.coverFile(book.uri)

    private suspend fun drawCover(uri: String) {
        val file = library.coverFile(uri)
        if (file.exists()) return
        val drawn = withContext(Dispatchers.IO) {
            if (scans.isScan(uri)) {
                scans.pages(uri).firstOrNull()?.let { CoverRenderer.fromPicture(it, file) } ?: false
            } else {
                CoverRenderer.render(app, Uri.parse(uri), file)
            }
        }
        if (drawn) _covers.update { it + 1 }
    }

    private fun startSystemEngine() {
        systemJobs.forEach { it.cancel() }
        systemEngine?.release()
        val created = AndroidTtsEngine(app, _voice.value.takeIf { it.startsWith(SYSTEM) }?.removePrefix(SYSTEM))
        created.listener = this
        created.setRate(_rate.value)
        created.setStyle(_style.value)
        systemEngine = created
        systemJobs = listOf(
            scope.launch { created.status.collect { refreshEngineState() } },
            scope.launch { created.voices.collect { refreshEngineState() } },
        )
    }

    private fun refreshEngineState() {
        _voices.value = neuralEngine.voices.value.map { it.copy(id = NEURAL + it.id) } +
            systemEngine?.voices?.value.orEmpty().map { it.copy(id = SYSTEM + it.id) }
        _engineStatus.value = engine?.status?.value ?: EngineStatus.INITIALIZING
        if (_engineStatus.value != EngineStatus.INITIALIZING) {
            val sample = pendingSample
            pendingSample = null
            sample?.invoke()
        }
    }

    /** Called when the app returns to the foreground: the user may have just installed a system voice. */
    fun retryEngineIfNeeded() {
        val status = systemEngine?.status?.value
        if (status == EngineStatus.NO_BULGARIAN_VOICE || status == EngineStatus.FAILED) startSystemEngine()
    }

    /** [autoPlay] starts reading as soon as the book is open (the "Continue" button). */
    fun openBook(uri: Uri, autoPlay: Boolean = false) {
        pause()
        loadJob?.cancel()
        val app = app
        val key = uri.toString()
        if (!scans.isScan(key)) {
            try {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: SecurityException) {
                // Not every provider offers a persistable grant; the text is cached after the first read.
            }
        }
        val known = library.find(key)
        val book = (known ?: Book(uri = key, title = displayName(uri))).copy(lastOpened = System.currentTimeMillis())
        _state.value = ReaderState(book = book, loading = true)
        loadJob = scope.launch {
            try {
                var position = book.position
                val cached = withContext(Dispatchers.IO) { library.loadText(key) }
                val sentences = cached ?: run {
                    // A book opened with an older version has its text stored without paragraphs and headings.
                    val legacy = withContext(Dispatchers.IO) { library.loadLegacyText(key) }
                    val extracted = try {
                        extractSentences(uri, key)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // The file is gone or no longer readable; the old text still is.
                        if (legacy.isNullOrEmpty()) throw e
                        return@run legacy.map { Sentence(it, 1) }
                    }
                    if (extracted.isNotEmpty()) {
                        if (legacy != null) position = PositionMapper.map(legacy, position, extracted)
                        withContext(Dispatchers.IO) {
                            library.saveText(key, extracted)
                            library.deleteLegacyText(key)
                            // A book of photographed pages keeps the text of each page: when pages are added
                            // later, only the new ones have to be recognized.
                            if (!scans.isScan(key)) library.ocrDir(key).deleteRecursively()
                        }
                    }
                    extracted
                }
                val saved = book.copy(
                    sentenceCount = sentences.size,
                    position = position.coerceIn(0, maxOf(0, sentences.size - 1)),
                )
                if (sentences.isNotEmpty()) {
                    library.save(saved)
                    _books.value = library.books()
                }
                _state.value = ReaderState(
                    book = saved,
                    sentences = sentences,
                    current = saved.position,
                    noText = sentences.isEmpty(),
                )
                launch { drawCover(key) }
                if (autoPlay) play()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.value = ReaderState(book = book, error = "Файлът не може да бъде прочетен: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /**
     * The sentences of a book read from its file: the text layer of a PDF, and text recognition for pages
     * that are only pictures (a scanned PDF, photographed pages).
     */
    private suspend fun extractSentences(uri: Uri, key: String): List<Sentence> {
        val scan = scans.isScan(key)
        val pages: MutableList<String>
        val open: () -> PageImages
        if (scan) {
            val files = withContext(Dispatchers.IO) { scans.pages(key) }
            if (files.isEmpty()) throw java.io.IOException("снимките на страниците липсват")
            pages = MutableList(files.size) { "" }
            open = { ScanPageImages(files) }
        } else {
            _state.update { it.copy(loadStage = LoadStage.TEXT) }
            pages = extractor.extract(uri) { page, total -> _state.update { it.copy(loadPage = page, loadTotal = total) } }.toMutableList()
            open = { PdfPageImages(app, uri) }
        }
        val pictures = pages.indices.filter { index -> pages[index].count { it.isLetter() } < 10 }
        // A few pages without text in a normal book are illustrations; many of them mean the book was scanned.
        if (pictures.isNotEmpty() && (scan || pictures.size * 5 >= pages.size)) {
            _state.update { it.copy(loadStage = LoadStage.RECOGNIZING, loadPage = 0, loadTotal = pictures.size, loadMinutesLeft = null) }
            val started = SystemClock.elapsedRealtime()
            val before = java.util.concurrent.atomic.AtomicInteger(-1)
            if (!ocrLock.isHeld) ocrLock.acquire(MAX_OCR_MS)
            try {
                val recognized = withContext(Dispatchers.IO) { open() }.use { images ->
                    BookRecognizer(app, library.ocrDir(key)).recognize(images, pictures) { done ->
                        before.compareAndSet(-1, done) // pages already recognized in an earlier, interrupted run
                        val fresh = done - before.get()
                        val minutes = if (fresh >= 2) {
                            ((SystemClock.elapsedRealtime() - started) / fresh * (pictures.size - done) / 60_000).toInt() + 1
                        } else {
                            null
                        }
                        _state.update { it.copy(loadPage = done, loadMinutesLeft = minutes) }
                    }
                }
                for ((page, text) in recognized) pages[page] = text
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Recognition is not possible for this file; go on with whatever text the PDF has.
                if (pages.all { it.isBlank() }) throw e
            } finally {
                if (ocrLock.isHeld) ocrLock.release()
            }
        }
        return withContext(Dispatchers.Default) { BookTextBuilder.build(pages) }
    }

    /** Makes a book out of photographed pages ([pictures] in reading order) and opens it. */
    fun importScans(pictures: List<Uri>, title: String) {
        pause()
        loadJob?.cancel()
        val draft = Book(uri = "", title = title)
        _state.value = ReaderState(book = draft, loading = true, loadStage = LoadStage.IMPORTING, loadTotal = pictures.size)
        loadJob = scope.launch {
            val uri = try {
                withContext(Dispatchers.IO) { scans.import(pictures) { done, total -> _state.update { it.copy(loadPage = done, loadTotal = total) } } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.value = ReaderState(book = draft, error = "Снимките не могат да бъдат прочетени: ${e.message ?: e.javaClass.simpleName}")
                return@launch
            }
            library.save(Book(uri = uri, title = title, lastOpened = System.currentTimeMillis()))
            _books.value = library.books()
            openBook(Uri.parse(uri))
        }
    }

    fun isScan(book: Book): Boolean = scans.isScan(book.uri)

    /** Adds [pictures] as further pages at the end of a book of photographed pages and opens it. */
    fun appendScans(book: Book, pictures: List<Uri>) {
        pause()
        loadJob?.cancel()
        _state.value = ReaderState(book = book, loading = true, loadStage = LoadStage.IMPORTING, loadTotal = pictures.size)
        loadJob = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    scans.append(book.uri, pictures) { done, total -> _state.update { it.copy(loadPage = done, loadTotal = total) } }
                    library.deleteText(book.uri)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.value = ReaderState(book = book, error = "Снимките не могат да бъдат прочетени: ${e.message ?: e.javaClass.simpleName}")
                return@launch
            }
            openBook(Uri.parse(book.uri))
        }
    }

    fun closeBook() {
        pause()
        setSleepTimer(null)
        loadJob?.cancel()
        _state.value = ReaderState()
        _books.value = library.books()
    }

    fun removeBook(book: Book) {
        library.remove(book.uri)
        scans.delete(book.uri)
        if (scans.isScan(book.uri)) {
            _books.value = library.books()
            return
        }
        try {
            app.contentResolver
                .releasePersistableUriPermission(Uri.parse(book.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            // No persisted grant to release.
        }
        _books.value = library.books()
    }

    fun togglePlay() {
        if (_state.value.playing) pause() else play()
    }

    fun play() {
        val s = _state.value
        val engine = engine ?: return
        if (s.sentences.isEmpty() || _engineStatus.value != EngineStatus.READY) return
        resumeOnFocusGain = false
        audioManager.requestAudioFocus(focusRequest)
        if (!wakeLock.isHeld) wakeLock.acquire(MAX_SESSION_MS)
        _state.update { it.copy(playing = true, buffering = true, error = null) }
        PlaybackService.start(app)
        claimMediaButtons()
        engine.enqueue(s.current, spoken(s.sentences[s.current].text), flush = true)
        queuedUpTo = s.current
        queueAhead(s.current)
    }

    /**
     * Android sends the buttons of headphones to the app that last played sound. The phone's own speech
     * engine plays in another process, and the built-in voice needs a moment before its first sound, so a
     * tenth of a second of silence is played from here to make this app the one that gets them.
     */
    private fun claimMediaButtons() {
        try {
            val rate = 8000
            val silence = ShortArray(rate / 10)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(silence.size * 2)
                .build()
            track.write(silence, 0, silence.size)
            track.play()
            scope.launch {
                delay(500)
                track.release()
            }
        } catch (e: Exception) {
            // Only the headphone buttons depend on this; reading does not.
        }
    }

    /** The text as it is handed to the voice: with the reader's stress corrections, which only the neural voices understand. */
    private fun spoken(text: String): String = if (usesNeural) Stress.apply(text, _stress.value) else text

    /**
     * Stops reading and says [text] (by default the sentence the reader is at) with the current voice and
     * settings, so a change can be heard at once.
     */
    fun playSample(text: String? = null, applyCorrections: Boolean = true) {
        val engine = engine ?: return
        pause()
        if (_engineStatus.value == EngineStatus.INITIALIZING) { // the voice was just chosen and is still loading
            pendingSample = { playSample(text, applyCorrections) }
            return
        }
        if (_engineStatus.value != EngineStatus.READY) return
        val s = _state.value
        val sample = text ?: s.sentences.getOrNull(s.current)?.text?.take(220) ?: SAMPLE_TEXT
        audioManager.requestAudioFocus(focusRequest)
        claimMediaButtons()
        engine.enqueue(SAMPLE_ID, if (applyCorrections) spoken(sample) else sample, flush = true)
    }

    fun setStyle(style: SpeechStyle) {
        _style.value = style
        library.style = style
        neuralEngine.setStyle(style)
        systemEngine?.setStyle(style)
    }

    /** Sets where the stress of [word] falls ([index] of the vowel in it); null goes back to the voice's own choice. */
    fun setStress(word: String, index: Int?) {
        val key = word.lowercase()
        val updated = if (index == null) _stress.value - key else _stress.value + (key to index)
        _stress.value = updated
        library.stress = updated
        restartCurrentIfPlaying()
    }

    val usesNeuralVoice: Boolean get() = usesNeural

    fun pause() {
        pendingSample = null
        resumeOnFocusGain = false
        halt()
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    /** Stops speaking but keeps the audio focus request, so a short interruption can end by itself. */
    private fun halt(error: String? = null) {
        engine?.stop()
        if (wakeLock.isHeld) wakeLock.release()
        val s = _state.value
        if (s.playing || s.buffering || error != null) {
            _state.update { it.copy(playing = false, buffering = false, error = error ?: it.error) }
        }
    }

    private fun onAudioFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> pause()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (_state.value.playing) { // a call, a voice message
                halt()
                resumeOnFocusGain = true
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (resumeOnFocusGain) play()
            // Ducking is ignored: the phone's own speech engine asks for it while it speaks for us.
        }
    }

    fun seekTo(index: Int) {
        val s = _state.value
        if (s.sentences.isEmpty()) return
        val target = index.coerceIn(0, s.sentences.size - 1)
        _state.update { it.copy(current = target) }
        savePosition(target)
        if (s.playing) play()
    }

    fun step(delta: Int) = seekTo(_state.value.current + delta)

    /** Start of the next page, or back to the start of this page and then of the one before it. */
    fun stepPage(delta: Int) {
        val s = _state.value
        val sentences = s.sentences
        if (sentences.isEmpty()) return
        val page = sentences[s.current].page
        if (delta > 0) {
            val next = sentences.indexOfFirst { it.page > page }
            if (next >= 0) seekTo(next)
        } else {
            val pageStart = sentences.indexOfFirst { it.page == page }
            if (s.current > pageStart || pageStart == 0) {
                seekTo(pageStart)
            } else {
                val previousPage = sentences[pageStart - 1].page
                seekTo(sentences.indexOfFirst { it.page == previousPage })
            }
        }
    }

    /** Goes to the first sentence on [page], or on the next page that has text. */
    fun seekToPage(page: Int) {
        val sentences = _state.value.sentences
        val index = sentences.indexOfFirst { it.page >= page }
        seekTo(if (index >= 0) index else sentences.size - 1)
    }

    /** Pauses reading after [minutes]; null turns the timer off. */
    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        if (minutes == null) {
            _sleepAt.value = null
            return
        }
        _sleepAt.value = SystemClock.elapsedRealtime() + minutes * 60_000L
        sleepJob = scope.launch {
            delay(minutes * 60_000L)
            _sleepAt.value = null
            pause()
        }
    }

    fun setFontSize(size: Int) {
        val value = size.coerceIn(MIN_FONT, MAX_FONT)
        _fontSize.value = value
        library.fontSize = value
    }

    fun setTheme(theme: String) {
        _theme.value = theme
        library.theme = theme
    }

    fun setRate(rate: Float) {
        _rate.value = rate
        library.speechRate = rate
        neuralEngine.setRate(rate)
        systemEngine?.setRate(rate)
    }

    /** Applies a new rate to the sentence being spoken (called after a new speed is chosen). */
    fun restartCurrentIfPlaying() {
        if (_state.value.playing) play()
    }

    fun setVoice(id: String) {
        val wasPlaying = _state.value.playing
        pause() // stops the engine that is speaking now, which may not be the one chosen next
        _voice.value = id
        library.voiceName = id
        if (usesNeural) {
            neuralEngine.setVoice(id.removePrefix(NEURAL))
            neuralEngine.ensureLoaded()
        } else {
            systemEngine?.setVoice(id.removePrefix(SYSTEM))
        }
        refreshEngineState()
        if (wasPlaying) play()
    }

    private fun queueAhead(speaking: Int) {
        val sentences = _state.value.sentences
        val target = minOf(speaking + 1, sentences.size - 1)
        while (queuedUpTo < target) {
            queuedUpTo++
            engine?.enqueue(queuedUpTo, spoken(sentences[queuedUpTo].text), flush = false)
        }
    }

    override fun onStart(id: Int) {
        if (!_state.value.playing) return
        _state.update { it.copy(current = id, buffering = false) }
        savePosition(id)
        queueAhead(id)
    }

    override fun onDone(id: Int) {
        if (id == SAMPLE_ID) {
            if (!_state.value.playing) audioManager.abandonAudioFocusRequest(focusRequest)
            return
        }
        val s = _state.value
        if (s.playing && id >= s.sentences.size - 1) pause()
    }

    override fun onError(id: Int) {
        if (id == SAMPLE_ID) return
        halt("Гласът не успя да прочете текста. Опитайте с друг глас от „Глас“ горе вдясно.")
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    private fun savePosition(index: Int) {
        val book = _state.value.book ?: return
        val updated = book.copy(position = index)
        _state.update { it.copy(book = updated) }
        library.save(updated)
    }

    private fun displayName(uri: Uri): String {
        val resolver = app.contentResolver
        val name = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }
        return (name ?: uri.lastPathSegment ?: "Книга").removeSuffix(".pdf").removeSuffix(".PDF")
    }

    companion object {
        const val NEURAL = "neural:"
        const val SYSTEM = "system:"
        const val MIN_FONT = 14
        private const val SAMPLE_ID = -1
        private const val SAMPLE_TEXT = "Имало едно време един цар, който живеел в голям дворец. Какво ли го очаквало?"
        const val MAX_FONT = 32
        private const val MAX_SESSION_MS = 8 * 60 * 60 * 1000L
        private const val MAX_OCR_MS = 3 * 60 * 60 * 1000L
        private const val DEFAULT_VOICE = NEURAL + BgmttsEngine.WOMAN
    }
}
