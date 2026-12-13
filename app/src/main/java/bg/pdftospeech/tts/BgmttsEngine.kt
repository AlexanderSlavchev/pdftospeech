package bg.pdftospeech.tts

import bg.pdftospeech.text.Delivery
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Handler
import android.os.Looper
import bg.pdftospeech.bgmtts.Bgmtts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Neural Bulgarian voices that run on the phone itself (the bgmtts model, packed into the app).
 * One thread synthesizes sentences ahead of time while another plays them, so speech is continuous.
 */
class BgmttsEngine(context: Context) : SpeechEngine {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val synthThread: ExecutorService = Executors.newSingleThreadExecutor()
    private val playThread: ExecutorService = Executors.newSingleThreadExecutor()

    private val _status = MutableStateFlow(EngineStatus.INITIALIZING)
    override val status: StateFlow<EngineStatus> = _status
    override val voices: StateFlow<List<VoiceOption>> = MutableStateFlow(
        listOf(
            VoiceOption(WOMAN, "Глас БГ — женски (невронен, офлайн)"),
            VoiceOption(MAN, "Глас БГ — мъжки (невронен, офлайн)"),
        )
    )
    override var listener: SpeechListener? = null

    /** Bumped on every flush/stop so work queued for dropped sentences is skipped. */
    @Volatile
    private var generation = 0

    @Volatile
    private var voice = Bgmtts.Voice.WOMAN

    @Volatile
    private var rate = 1.0f

    @Volatile
    private var style = Bgmtts.Style()

    @Volatile
    private var released = false
    private var loadStarted = false
    private var tts: Bgmtts? = null
    private var track: AudioTrack? = null

    /** Loads the models (about a second) the first time one of these voices is needed. */
    fun ensureLoaded() {
        if (loadStarted || released) return
        loadStarted = true
        synthThread.execute {
            try {
                fun asset(name: String) = appContext.assets.open("bgmtts/$name").use { it.readBytes() }
                val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
                tts = Bgmtts(asset("text.int8.onnx"), asset("decoder.int8.onnx"), asset("stress_small.onnx"), threads)
                    .also { it.musicTerms = musicTerms }
                _status.value = EngineStatus.READY
            } catch (e: Throwable) {
                _status.value = EngineStatus.FAILED
            }
        }
    }

    override fun enqueue(id: Int, text: String, flush: Boolean, delivery: Delivery) {
        if (released) return
        ensureLoaded()
        if (flush) interrupt()
        val gen = generation
        synthThread.execute {
            if (gen != generation) return@execute
            val audio = try {
                // Above 1.2x the model is asked for its normal tempo and the player speeds it up with the pitch kept.
                said(text, delivery, modelSpeed(rate))
            } catch (e: Throwable) {
                null
            }
            if (gen != generation) return@execute
            if (audio == null) {
                main.post { if (gen == generation) listener?.onError(id) }
            } else {
                playThread.execute { play(gen, id, silence(delivery.before), audio) }
            }
        }
    }

    private fun silence(milliseconds: Int) = FloatArray(Bgmtts.SAMPLE_RATE / 1000 * milliseconds.coerceIn(0, 5000))

    /** The sound of [text] and the silence after it; text with nothing to say is only a pause. Null when the voice is not there. */
    private fun said(text: String, delivery: Delivery, speed: Float): FloatArray? {
        val engine = tts ?: return null
        val after = silence(delivery.after)
        if (text.none { it.isLetterOrDigit() }) return after
        val manner = Bgmtts.Style(
            intonation = style.intonation * delivery.intonation,
            pitch = style.pitch + delivery.pitch,
            energy = style.energy * delivery.energy,
            pauses = style.pauses,
        )
        val voiceSound = engine.synthesize(text, voice, (speed * delivery.rate * tempo).coerceIn(0.5f, MODEL_MAX_SPEED), manner)
        return if (after.isEmpty()) voiceSound else voiceSound + after
    }

