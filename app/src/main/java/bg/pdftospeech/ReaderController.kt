package bg.pdftospeech

import bg.pdftospeech.text.ReadingPlan
import bg.pdftospeech.text.Delivery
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
import android.provider.DocumentsContract
import bg.pdftospeech.bgmtts.Bgmtts
import bg.pdftospeech.data.Book
import bg.pdftospeech.data.Bookmark
import bg.pdftospeech.data.Library
import bg.pdftospeech.ocr.BookRecognizer
import bg.pdftospeech.ocr.PageImages
import bg.pdftospeech.ocr.PdfPageImages
import bg.pdftospeech.ocr.ScanPageImages
import bg.pdftospeech.ocr.ScanStore
import bg.pdftospeech.pdf.CoverRenderer
import bg.pdftospeech.pdf.PdfTextExtractor
import bg.pdftospeech.text.BookTextBuilder
import bg.pdftospeech.text.Chapter
import bg.pdftospeech.text.Chapters
import bg.pdftospeech.text.Formats
import bg.pdftospeech.text.Replacements
import bg.pdftospeech.text.Timing
import bg.pdftospeech.tts.AacWriter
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LoadStage { OPENING, TEXT, FIGURES, RECOGNIZING, IMPORTING }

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
    /** The text shown is only the beginning of the book: the rest is still being recognized. */
    val recognizing: Boolean = false,
    val chapters: List<Chapter> = emptyList(),
    val bookmarks: List<Bookmark> = emptyList(),
)

