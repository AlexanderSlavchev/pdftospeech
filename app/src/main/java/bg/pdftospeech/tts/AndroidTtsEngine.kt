package bg.pdftospeech.tts

import bg.pdftospeech.text.Delivery
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/** Speaks with whatever TTS engine is installed on the phone, using its Bulgarian voice. */
class AndroidTtsEngine(context: Context, private val preferredVoice: String?) : SpeechEngine {
    private val main = Handler(Looper.getMainLooper())
    private val _status = MutableStateFlow(EngineStatus.INITIALIZING)
    private val _voices = MutableStateFlow<List<VoiceOption>>(emptyList())
    override val status: StateFlow<EngineStatus> = _status
    override val voices: StateFlow<List<VoiceOption>> = _voices
    override var listener: SpeechListener? = null

    @Volatile
    private var volume = 1f

    /** Bumped on every flush/stop so callbacks from dropped utterances are ignored. */
    @Volatile
    private var generation = 0
    private var rate = 1.0f
    private var pitch = 1.0f
    private var tempo = 1f
    private var released = false

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { result ->
        main.post { onInit(result) }
    }

    private fun onInit(result: Int) {
        if (released) return
        if (result != TextToSpeech.SUCCESS) {
            _status.value = EngineStatus.FAILED
            return
        }
        val language = tts.setLanguage(BULGARIAN)
        if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
            _status.value = EngineStatus.NO_BULGARIAN_VOICE
            return
        }
        val bulgarian = bulgarianVoices()
        _voices.value = if (bulgarian.isEmpty()) {
            listOf(VoiceOption(DEFAULT_VOICE, "Системен глас"))
        } else {
            bulgarian.mapIndexed { index, voice ->
                val kind = if (voice.isNetworkConnectionRequired) "онлайн" else "офлайн"
                VoiceOption(voice.name, "Системен глас ${index + 1} ($kind)")
            }
        }
        bulgarian.firstOrNull { it.name == preferredVoice }?.let { tts.voice = it }
        tts.setSpeechRate(rate)
        tts.setPitch(pitch)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = dispatch(utteranceId) { onStart(it) }
            override fun onDone(utteranceId: String) = dispatch(utteranceId) { onDone(it) }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) = dispatch(utteranceId) { onError(it) }
            override fun onError(utteranceId: String, errorCode: Int) = dispatch(utteranceId) { onError(it) }
        })
        _status.value = EngineStatus.READY
    }

    private fun bulgarianVoices(): List<Voice> = try {
        tts.voices.orEmpty()
            .filter { it.locale.language == "bg" && !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
            .sortedWith(compareBy<Voice> { it.isNetworkConnectionRequired }.thenByDescending { it.quality }.thenBy { it.name })
    } catch (e: Exception) {
        emptyList()
    }

    private fun dispatch(utteranceId: String, call: SpeechListener.(Int) -> Unit) {
        val parts = utteranceId.split(':')
        val utteranceGeneration = parts.getOrNull(0)?.toIntOrNull() ?: return
        val id = parts.getOrNull(1)?.toIntOrNull() ?: return
        main.post {
            if (utteranceGeneration == generation) listener?.call(id)
        }
    }

    override fun enqueue(id: Int, text: String, flush: Boolean, delivery: Delivery) {
        if (_status.value != EngineStatus.READY) return
        if (flush) generation++
        var mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        val params = if (volume < 1f) Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume) } else null
        val result = if (text.none { it.isLetterOrDigit() }) {
            // Nothing to say: only the pause, under the sentence's own name so that reading moves on after it.
            tts.playSilentUtterance(maxOf(200, delivery.before + delivery.after).toLong(), mode, "$generation:$id")
        } else {
            if (delivery.before > 0) {
                tts.playSilentUtterance(delivery.before.toLong(), mode, "$generation:before")
                mode = TextToSpeech.QUEUE_ADD
            }
            // The system engine takes tempo and pitch as they are at the moment a sentence is handed to it.
            tts.setSpeechRate(rate * tempo * delivery.rate)
            tts.setPitch(pitch * Math.pow(2.0, delivery.pitch / 12.0).toFloat())
            val spoken = tts.speak(text, mode, params, "$generation:$id")
            if (delivery.after > 0) tts.playSilentUtterance(delivery.after.toLong(), TextToSpeech.QUEUE_ADD, "$generation:after")
            spoken
        }
        if (result != TextToSpeech.SUCCESS) {
            val failedGeneration = generation
            main.post { if (failedGeneration == generation) listener?.onError(id) }
        }
    }

    override fun stop() {
        generation++
        if (_status.value == EngineStatus.READY) tts.stop()
    }

    override fun setRate(rate: Float) {
        this.rate = rate
        if (_status.value == EngineStatus.READY) tts.setSpeechRate(rate * tempo)
    }

    override fun setStyle(style: SpeechStyle) {
        pitch = Math.pow(2.0, (style.pitch - style.depth) / 12.0).toFloat()
        tempo = style.tempo
        if (_status.value == EngineStatus.READY) tts.setPitch(pitch)
    }

    /** Takes effect from the next sentence handed to the system engine. */
    override fun setVolume(volume: Float) {
        this.volume = volume
    }

    override fun setVoice(id: String) {
        if (_status.value != EngineStatus.READY) return
        bulgarianVoices().firstOrNull { it.name == id }?.let { tts.voice = it }
    }

    override fun release() {
        released = true
        generation++
        listener = null
        tts.shutdown()
    }

    companion object {
        /** Stands for "whatever Bulgarian voice the system engine picks" when it lists none by name. */
        const val DEFAULT_VOICE = ""
        private val BULGARIAN: Locale = Locale.forLanguageTag("bg-BG")
    }
}
