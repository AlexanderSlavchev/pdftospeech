package bg.pdftospeech.tts

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteOrder

/**
 * Writes speech into an M4A file (AAC sound, played by every phone, computer and car radio).
 * Call [write] with pieces of mono sound, then [finish]; [cancel] instead leaves no usable file.
 */
class AacWriter(file: File, private val sampleRate: Int) {
    private val codec = MediaCodec.createEncoderByType(MIME)
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var muxing = false
    private var samples = 0L

    init {
        val format = MediaFormat.createAudioFormat(MIME, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun write(audio: FloatArray) {
        var at = 0
        while (at < audio.size) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) {
                val buffer = codec.getInputBuffer(index) ?: continue
                buffer.clear()
                val shorts = buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
                val count = minOf(shorts.remaining(), audio.size - at)
                for (i in 0 until count) shorts.put((audio[at + i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                codec.queueInputBuffer(index, 0, count * 2, samples * 1_000_000L / sampleRate, 0)
                samples += count
                at += count
            }
            drain(end = false)
        }
    }

    /** Seconds of sound written so far. */
    val seconds: Float get() = samples.toFloat() / sampleRate

    fun finish() {
        try {
            while (true) {
                val index = codec.dequeueInputBuffer(TIMEOUT_US)
                if (index >= 0) {
                    codec.queueInputBuffer(index, 0, 0, samples * 1_000_000L / sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                drain(end = false)
            }
            drain(end = true)
        } finally {
            release()
        }
    }

    fun cancel() = release()

    private fun release() {
        try {
            codec.stop()
        } catch (e: Exception) {
            // Already stopped.
        }
        codec.release()
        try {
            if (muxing) muxer.stop()
        } catch (e: Exception) {
            // Nothing was written.
        }
        muxer.release()
        muxing = false
    }

    private fun drain(end: Boolean) {
        var idle = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (end) TIMEOUT_US else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end || ++idle > 500) return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    muxing = true
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (buffer != null && info.size > 0 && muxing) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buffer, info)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    private companion object {
        const val MIME = MediaFormat.MIMETYPE_AUDIO_AAC
        const val TIMEOUT_US = 10_000L
    }
}