    private fun play(gen: Int, id: Int, before: FloatArray, audio: FloatArray) {
        if (gen != generation) return
        try {
            val out = track ?: createTrack().also { track = it }
            // Lowering the pitch in the player lowers the whole sound, resonances and all: the voice turns darker, not just lower.
            out.playbackParams = PlaybackParams().setPitch(Math.pow(2.0, -depth.coerceIn(0f, 6f) / 12.0).toFloat()).setSpeed(playerSpeed(rate))
            out.setVolume(volume)
            out.play()
            // The pause before a sentence belongs to it, but the reader's eye moves on only when the voice does.
            var at = 0
            while (at < before.size && gen == generation) {
                val written = out.write(before, at, minOf(CHUNK, before.size - at), AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                at += written
            }
            main.post { if (gen == generation) listener?.onStart(id) }
            at = 0
            while (at < audio.size && gen == generation) {
                val written = out.write(audio, at, minOf(CHUNK, audio.size - at), AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                at += written
            }
            if (gen == generation) main.post { if (gen == generation) listener?.onDone(id) }
        } catch (e: Throwable) {
            main.post { if (gen == generation) listener?.onError(id) }
        }
    }

    private fun createTrack(): AudioTrack {
        val format = AudioFormat.Builder()
            .setSampleRate(Bgmtts.SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBytes = AudioTrack.getMinBufferSize(Bgmtts.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBytes, Bgmtts.SAMPLE_RATE)) // at least a quarter of a second
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    /** Drops everything queued and silences the player at once. */
    private fun interrupt() {
        generation++
        try {
            track?.let {
                it.pause()
                it.flush()
            }
        } catch (e: IllegalStateException) {
            // The track was already released.
        }
    }

    override fun stop() = interrupt()

    override fun setRate(rate: Float) {
        this.rate = rate
    }

    override fun setVoice(id: String) {
        voice = if (id == MAN) Bgmtts.Voice.MAN else Bgmtts.Voice.WOMAN
    }

    override fun setStyle(style: SpeechStyle) {
        this.style = Bgmtts.Style(intonation = style.intonation, pitch = style.pitch, energy = style.energy, pauses = style.pauses)
        depth = style.depth
        tempo = style.tempo
    }

    @Volatile
    private var depth = 0f

    @Volatile
    private var tempo = 1f

    @Volatile
    private var musicTerms = true

    /** Whether note and chord names and ratios are read the way musicians say them. */
    fun setMusicTerms(on: Boolean) {
        musicTerms = on
        tts?.musicTerms = on
    }

    @Volatile
    private var volume = 1f

    override fun setVolume(volume: Float) {
        this.volume = volume
        try {
            track?.setVolume(volume)
        } catch (e: IllegalStateException) {
            // The track was already released.
        }
    }

    /**
     * The sound of [text] with the current voice and style, for saving to a file; null if it cannot be made.
     * Waits for its turn after whatever is being prepared for reading aloud.
     */
    fun render(text: String, delivery: Delivery = Delivery.PLAIN): FloatArray? {
        if (released) return null
        ensureLoaded()
        return try {
            synthThread.submit<FloatArray?> { said(text, delivery, rate.coerceAtMost(MODEL_MAX_SPEED))?.let { silence(delivery.before) + it } }.get()
        } catch (e: Exception) {
            null
        }
    }

    override fun release() {
        released = true
        listener = null
        interrupt()
        playThread.execute {
            track?.release()
            track = null
        }
        synthThread.execute {
            tts?.close()
            tts = null
        }
        playThread.shutdown()
        synthThread.shutdown()
    }

    companion object {
        const val WOMAN = "woman"
        const val MAN = "man"
        private const val CHUNK = 2400 // 0.1 s, so a stop is noticed quickly
        private const val MODEL_MAX_SPEED = 1.2f

        fun modelSpeed(rate: Float): Float = if (rate > MODEL_MAX_SPEED) 1f else rate
        fun playerSpeed(rate: Float): Float = if (rate > MODEL_MAX_SPEED) rate else 1f
    }
}
