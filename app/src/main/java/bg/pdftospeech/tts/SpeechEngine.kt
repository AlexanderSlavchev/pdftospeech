package bg.pdftospeech.tts

import kotlinx.coroutines.flow.StateFlow

enum class EngineStatus { INITIALIZING, READY, NO_BULGARIAN_VOICE, FAILED }

data class VoiceOption(val id: String, val label: String)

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

    /** Queues [text]; with [flush] everything already queued or speaking is dropped first. */
    fun enqueue(id: Int, text: String, flush: Boolean)
    fun stop()
    fun setRate(rate: Float)
    fun setVoice(id: String)
    fun release()
}
