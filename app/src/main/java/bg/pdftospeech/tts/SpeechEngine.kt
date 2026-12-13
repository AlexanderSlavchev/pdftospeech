package bg.pdftospeech.tts

import bg.pdftospeech.text.Delivery
import kotlinx.coroutines.flow.StateFlow

enum class EngineStatus { INITIALIZING, READY, NO_BULGARIAN_VOICE, FAILED }

data class VoiceOption(val id: String, val label: String)

/**
 * How the text is performed; 1 (0 for [pitch]) is the voice's own way of reading.
 *
 * @param intonation how far the melody rises and falls
 * @param pauses length of the pauses at punctuation and between sentences
 * @param depth see the property
 * @param tempo see the property
 * @param energy how strongly loud and quiet places differ
 * @param pitch the whole voice lower or higher, in semitones
 */
data class SpeechStyle(
    val intonation: Float = 1f,
    val pauses: Float = 1f,
    val energy: Float = 1f,
    val pitch: Float = 0f,
    /** How much darker the voice itself is made, in semitones: the whole sound is lowered, as if a larger person spoke. */
    val depth: Float = 0f,
    /** The style's own tempo, next to the speed the reader chose: below 1 slower. */
    val tempo: Float = 1f,
)

interface SpeechListener {
    fun onStart(id: Int)
    fun onDone(id: Int)
    fun onError(id: Int)
}

/**
 * A text-to-speech backend. The reader queues sentences one ahead so playback is
 * gapless; other backends (cloud or on-device neural models) can implement this
 * same interface later.
 */
interface SpeechEngine {
    val status: StateFlow<EngineStatus>
    val voices: StateFlow<List<VoiceOption>>
    var listener: SpeechListener?

    /** Queues [text], said in the way [delivery] asks; with [flush] everything already queued or speaking is dropped first. */
    fun enqueue(id: Int, text: String, flush: Boolean, delivery: Delivery = Delivery.PLAIN)
    fun stop()
    fun setRate(rate: Float)
    fun setVoice(id: String)

    /** Engines apply what they can of the style; the phone's own voices only know pitch. */
    fun setStyle(style: SpeechStyle)

    /** Loudness from 0 to 1, used to let reading fade away when the sleep timer runs out. */
    fun setVolume(volume: Float)
    fun release()
}
