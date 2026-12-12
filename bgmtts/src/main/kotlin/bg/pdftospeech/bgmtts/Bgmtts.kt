package bg.pdftospeech.bgmtts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import bg.pdftospeech.bgmtts.PyRe.re
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Bulgarian text-to-speech with the bgmtts model (https://huggingface.co/monydochev/bgmtts, MIT):
 * text -> stress marks -> IPA -> two small ONNX graphs -> 24 kHz audio. Runs on the CPU.
 */
class Bgmtts(textModel: ByteArray, decoderModel: ByteArray, stressModel: ByteArray, threads: Int = 0) : AutoCloseable {

    enum class Voice(internal val index: Long) { WOMAN(0), MAN(1) }

    /**
     * How the text is performed; every value is 1 (or 0 for [pitch]) for the model's own reading.
     *
     * @param intonation how far the melody of a sentence rises and falls: below 1 flatter, above 1 livelier
     * @param pitch the whole voice lower or higher, in semitones
     * @param energy how strongly loud and quiet places differ
     * @param pauses length of the pauses at punctuation and between sentences
     */
    data class Style(val intonation: Float = 1f, val pitch: Float = 0f, val energy: Float = 1f, val pauses: Float = 1f)

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply { if (threads > 0) setIntraOpNumThreads(threads) }
    private val text: OrtSession = env.createSession(textModel, options)
    private val patchedDecoder: ByteArray? = try {
        DecoderPatch.apply(decoderModel)
    } catch (e: RuntimeException) {
        null
    }

    /** False when the decoder could not be prepared for [Style]: intonation, pitch and energy then have no effect. */
    val melodyControl: Boolean
    private val decoder: OrtSession

    init {
        var session: OrtSession? = null
        if (patchedDecoder != null) {
            session = try {
                env.createSession(patchedDecoder, options)
            } catch (e: Exception) {
                null
            }
        }
        melodyControl = session != null
        decoder = session ?: env.createSession(decoderModel, options)
    }
    private val stress: OrtSession = env.createSession(stressModel, options)

    private val data = BgData.shared
    private val normalizer = Normalizer(data)
    private val frontend = TextFrontend(data, normalizer)
    private val tagger = StressTagger(data, frontend, ::predictStress)
    private val space: Int = data.symbols.getValue(' ')
    private val punct: Set<Int> = ".,!?;:—…\"'«»“”–()".mapNotNull { data.symbols[it] }.toSet()

    /** Read note and chord names (C#, Am7) and ratios (4:1) the way musicians say them; on unless turned off. */
    var musicTerms: Boolean
        get() = normalizer.musicTerms
        set(value) {
            normalizer.musicTerms = value
        }

    /** The text as it will be read: numbers and abbreviations written out, a grave accent after each stressed vowel. */
    @Synchronized
    fun stressText(text: String): String = tagger.stressText(text)

    /** Mono float audio at [SAMPLE_RATE]. [speed] 1.0 is normal; the model sounds best between 0.7 and 1.2. */
    @Synchronized
    fun synthesize(input: String, voice: Voice, speed: Float = 1f, style: Style = Style()): FloatArray {
        require(speed.isFinite() && speed > 0f) { "speed must be a positive number" }
        if (input.isBlank()) return FloatArray(0)
        val spoken = normalizer.aloneText(input) ?: input
        val stressed = tagger.stressText(spoken.trim())
        val chunks = sentences(stressed).map { sentence(it, speed, voice, style) }
        val out = FloatArray(chunks.sumOf { it.size })
        var at = 0
        for (c in chunks) {
            c.copyInto(out, at)
            at += c.size
        }
        return out
    }

    private fun predictStress(f: StressFeatures): IntArray {
        val words = f.chars.size
        val vowels = f.vpos[0].size
        val tokens = f.ids.size.toLong()
        val tensors = mapOf(
            "ids" to OnnxTensor.createTensor(env, LongBuffer.wrap(f.ids), longArrayOf(1, tokens)),
            "att" to OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(f.ids.size) { 1 }), longArrayOf(1, tokens)),
            "tok_word" to OnnxTensor.createTensor(env, LongBuffer.wrap(f.tokWord), longArrayOf(1, tokens)),
            "chars" to OnnxTensor.createTensor(env, f.chars),
            "vpos" to OnnxTensor.createTensor(env, f.vpos),
            "vmask" to OnnxTensor.createTensor(env, f.vmask),
            "cap" to OnnxTensor.createTensor(env, FloatBuffer.wrap(f.cap), longArrayOf(words.toLong())),
        )
        try {
            stress.run(tensors, setOf("logits")).use { result ->
                val logits = (result[0] as OnnxTensor).floatBuffer
                return IntArray(words) { w ->
                    var best = 0
                    for (v in 1 until vowels) if (logits.get(w * vowels + v) > logits.get(w * vowels + best)) best = v
                    best
                }
            }
        } finally {
            tensors.values.forEach { it.close() }
        }
    }

    private val sentenceRe = re("[^.!?…]+[.!?…]*[\"»“”]?\\s*")

    /** Splits into sentences, joining very short ones to the next. */
    private fun sentences(text: String): List<String> {
        val out = ArrayList<String>()
        var cur = ""
        for (m in sentenceRe.findAll(PyRe.collapseWhitespace(text))) {
            cur = "$cur ${m.value}".trim { PyRe.isSpace(it) }
            if (cur.length >= 20) {
                out.add(cur)
                cur = ""
            }
        }
        if (cur.isNotEmpty()) out.add(cur)
        return out
    }

    /** Frames (25 ms each) per token from the predicted durations. */
    private fun frames(ids: LongArray, dur: FloatBuffer, speed: Float, pauses: Float): IntArray {
        val n = ids.size
        val d = IntArray(n)
        var sum = 0.0
        var prev = 0.0
        for (i in 0 until n) {
            // A pause inside a sentence is the time the model gives to a punctuation mark and the space after it.
            val id = ids[i].toInt()
            val pause = id in punct || (id == space && i > 0 && ids[i - 1].toInt() in punct)
            sum += dur.get(i).toDouble() / speed * (if (pause) pauses else 1f)
            val cum = Math.rint(sum) // cumulative rounding keeps the exact tempo
            d[i] = max(1.0, cum - prev).toInt()
            prev = cum
        }
        d[0] = min(d[0], 4) // the model starts with ~30 frames of silence that are cut anyway
        for (i in 1 until n) { // a space between two words, not next to punctuation: at most one frame
            if (ids[i].toInt() == space && ids[i - 1].toInt() !in punct && (i + 1 >= n || ids[i + 1].toInt() !in punct)) {
                d[i] = min(d[i], WORD_GAP)
            }
        }
        return d
    }

    private fun sentence(s: String, speed: Float, voice: Voice, style: Style): FloatArray {
        val ipa = frontend.textToIpa(s).replace('-', ' ')
        val ids = LongArray(ipa.length + 1)
        var count = 1
        for (c in ipa) data.symbols[c]?.let { ids[count++] = it.toLong() }
        if (count == 1) return FloatArray(0)
        val tokens = ids.copyOf(count)
        val voiceTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(voice.index)), longArrayOf(1))
        val tokenTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(tokens), longArrayOf(1, count.toLong()))
        try {
            text.run(mapOf("tokens" to tokenTensor, "voice" to voiceTensor), setOf("dur", "h", "t_en")).use { encoded ->
                val dur = (encoded.get("dur").get() as OnnxTensor).floatBuffer
                val d = frames(tokens, dur, speed, style.pauses.coerceIn(0.3f, 3f))
                val total = d.sum()
                val alignment = FloatBuffer.allocate(count * total)
                var frame = 0
                for (i in 0 until count) {
                    repeat(d[i]) {
                        alignment.put(i * total + frame, 1f)
                        frame++
                    }
                }
                OnnxTensor.createTensor(env, alignment, longArrayOf(1, count.toLong(), total.toLong())).use { aln ->
                    val inputs = hashMapOf(
                        "h" to encoded.get("h").get() as OnnxTensor,
                        "t_en" to encoded.get("t_en").get() as OnnxTensor,
                        "aln" to aln,
                        "voice" to voiceTensor,
                    )
                    val extra = ArrayList<OnnxTensor>()
                    if (melodyControl) {
                        fun one(name: String, value: Float) {
                            val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(value)), longArrayOf(1))
                            extra.add(tensor)
                            inputs[name] = tensor
                        }
                        one(DecoderPatch.RANGE, style.intonation.coerceIn(0f, 2.5f))
                        one(DecoderPatch.SHIFT, style.pitch.coerceIn(-6f, 6f) * SEMITONE)
                        one(DecoderPatch.ENERGY, style.energy.coerceIn(0f, 2.5f))
                    }
                    try {
                        decoder.run(inputs, setOf("wav")).use { decoded ->
                            val buffer = (decoded[0] as OnnxTensor).floatBuffer
                            val wav = FloatArray(max(0, buffer.remaining() - 50))
                            buffer.get(wav)
                            return pauseFit(wav, s, speed / style.pauses.coerceIn(0.3f, 3f))
                        }
                    } finally {
                        extra.forEach { it.close() }
                    }
                }
            }
        } finally {
            tokenTensor.close()
            voiceTensor.close()
        }
    }

    private val trailingQuotes = re("[\"»“”'\\s]+$")

    /**
     * The model starts every sentence with silence and ends with about 0.25 s of it: trim both (keeping
     * 60 ms), then add a pause chosen by the end mark and scaled with the speed.
     */
    private fun pauseFit(w: FloatArray, s: String, speed: Float): FloatArray {
        val blocks = w.size / BLOCK
        if (blocks < 3) return w
        var peak = 0f
        for (x in w) peak = max(peak, abs(x))
        val energy = DoubleArray(blocks) { b ->
            var sum = 0.0
            for (i in b * BLOCK until (b + 1) * BLOCK) sum += w[i].toDouble() * w[i]
            sum / BLOCK
        }
        var first = -1
        var last = -1
        for (b in 0 until blocks) {
            val before = if (b > 0) energy[b - 1] else 0.0
            val after = if (b + 1 < blocks) energy[b + 1] else 0.0
            if (sqrt((before / 2 + energy[b] + after / 2) / 2) > 0.01 * peak) {
                if (first < 0) first = b
                last = b
            }
        }
        if (first < 0) return w
        if (peak > 0.95f) { // strong accents can go over full scale; turn the sentence down instead of clipping it
            val gain = 0.95f / peak
            for (i in w.indices) w[i] *= gain
        }
        val from = max(0, first * BLOCK - KEEP)
        val to = min(w.size, (last + 1) * BLOCK + KEEP)
        val mark = trailingQuotes.replace(s, "").lastOrNull()
        val pause = (END_PAUSE[mark] ?: 0.65) * SAMPLE_RATE / speed
        return w.copyOfRange(from, to).copyOf(to - from + pause.roundToInt())
    }

    override fun close() {
        text.close()
        decoder.close()
        stress.close()
        options.close()
    }

    companion object {
        const val SAMPLE_RATE = 24000

        private val english by lazy { English(BgData.shared) { Normalizer(BgData.shared).spellLatin(it) } }

        /**
         * How the voice says a word written in Latin letters: in Bulgarian letters, with '+' before the
         * stressed vowel ("threshold" -> "тр+ешоулд"). Needs no models, only the dictionaries.
         */
        fun latinReading(word: String): String = english.reading(word)
        private const val BLOCK = 240
        private const val KEEP = 1440
        private const val WORD_GAP = 1
        private const val SEMITONE = 0.057762265f // ln(2) / 12
        private val END_PAUSE = mapOf('.' to 0.65, '?' to 0.8, '!' to 0.8, '…' to 1.05)
    }
}
