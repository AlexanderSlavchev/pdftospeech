package bg.pdftospeech

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import bg.pdftospeech.data.Book
import bg.pdftospeech.data.Library
import bg.pdftospeech.pdf.PdfTextExtractor
import bg.pdftospeech.text.Sentence
import bg.pdftospeech.tts.AndroidTtsEngine
import bg.pdftospeech.tts.EngineStatus
import bg.pdftospeech.tts.SpeechEngine
import bg.pdftospeech.tts.SpeechListener
import bg.pdftospeech.tts.VoiceOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ReaderState(
    val book: Book? = null,
    val loading: Boolean = false,
    val loadPage: Int = 0,
    val loadTotal: Int = 0,
    val sentences: List<Sentence> = emptyList(),
    val current: Int = 0,
    val playing: Boolean = false,
    /** The PDF has no text layer (scanned pages). */
    val noText: Boolean = false,
    val error: String? = null,
)

class ReaderViewModel(app: Application) : AndroidViewModel(app), SpeechListener {
    private val library = Library(app)
    private val extractor = PdfTextExtractor(app)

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

    private val _voice = MutableStateFlow(library.voiceName)
    val voice: StateFlow<String?> = _voice

    private var engine: SpeechEngine? = null
    private var engineJobs: List<Job> = emptyList()
    private var loadJob: Job? = null

    /** Index of the last sentence handed to the engine. */
    private var queuedUpTo = -1

    init {
        startEngine()
    }

    private fun startEngine() {
        engineJobs.forEach { it.cancel() }
        engine?.release()
        val created = AndroidTtsEngine(getApplication(), library.voiceName)
        created.listener = this
        created.setRate(_rate.value)
        engine = created
        engineJobs = listOf(
            viewModelScope.launch { created.status.collect { _engineStatus.value = it } },
            viewModelScope.launch { created.voices.collect { _voices.value = it } },
        )
    }

    /** Called when the app returns to the foreground: the user may have just installed a voice. */
    fun retryEngineIfNeeded() {
        val status = _engineStatus.value
        if (status == EngineStatus.NO_BULGARIAN_VOICE || status == EngineStatus.FAILED) startEngine()
    }

    fun openBook(uri: Uri) {
        pause()
        loadJob?.cancel()
        val app = getApplication<Application>()
        try {
            app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            // Not every provider offers a persistable grant; the text is cached after the first read.
        }
        val key = uri.toString()
        val known = library.find(key)
        val book = (known ?: Book(uri = key, title = displayName(uri))).copy(lastOpened = System.currentTimeMillis())
        _state.value = ReaderState(book = book, loading = true)
        loadJob = viewModelScope.launch {
            try {
                val cached = withContext(Dispatchers.IO) { library.loadText(key) }
                val sentences = cached ?: extractor.extract(uri) { page, total ->
                    _state.update { it.copy(loadPage = page, loadTotal = total) }
                }.also { extracted ->
                    if (extracted.isNotEmpty()) withContext(Dispatchers.IO) { library.saveText(key, extracted) }
                }
                val saved = book.copy(
                    sentenceCount = sentences.size,
                    position = book.position.coerceIn(0, maxOf(0, sentences.size - 1)),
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.value = ReaderState(book = book, error = "Файлът не може да бъде прочетен: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun closeBook() {
        pause()
        loadJob?.cancel()
        _state.value = ReaderState()
        _books.value = library.books()
    }

    fun removeBook(book: Book) {
        library.remove(book.uri)
        try {
            getApplication<Application>().contentResolver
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
        _state.update { it.copy(playing = true, error = null) }
        engine.enqueue(s.current, s.sentences[s.current].text, flush = true)
        queuedUpTo = s.current
        queueAhead(s.current)
    }

    fun pause() {
        engine?.stop()
        if (_state.value.playing) _state.update { it.copy(playing = false) }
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

    fun setRate(rate: Float) {
        _rate.value = rate
        library.speechRate = rate
        engine?.setRate(rate)
    }

    /** Applies a new rate to the sentence being spoken (the slider calls this when released). */
    fun restartCurrentIfPlaying() {
        if (_state.value.playing) play()
    }

    fun setVoice(id: String) {
        _voice.value = id
        library.voiceName = id
        engine?.setVoice(id)
        restartCurrentIfPlaying()
    }

    private fun queueAhead(speaking: Int) {
        val sentences = _state.value.sentences
        val target = minOf(speaking + 1, sentences.size - 1)
        while (queuedUpTo < target) {
            queuedUpTo++
            engine?.enqueue(queuedUpTo, sentences[queuedUpTo].text, flush = false)
        }
    }

    override fun onStart(id: Int) {
        if (!_state.value.playing) return
        _state.update { it.copy(current = id) }
        savePosition(id)
        queueAhead(id)
    }

    override fun onDone(id: Int) {
        val s = _state.value
        if (s.playing && id >= s.sentences.size - 1) _state.update { it.copy(playing = false) }
    }

    override fun onError(id: Int) {
        engine?.stop()
        _state.update { it.copy(playing = false, error = "Гласът не успя да прочете текста. Проверете настройките за синтез на реч.") }
    }

    private fun savePosition(index: Int) {
        val book = _state.value.book ?: return
        val updated = book.copy(position = index)
        _state.update { it.copy(book = updated) }
        library.save(updated)
    }

    private fun displayName(uri: Uri): String {
        val resolver = getApplication<Application>().contentResolver
        val name = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }
        return (name ?: uri.lastPathSegment ?: "Книга").removeSuffix(".pdf").removeSuffix(".PDF")
    }

    override fun onCleared() {
        engine?.release()
        engine = null
    }
}