/** Saving a part of the book as a sound file: [done] of [total] sentences are ready. */
data class ExportState(
    val title: String,
    val done: Int,
    val total: Int,
    val finished: Boolean = false,
    val minutes: Int = 0,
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

    /** Reading stops by itself when the chapter being read ends. */
    private val _sleepAtChapterEnd = MutableStateFlow(false)
    val sleepAtChapterEnd: StateFlow<Boolean> = _sleepAtChapterEnd

    /** "Read X as Y": lower-case word -> what is said instead. */
    private val _replacements = MutableStateFlow(library.replacements)
    val replacements: StateFlow<Map<String, String>> = _replacements

    private val _export = MutableStateFlow<ExportState?>(null)
    val export: StateFlow<ExportState?> = _export
    private var exportJob: Job? = null

    private val _introShown = MutableStateFlow(library.introShown)
    val introShown: StateFlow<Boolean> = _introShown

    /** The last sentence recognized so far was read; reading goes on when more text arrives. */
    private var waitingForText = false

    /** The reader chose a place in the book since it was opened. */
    private var moved = false

    private val _style = MutableStateFlow(library.style)
    val style: StateFlow<SpeechStyle> = _style

    private val _musicTerms = MutableStateFlow(library.musicTerms)
    val musicTerms: StateFlow<Boolean> = _musicTerms

    private val _smartReading = MutableStateFlow(library.smartReading)
    val smartReading: StateFlow<Boolean> = _smartReading

    private var plan: ReadingPlan? = null

    /** What every sentence of the open book is (title, speech, note…); made anew when the text changes. */
    fun planOf(sentences: List<Sentence>): ReadingPlan =
        plan?.takeIf { it.sentences === sentences } ?: ReadingPlan(sentences).also { plan = it }

    /** Sentence [index] of the open book as the voice gets it, and the way it is to be said. */
    private fun textFor(sentences: List<Sentence>, index: Int): String =
        spoken(if (_smartReading.value) planOf(sentences).spoken(index) else sentences[index].text)

    private fun deliveryFor(sentences: List<Sentence>, index: Int): Delivery =
        if (_smartReading.value) planOf(sentences).delivery(index) else Delivery.PLAIN

    fun setSmartReading(on: Boolean) {
        _smartReading.value = on
        library.smartReading = on
        restartCurrentIfPlaying()
    }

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
        neuralEngine.setMusicTerms(_musicTerms.value)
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
            when {
                scans.isScan(uri) -> scans.pages(uri).firstOrNull()?.let { CoverRenderer.fromPicture(it, file) } ?: false
                library.find(uri)?.format.orEmpty() in setOf("", "pdf") -> CoverRenderer.render(app, Uri.parse(uri), file)
                else -> false // other formats bring their cover inside the file; it is saved when the text is read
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
        moved = false
        val key = uri.toString()
        val scan = scans.isScan(key)
        if (!scan) {
            try {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: SecurityException) {
                // Not every provider offers a persistable grant; the text is cached after the first read.
            }
        }
        val known = library.find(key)
        val fileName = if (scan) "" else fileName(uri)
        var book = (known ?: Book(uri = key, title = titleOf(fileName))).copy(lastOpened = System.currentTimeMillis())
        _state.value = ReaderState(book = book, loading = true)
        loadJob = scope.launch {
            var autoPlayed = false
            try {
                val cached = withContext(Dispatchers.IO) { library.loadText(key) }
                if (cached != null) {
                    show(book, cached, book.position.coerceIn(0, maxOf(0, cached.size - 1)), recognizing = false)
                } else {
                    // The text as it was before: of a book opened with an older version, or before its pages were changed.
                    val old = withContext(Dispatchers.IO) { library.loadLegacyText(key) ?: library.loadOldText(key) }
                    var started = false
                    // The place where the reader stopped last time is in the text on screen (while a book is
                    // being recognized, the text may not have reached it yet).
                    var settled = false
                    fun place(new: List<Sentence>, final: Boolean): Int {
                        val now = _state.value
                        val target = if (now.sentences.isNotEmpty() && (settled || moved || now.playing)) {
                            locate(now.sentences.map { it.text }, now.current, new, final)
                        } else {
                            locate(old, book.position, new, final)
                        }
                        if (target != null) settled = true
                        return target ?: maxOf(0, new.size - 1)
                    }
                    val extracted = try {
                        extractSentences(uri, key, fileName) { partial ->
                            if (!started) {
                                started = true
                                library.save(book)
                                _books.value = library.books()
                            }
                            show(book, partial, place(partial, final = false), recognizing = true)
                            if (autoPlay && settled && !autoPlayed) {
                                autoPlayed = true
                                if (!_state.value.playing && !moved) play()
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // The file is gone or no longer readable; the old text still is.
                        if (old.isNullOrEmpty()) throw e
                        Extracted(old.map { Sentence(it, 1) })
                    }
                    val sentences = extracted.sentences
                    if (known == null && extracted.title != null) book = book.copy(title = extracted.title)
                    book = book.copy(format = extracted.format.ifEmpty { book.format }, sentenceCount = sentences.size)
                    val position = place(sentences, final = true)
                    if (sentences.isNotEmpty() && extracted.format.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            library.saveText(key, sentences)
                            library.deleteLegacyText(key)
                            library.deleteOldText(key)
                            // A book of photographed pages keeps the text of each page: when pages are added
                            // or changed later, only those have to be recognized.
                            if (!scan) library.ocrDir(key).deleteRecursively()
                        }
                    }
                    show(book.copy(position = position), sentences, position, recognizing = false)
                }
                val shown = _state.value
                if (shown.sentences.isNotEmpty()) {
                    shown.book?.let {
                        val saved = it.copy(
                            sentenceCount = shown.sentences.size,
                            chapter = Chapters.indexAt(shown.chapters, shown.current) + 1,
                            chapters = shown.chapters.size,
                        )
                        library.save(saved)
                        _state.update { now -> now.copy(book = saved) }
                    }
                    _books.value = library.books()
                }
                launch { drawCover(key) }
                if (autoPlay && !autoPlayed && !_state.value.playing && !moved) play()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                pause()
                _state.value = ReaderState(book = book, error = "Файлът не може да бъде прочетен: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Where the sentence at [place] of the text [basis] is in [new]; null if it is not there yet (only
     * while a book is being recognized: unless [final], [new] is just its beginning).
     */
    private fun locate(basis: List<String>?, place: Int, new: List<Sentence>, final: Boolean): Int? {
        if (new.isEmpty()) return 0
        if (basis == null) return if (place < new.size || final) place.coerceIn(0, new.size - 1) else null
        val text = basis.getOrNull(place)
        if (text != null && text == new.getOrNull(place)?.text) return place
        val probe = text?.take(30)
        if (final || probe == null || new.any { probe in it.text }) return PositionMapper.map(basis, place, new)
        return null
    }

    /** Puts [sentences] on screen with the reader at [current]; reading that is going on is not interrupted. */
    private fun show(book: Book, sentences: List<Sentence>, current: Int, recognizing: Boolean) {
        val before = _state.value
        val chapters = Chapters.of(sentences)
        val marks = relocated(library.bookmarks(book.uri), sentences).also { if (!recognizing) library.saveBookmarks(book.uri, it) }
        // The sentences already handed to the voice are still the same ones.
        val same = before.sentences.isNotEmpty() && current == before.current &&
            (current..minOf(queuedUpTo, before.sentences.size - 1)).all { before.sentences[it].text == sentences.getOrNull(it)?.text }
        _state.value = before.copy(
            book = book.copy(position = current),
            loading = false,
            sentences = sentences,
            current = current,
            noText = !recognizing && sentences.isEmpty(),
            recognizing = recognizing,
            chapters = chapters,
            bookmarks = marks,
            error = null,
        )
        if (!before.playing) return
        when {
            waitingForText -> if (current + 1 < sentences.size) {
                _state.update { it.copy(current = current + 1) }
                play()
            } else if (!recognizing) {
                pause()
            }
            !same -> play()
            else -> queueAhead(current)
        }
    }

    /** Bookmarks remember their sentence, so they are found again when the text of the book was built anew. */
    private fun relocated(marks: List<Bookmark>, sentences: List<Sentence>): List<Bookmark> = marks.map { mark ->
        val probe = mark.text.take(30)
        if (probe.isEmpty() || sentences.getOrNull(mark.index)?.text?.startsWith(probe) == true) {
            mark
        } else {
            val found = sentences.indices.filter { probe in sentences[it].text }.minByOrNull { kotlin.math.abs(it - mark.index) }
            if (found != null) mark.copy(index = found) else mark
        }
    }.sortedBy { it.index }

    /** [format] is empty when the text is not the book's own (an old copy shown because the file is gone). */
    private class Extracted(val sentences: List<Sentence>, val title: String? = null, val format: String = "")

    /**
     * The sentences of a book read from its file: the text of an EPUB, FB2, DOCX or text file, the text
     * layer of a PDF, and text recognition for pages that are only pictures (a scanned PDF, photographed
     * pages). While pages are being recognized, [onPartial] gets the beginning of the book that is ready.
     */
    private suspend fun extractSentences(uri: Uri, key: String, fileName: String, onPartial: (List<Sentence>) -> Unit): Extracted {
        val scan = scans.isScan(key)
        val pages: MutableList<String>
        val open: () -> PageImages
        val figureDir = library.figureDir(key)
        var pdf: bg.pdftospeech.pdf.PdfText? = null
        // Pictures of photographed pages are named after their page and stay; anything else is found anew.
        if (!scan) withContext(Dispatchers.IO) { figureDir.deleteRecursively() }
        if (scan) {
            val files = withContext(Dispatchers.IO) {
                scans.migrateRecognized(key, library.ocrDir(key))
                scans.pages(key)
            }
            if (files.isEmpty()) throw java.io.IOException("снимките на страниците липсват")
            pages = MutableList(files.size) { "" }
            open = { ScanPageImages(files) }
        } else {
            val resolver = app.contentResolver
            val head = withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)?.use { stream ->
                    val buffer = ByteArray(2048)
                    var size = 0
                    while (size < buffer.size) {
                        val read = stream.read(buffer, size, buffer.size - size)
                        if (read <= 0) break
                        size += read
                    }
                    buffer.copyOf(size)
                } ?: throw java.io.IOException("файлът не може да се отвори")
            }
            val kind = Formats.detect(head, fileName)
            if (kind != Formats.Kind.PDF) {
                if (kind == Formats.Kind.TEXT && head.any { it.toInt() == 0 } && !isUtf16(head)) {
                    throw java.io.IOException("този вид файл не се поддържа. Отварят се PDF, EPUB, FB2, DOCX и TXT")
                }
                _state.update { it.copy(loadStage = LoadStage.TEXT) }
                return withContext(Dispatchers.IO) {
                    val onImage = { name: String, bytes: ByteArray ->
                        // Tiny pictures are ornaments and bullets, not illustrations.
                        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        if (bounds.outWidth >= 48 && bounds.outHeight >= 48) {
                            figureDir.mkdirs()
                            java.io.File(figureDir, name).writeBytes(bytes)
                        }
                    }
                    val parsed = Formats.parse(kind, onImage) { resolver.openInputStream(uri) ?: throw java.io.IOException("файлът не може да се отвори") }
                    parsed.cover?.let { if (CoverRenderer.fromBytes(it, library.coverFile(key))) _covers.update { n -> n + 1 } }
                    Extracted(BookTextBuilder.fromBlocks(parsed.blocks), parsed.title?.trim()?.takeIf { it.isNotEmpty() }?.take(120), "text")
                }
            }
            _state.update { it.copy(loadStage = LoadStage.TEXT) }
            pdf = extractor.extract(uri) { page, total -> _state.update { it.copy(loadPage = page, loadTotal = total) } }
            pages = pdf.pages
            open = { PdfPageImages(app, uri) }
        }
        val format = if (scan) "scan" else "pdf"
        val pictures = pages.indices.filter { index -> pages[index].count { it.isLetter() } < 10 }
        // A few pages without text in a normal book are illustrations; many of them mean the book was scanned.
        val recognize = pictures.isNotEmpty() && (scan || pictures.size * 5 >= pages.size)
        if (pdf != null) {
            _state.update { it.copy(loadStage = LoadStage.FIGURES, loadPage = 0) }
            try {
                extractor.addFigures(uri, pdf, skip = if (recognize) pictures.toSet() else emptySet(), directory = figureDir) { page, total ->
                    _state.update { it.copy(loadPage = page, loadTotal = total) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // The book is read without its pictures.
            }
        }
        if (recognize) {
            _state.update { it.copy(loadStage = LoadStage.RECOGNIZING, loadPage = 0, loadTotal = pictures.size, loadMinutesLeft = null) }
            WorkService.start(app)
            val started = SystemClock.elapsedRealtime()
            val before = java.util.concurrent.atomic.AtomicInteger(-1)
            if (!ocrLock.isHeld) ocrLock.acquire(MAX_OCR_MS)
            try {
                val known = java.util.concurrent.ConcurrentHashMap<Int, String>()
                val news = Channel<Unit>(Channel.CONFLATED)
                val recognized = coroutineScope {
                    // Lets the reader start listening: the pages up to the first one still missing are shown.
                    launch {
                        var published = 0
                        for (ignored in news) {
                            val ready = pictures.firstOrNull { !known.containsKey(it) } ?: pages.size
                            if (ready >= pages.size) break // the whole text follows at once
                            if (ready - published < (if (published == 0) 1 else PARTIAL_STEP)) continue
                            val beginning = withContext(Dispatchers.Default) {
                                // The last sentence may go on over the page, so it waits for the next one.
                                BookTextBuilder.build(List(ready) { known[it] ?: pages[it] }).dropLast(1)
                            }
                            if (beginning.size > _state.value.sentences.size || published == 0 && beginning.isNotEmpty()) {
                                published = ready
                                onPartial(beginning)
                            }
                        }
                    }
                    val images = withContext(Dispatchers.IO) { open() }
                    try {
                        BookRecognizer(app, library.ocrDir(key), figureDir).recognize(
                            images, pictures,
                            onPage = { page, text ->
                                known[page] = text
                                news.trySend(Unit)
                            },
                        ) { done ->
                            before.compareAndSet(-1, done) // pages already recognized in an earlier, interrupted run
                            val fresh = done - before.get()
                            val minutes = if (fresh >= 2) {
                                ((SystemClock.elapsedRealtime() - started) / fresh * (pictures.size - done) / 60_000).toInt() + 1
                            } else {
                                null
                            }
                            _state.update { it.copy(loadPage = done, loadMinutesLeft = minutes) }
                        }
                    } finally {
                        images.close()
                        news.close()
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
        return Extracted(withContext(Dispatchers.Default) { BookTextBuilder.build(pages) }, format = format)
    }

    private fun isUtf16(head: ByteArray): Boolean =
        head.size >= 2 && ((head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()) || (head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte()))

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
        cancelExport()
        _state.value = ReaderState()
        _books.value = library.books()
    }

    /** Reads the file of [book] anew (the text, and the illustrations in it), keeping the reader's place. */
    fun rereadBook(book: Book) {
        scope.launch {
            withContext(Dispatchers.IO) {
                library.deleteText(book.uri)
                library.ocrDir(book.uri).deleteRecursively()
            }
            openBook(Uri.parse(book.uri))
        }
    }

    /** The file of a picture named in a sentence of the open book. */
    fun figureFile(name: String): java.io.File? = _state.value.book?.let { java.io.File(library.figureDir(it.uri), name) }

    /** Whether the open book has pages that can be shown as they are (a PDF or photographed pages). */
    val hasPagePictures: Boolean get() = _state.value.book?.let { scans.isScan(it.uri) || it.format in setOf("", "pdf") } == true

    /** The picture of page [page] (counted from 1) of the open book, or null if it cannot be drawn. */
    suspend fun pagePicture(page: Int): android.graphics.Bitmap? {
        val book = _state.value.book ?: return null
        return withContext(Dispatchers.IO) {
            try {
                val images: PageImages = if (scans.isScan(book.uri)) ScanPageImages(scans.pages(book.uri)) else PdfPageImages(app, Uri.parse(book.uri))
                images.use { if (page - 1 in 0 until it.count) it.render(page - 1) else null }
            } catch (e: Exception) {
                null
            } catch (e: OutOfMemoryError) {
                null
            }
        }
    }

    fun renameBook(book: Book, title: String) {
        val name = title.trim().take(120)
        if (name.isEmpty()) return
        library.find(book.uri)?.let { library.save(it.copy(title = name)) }
        _books.value = library.books()
        _state.update { if (it.book?.uri == book.uri) it.copy(book = it.book.copy(title = name)) else it }
    }

    /** The pictures of a photographed book's pages, in reading order. */
    suspend fun pagesOf(book: Book): List<java.io.File> = withContext(Dispatchers.IO) { scans.pages(book.uri) }

    suspend fun movePage(book: Book, from: Int, to: Int) = changePages(book) { scans.move(book.uri, from, to) }

    suspend fun rotatePage(book: Book, index: Int) = changePages(book) { scans.rotate(book.uri, index, library.ocrDir(book.uri)) }

    suspend fun deletePage(book: Book, index: Int) = changePages(book) { scans.deletePage(book.uri, index, library.ocrDir(book.uri)) }

    /** After [change] the text of the book is put together again the next time it is opened. */
    private suspend fun changePages(book: Book, change: () -> Unit) {
        withContext(Dispatchers.IO) {
            scans.migrateRecognized(book.uri, library.ocrDir(book.uri))
            try {
                change()
            } catch (e: Exception) {
                // The page stays as it was.
            } catch (e: OutOfMemoryError) {
                // The same for a picture too large to turn on this phone.
            }
            library.deleteText(book.uri)
            library.coverFile(book.uri).delete()
        }
        drawCover(book.uri)
        _covers.update { it + 1 }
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
        waitingForText = false
        audioManager.requestAudioFocus(focusRequest)
        if (!wakeLock.isHeld) wakeLock.acquire(MAX_SESSION_MS)
        _state.update { it.copy(playing = true, buffering = true, error = null) }
        PlaybackService.start(app)
        claimMediaButtons()
        engine.enqueue(s.current, textFor(s.sentences, s.current), flush = true, delivery = deliveryFor(s.sentences, s.current))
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
    private fun spoken(text: String): String {
        val replaced = Replacements.apply(text, _replacements.value)
        return if (usesNeural) Stress.apply(replaced, _stress.value, Bgmtts::latinReading) else replaced
    }

    /** How the neural voice says a word in Latin letters: Bulgarian letters, '+' before the stressed vowel. */
    fun latinReading(word: String): String = Bgmtts.latinReading(word)

    fun setMusicTerms(on: Boolean) {
        _musicTerms.value = on
        library.musicTerms = on
        neuralEngine.setMusicTerms(on)
        restartCurrentIfPlaying()
    }

    /** Sets what is said instead of [word]; null or the word itself removes the rule. */
    fun setReplacement(word: String, spoken: String?) {
        val key = word.trim().lowercase()
        if (key.isEmpty()) return
        val value = spoken?.trim().orEmpty()
        val updated = if (value.isEmpty() || value.lowercase() == key) _replacements.value - key else _replacements.value + (key to value)
        _replacements.value = updated
        library.replacements = updated
        restartCurrentIfPlaying()
    }

    fun setIntroShown() {
        _introShown.value = true
        library.introShown = true
    }

    // ---------------------------------------------------------------- bookmarks

    /** Marks the sentence the reader is at; a second mark on the same sentence only changes its note. */
    fun addBookmark(note: String) {
        val s = _state.value
        val book = s.book ?: return
        val sentence = s.sentences.getOrNull(s.current) ?: return
        val mark = Bookmark(s.current, sentence.text.take(160), note.trim().take(200))
        val marks = (s.bookmarks.filter { it.index != s.current } + mark).sortedBy { it.index }
        library.saveBookmarks(book.uri, marks)
        _state.update { it.copy(bookmarks = marks) }
    }

    fun removeBookmark(mark: Bookmark) {
        val s = _state.value
        val book = s.book ?: return
        val marks = s.bookmarks - mark
        library.saveBookmarks(book.uri, marks)
        _state.update { it.copy(bookmarks = marks) }
    }

    // ---------------------------------------------------------------- saving as sound

    /** The sentences "save as sound" would take: the chapter the reader is in, or the whole book if it has none. */
    fun exportRange(): IntRange? {
        val s = _state.value
        if (s.sentences.isEmpty()) return null
        val index = Chapters.indexAt(s.chapters, s.current)
        val from = if (index < 0) 0 else s.chapters[index].start
        return from until Chapters.endOf(s.chapters, s.current, s.sentences.size)
    }

    /** Name of what [exportRange] covers. */
    fun exportTitle(): String {
        val s = _state.value
        val chapter = s.chapters.getOrNull(Chapters.indexAt(s.chapters, s.current))
        return chapter?.title?.take(60) ?: s.book?.title.orEmpty()
    }

    /** Reads [exportRange] with the chosen neural voice into an M4A file at [target]. */
    fun exportAudio(target: Uri) {
        val s = _state.value
        val range = exportRange() ?: return
        pause()
        exportJob?.cancel()
        val texts = range.map { textFor(s.sentences, it) }
        val deliveries = range.map { deliveryFor(s.sentences, it) }
        _export.value = ExportState(title = exportTitle(), done = 0, total = texts.size)
        WorkService.start(app)
        exportJob = scope.launch {
            val file = java.io.File(app.cacheDir, "export.m4a")
            if (!ocrLock.isHeld) ocrLock.acquire(MAX_OCR_MS)
            try {
                val seconds = withContext(Dispatchers.IO) {
                    val writer = AacWriter(file, Bgmtts.SAMPLE_RATE)
                    try {
                        texts.forEachIndexed { index, text ->
                            ensureActive()
                            val audio = neuralEngine.render(text, deliveries[index]) ?: throw java.io.IOException("гласът не успя да прочете изречение ${index + 1}")
                            writer.write(audio)
                            _export.update { it?.copy(done = index + 1) }
                        }
                        writer.finish()
                    } catch (e: Throwable) {
                        writer.cancel()
                        throw e
                    }
                    val out = app.contentResolver.openOutputStream(target) ?: throw java.io.IOException("файлът не може да се запише")
                    out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
                    writer.seconds
                }
                _export.update { it?.copy(finished = true, minutes = (seconds / 60f).toInt().coerceAtLeast(1)) }
            } catch (e: CancellationException) {
                deleteDocument(target)
                throw e
            } catch (e: Throwable) {
                deleteDocument(target)
                _export.update { it?.copy(error = "Записът не успя: ${e.message ?: e.javaClass.simpleName}") }
            } finally {
                file.delete()
                if (ocrLock.isHeld) ocrLock.release()
            }
        }
    }

    /** Stops a recording that is being made, or puts away the message about one that ended. */
    fun cancelExport() {
        exportJob?.cancel()
        exportJob = null
        _export.value = null
    }

    private fun deleteDocument(uri: Uri) {
        try {
            DocumentsContract.deleteDocument(app.contentResolver, uri)
        } catch (e: Exception) {
            // The empty file stays; nothing more can be done about it from here.
        }
    }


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
        waitingForText = false
        halt()
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    /** Stops speaking but keeps the audio focus request, so a short interruption can end by itself. */
    private fun halt(error: String? = null) {
        engine?.stop()
        waitingForText = false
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
        moved = true
        _state.update { it.copy(current = target) }
        savePosition(target)
        if (s.playing) play()
    }

    fun step(delta: Int) = seekTo(_state.value.current + delta)

    /** Forward by about [seconds] of reading, or back for a negative value. */
    fun skipSeconds(seconds: Int) {
        val s = _state.value
        if (s.sentences.isEmpty()) return
        seekTo(Timing.shifted(s.sentences, s.current, -seconds.toFloat(), _rate.value))
    }

    /** Start of the next chapter, or back to the start of this one and then of the one before it. */
    fun stepChapter(delta: Int) {
        val s = _state.value
        val index = Chapters.indexAt(s.chapters, s.current)
        if (delta > 0) {
            s.chapters.getOrNull(index + 1)?.let { seekTo(it.start) }
        } else {
            val start = s.chapters.getOrNull(index)?.start ?: 0
            seekTo(if (s.current > start + 1 || index <= 0) start else s.chapters[index - 1].start)
        }
    }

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

    /** Pauses reading after [minutes], letting the voice fade away at the end; null turns the timer off. */
    fun setSleepTimer(minutes: Int?) {
        sleepJob?.cancel()
        _sleepAtChapterEnd.value = false
        setVolume(1f)
        if (minutes == null) {
            _sleepAt.value = null
            return
        }
        val total = minutes * 60_000L
        _sleepAt.value = SystemClock.elapsedRealtime() + total
        sleepJob = scope.launch {
            delay(total - FADE_MS)
            for (step in 1..FADE_STEPS) {
                setVolume(1f - 0.9f * step / FADE_STEPS)
                delay(FADE_MS / FADE_STEPS)
            }
            _sleepAt.value = null
            pause()
            setVolume(1f)
        }
    }

    /** Reading stops when the chapter being read is over. */
    fun sleepAtChapterEnd() {
        setSleepTimer(null)
        _sleepAtChapterEnd.value = true
    }

    private fun setVolume(volume: Float) {
        neuralEngine.setVolume(volume)
        systemEngine?.setVolume(volume)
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
            engine?.enqueue(queuedUpTo, textFor(sentences, queuedUpTo), flush = false, delivery = deliveryFor(sentences, queuedUpTo))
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
        if (!s.playing) return
        if (id >= s.sentences.size - 1) {
            if (s.recognizing) {
                // More of the book is on its way; reading goes on as soon as it arrives.
                waitingForText = true
                _state.update { it.copy(buffering = true) }
            } else {
                pause()
            }
        } else if (_sleepAtChapterEnd.value && s.chapters.any { it.start == id + 1 }) {
            pause()
            _sleepAtChapterEnd.value = false
            _state.update { it.copy(current = id + 1) }
            savePosition(id + 1)
        }
    }

    override fun onError(id: Int) {
        if (id == SAMPLE_ID) return
        halt("Гласът не успя да прочете текста. Опитайте с друг глас от настройките.")
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    private fun savePosition(index: Int) {
        val s = _state.value
        val book = s.book ?: return
        val updated = book.copy(position = index, chapter = Chapters.indexAt(s.chapters, index) + 1, chapters = s.chapters.size)
        _state.update { it.copy(book = updated) }
        library.save(updated)
    }

    private fun fileName(uri: Uri): String {
        val name = try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }
        return name ?: uri.lastPathSegment?.substringAfterLast('/') ?: ""
    }

    private fun titleOf(fileName: String): String {
        val extension = fileName.substringAfterLast('.', "")
        val title = if (extension.lowercase() in EXTENSIONS) fileName.dropLast(extension.length + 1) else fileName
        return title.removeSuffix(".fb2").ifBlank { "Книга" }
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
        private const val FADE_MS = 20_000L
        private const val FADE_STEPS = 20
        private const val PARTIAL_STEP = 2
        private val EXTENSIONS = setOf("pdf", "epub", "fb2", "docx", "txt", "zip")

        /** What the file chooser is asked for; FB2 files often come without a proper type. */
        val BOOK_TYPES = arrayOf(
            "application/pdf", "application/epub+zip", "text/plain",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/x-fictionbook+xml", "application/x-fictionbook", "application/zip",
            "application/octet-stream", "text/xml", "application/xml",
        )
        private const val DEFAULT_VOICE = NEURAL + BgmttsEngine.WOMAN
    }
}
