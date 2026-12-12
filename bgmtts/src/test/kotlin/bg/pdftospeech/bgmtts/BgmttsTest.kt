package bg.pdftospeech.bgmtts

import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.DataOutputStream
import java.io.File
import java.text.Normalizer as UnicodeNormalizer

class BgmttsTest {

    private fun plain(text: String) = tts.stressText(text).replace("̀", "")

    @Test
    fun readsNumbersDatesAndMoney() {
        assertEquals("петнайсти март две хиляди двайсет и седма година", plain("15 март 2027 г."))
        assertEquals("четиринайсет лева и осемдесет стотинки", plain("14,80 лв."))
        assertEquals("осемнайсет часа и трийсет минути", plain("18:30 ч."))
        assertEquals("един милион двеста и педесет хиляди", plain("1 250 000"))
        assertEquals("Влакът вървеше със сто и двайсет километра в час.", plain("Влакът вървеше със 120 км/ч."))
        assertEquals("В двайсет и първи век", plain("В 21-ви век"))
        assertEquals("през деветнайсти век, тоест отдавна", plain("през XIX век, т.е. отдавна"))
        assertEquals("професор Иванов живее на улица Шипка номер шест", plain("проф. Иванов живее на ул. Шипка №6"))
    }

    /** The same text and expectation as the on-device test in the app module. */
    @Test
    fun readsTheMixedExample() {
        val text = "Числата, датите и мерките стават думи: на 17.10.2026 г. в 14:30 ч. билетът поскъпна с 5% до 50 лв., " +
            "а апартаментът е 25 кв.м. Влакът вървеше със 120 км/ч. Класирах се 3-ти от 2 млн. участници. " +
            "В 21-ви век хората са доста различни. В глава IV на романа се говори за Хенри VIII, който е живял през XIX век, " +
            "т.е. доста отдавна. Имена като NVIDIA, Netflix и OpenAI се четат почти както ги казваме. НАТО и БДЖ."
        val expected = "Числа̀та, да̀тите и мѐрките ста̀ват ду̀ми: на седемна̀йсти окто̀мври две хѝляди два̀йсет и шѐста годѝна " +
            "в четирина̀йсет часа̀ и трѝйсет мину̀ти билѐтът поскъ̀пна с пет процѐнта до педесѐт лѐва, а апартамѐнтът е " +
            "два̀йсет и пет квадра̀тни мѐтра. Вла̀кът вървѐше със сто и два̀йсет киломѐтра в час. Класѝрах се трѐти от два " +
            "милио̀на уча̀стници. В два̀йсет и пъ̀рви век хо̀рата са до̀ста разлѝчни. В глава̀ четвъ̀рта на рома̀на се гово̀ри " +
            "за Хѐнри о̀сми, ко̀йто е живя̀л през деветна̀йсти век, то̀ест до̀ста отда̀вна. Имена̀ като̀ nvidia, Netflix и OpenAI " +
            "се чета̀т почтѝ ка̀кто ги ка̀зваме. на̀то и бе де жѐ."
        assertEquals(
            UnicodeNormalizer.normalize(expected, UnicodeNormalizer.Form.NFD),
            UnicodeNormalizer.normalize(tts.stressText(text), UnicodeNormalizer.Form.NFD),
        )
    }

    @Test
    fun keepsStressMarksWrittenInTheText() {
        assertEquals("Въ̀лна и вълна̀", tts.stressText("Въ́лна и вълн+а"))
    }

    /**
     * The model card publishes texts together with the reference implementation's output for them:
     * normalized, with every stress the model chose. The published output predates one normalizer
     * change ("14:30 ч." now also says "минути"), hence the small allowance.
     */
    @Test
    fun matchesTheReferenceOutputOfTheModelCard() {
        val samples = Json.parseSamples(javaClass.getResource("/samples.json")!!.readText())
        val voiceTag = Regex("\\[\\s*(мъжки|мъж|man|женски|жена|woman)\\s*\\]", RegexOption.IGNORE_CASE)
        var words = 0
        var different = 0
        for ((id, text, processed) in samples) {
            val out = StringBuilder()
            var last = 0
            for (m in voiceTag.findAll(text) + null) {
                val segment = text.substring(last, m?.range?.first ?: text.length)
                if (segment.isNotBlank()) out.append(tts.stressText(segment.trim())).append(' ')
                if (m != null) out.append(m.value).append(' ')
                last = (m?.range?.last ?: text.length - 1) + 1
            }
            val mine = canonical(out.toString())
            val expected = canonical(processed)
            // Words that are not part of the longest common subsequence of the two outputs.
            val lcs = Array(mine.size + 1) { IntArray(expected.size + 1) }
            for (i in mine.indices.reversed()) for (j in expected.indices.reversed()) {
                lcs[i][j] = if (mine[i] == expected[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
            }
            var i = 0
            var j = 0
            while (i < mine.size && j < expected.size) {
                if (mine[i] == expected[j]) {
                    i++
                    j++
                } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
                    println("[$id] extra: ${mine[i++]}")
                    different++
                } else {
                    println("[$id] missing: ${expected[j++]}")
                    different++
                }
            }
            different += (mine.size - i) + (expected.size - j)
            words += expected.size
        }
        println("reference comparison: $different of $words words differ")
        assertTrue("$different of $words words differ from the reference", different <= words / 100)
    }

    private fun canonical(s: String): List<String> =
        UnicodeNormalizer.normalize(s, UnicodeNormalizer.Form.NFD).replace("́", "̀").split(Regex("\\s+")).filter { it.isNotEmpty() }

    @Test
    fun synthesizesBothVoices() {
        val sentence = "Имало едно време един цар, който живеел в голям дворец. На 15 март 2027 г. той купил 3 коня за 1250 лв. Наистина ли?"
        val outDir = File(System.getProperty("bgmtts.out")).apply { mkdirs() }
        for (voice in Bgmtts.Voice.entries) {
            val started = System.nanoTime()
            val audio = tts.synthesize(sentence, voice)
            val took = (System.nanoTime() - started) / 1e9
            val seconds = audio.size / Bgmtts.SAMPLE_RATE.toDouble()
            val peak = audio.maxOf { kotlin.math.abs(it) }
            val rms = kotlin.math.sqrt(audio.sumOf { it.toDouble() * it } / audio.size)
            println("$voice: %.1f s of audio in %.2f s, peak %.2f, rms %.3f".format(seconds, took, peak, rms))
            writeWav(File(outDir, "${voice.name.lowercase()}.wav"), audio)
            assertTrue("duration $seconds", seconds in 7.0..25.0)
            assertTrue("peak $peak", peak > 0.1f && peak <= 1.5f)
            assertTrue("rms $rms", rms > 0.01)
        }
    }

    /** Writes the greeting of the model card so it can be compared with the published recording. */
    @Test
    fun synthesizesTheModelCardGreeting() {
        val text = "До\u0301бър ден! Това е малкият модел, който говори направо в браузъра, без сървър. Мога да говоря с женски и с мъжки глас."
        val outDir = File(System.getProperty("bgmtts.out")).apply { mkdirs() }
        writeWav(File(outDir, "hello_woman.wav"), tts.synthesize(text, Bgmtts.Voice.WOMAN))
        writeWav(File(outDir, "hello_man.wav"), tts.synthesize(text, Bgmtts.Voice.MAN))
    }

    /** Pitch (Hz) of every voiced 40 ms frame, found from the strongest repetition in the wave. */
    private fun pitches(audio: FloatArray): List<Double> {
        val rate = Bgmtts.SAMPLE_RATE
        val frame = rate / 25
        val result = ArrayList<Double>()
        var at = 0
        while (at + frame * 2 < audio.size) {
            var energy = 0.0
            for (i in 0 until frame) energy += audio[at + i].toDouble() * audio[at + i]
            if (energy / frame > 1e-4) {
                var bestLag = 0
                var best = 0.0
                for (lag in rate / 450..rate / 60) {
                    var c = 0.0
                    var e2 = 0.0
                    for (i in 0 until frame) {
                        c += audio[at + i].toDouble() * audio[at + i + lag]
                        e2 += audio[at + i + lag].toDouble() * audio[at + i + lag]
                    }
                    val normalized = c / kotlin.math.sqrt(energy * e2 + 1e-12)
                    if (normalized > best + 0.02) { // prefer the shortest period among equally good ones
                        best = normalized
                        bestLag = lag
                    }
                }
                if (best > 0.6) result.add(rate.toDouble() / bestLag)
            }
            at += frame / 2
        }
        return result
    }

    private fun median(values: List<Double>) = values.sorted()[values.size / 2]

    /** Spread of the pitch in semitones: the distance between the 10th and the 90th percentile. */
    private fun spread(values: List<Double>): Double {
        val sorted = values.sorted()
        return 12 * kotlin.math.ln(sorted[sorted.size * 9 / 10] / sorted[sorted.size / 10]) / kotlin.math.ln(2.0)
    }

    /** Difference between loud and quiet moments: standard deviation of the level (dB) of the audible 40 ms frames. */
    private fun dynamics(audio: FloatArray): Double {
        val frame = Bgmtts.SAMPLE_RATE / 25
        val levels = (0 until audio.size / frame).map { f ->
            var e = 0.0
            for (i in 0 until frame) e += audio[f * frame + i].toDouble() * audio[f * frame + i]
            10 * kotlin.math.log10(e / frame + 1e-12)
        }.filter { it > -45 }
        val mean = levels.average()
        return kotlin.math.sqrt(levels.sumOf { (it - mean) * (it - mean) } / levels.size)
    }

    @Test
    fun styleChangesMelodyPitchAndPauses() {
        assertTrue("the decoder accepts the melody controls", tts.melodyControl)
        val text = "Но един ден, точно по обяд, в двореца пристигнал непознат пътник с дълга сива брада. Никой не знаел откъде идва! Какво ли търсел тук?"
        val outDir = File(System.getProperty("bgmtts.out")).apply { mkdirs() }
        for (voice in Bgmtts.Voice.entries) {
            fun say(name: String, style: Bgmtts.Style): FloatArray =
                tts.synthesize(text, voice, 1f, style).also { writeWav(File(outDir, "style_${voice.name.lowercase()}_$name.wav"), it) }
            val normal = say("normal", Bgmtts.Style())
            val flat = say("flat", Bgmtts.Style(intonation = 0.5f))
            val lively = say("lively", Bgmtts.Style(intonation = 1.5f))
            val high = say("high", Bgmtts.Style(pitch = 2f))
            val low = say("low", Bgmtts.Style(pitch = -2f))
            val strong = say("strong", Bgmtts.Style(energy = 1.5f))
            val soft = say("soft", Bgmtts.Style(energy = 0.5f))
            val slowPauses = say("pauses", Bgmtts.Style(pauses = 2f))
            val p = pitches(normal)
            println("$voice: median %.0f Hz, spread %.1f st (flat %.1f, lively %.1f); +2 st -> %.0f Hz, -2 st -> %.0f Hz".format(
                median(p), spread(p), spread(pitches(flat)), spread(pitches(lively)), median(pitches(high)), median(pitches(low))))
            println("$voice: dynamics %.1f dB (soft %.1f, strong %.1f); %.2f s, with double pauses %.2f s; peaks %.2f %.2f %.2f".format(
                dynamics(normal), dynamics(soft), dynamics(strong), normal.size / 24000.0, slowPauses.size / 24000.0,
                lively.maxOf { kotlin.math.abs(it) }, strong.maxOf { kotlin.math.abs(it) }, high.maxOf { kotlin.math.abs(it) }))
            assertTrue("flatter", spread(pitches(flat)) < spread(p) * 0.8)
            assertTrue("livelier", spread(pitches(lively)) > spread(p) * 1.2)
            assertEquals("two semitones up", 2.0, 12 * kotlin.math.ln(median(pitches(high)) / median(p)) / kotlin.math.ln(2.0), 0.7)
            assertEquals("two semitones down", -2.0, 12 * kotlin.math.ln(median(pitches(low)) / median(p)) / kotlin.math.ln(2.0), 0.7)
            assertTrue("longer pauses", slowPauses.size > normal.size + Bgmtts.SAMPLE_RATE)
            // The words themselves keep their tempo: only pauses were added.
            assertEquals(normal.size.toDouble(), flat.size.toDouble(), Bgmtts.SAMPLE_RATE * 0.3)
        }
    }

    @Test
    fun survivesOddInput() {
        for (text in listOf("?", "...", "т", "café déjà vu", "Ctrl+C и 2+2=4", "ЫЭЁ ыэё", "😀 ok", "a", "1234567890123456789012345", "—", "  ")) {
            tts.synthesize(text, Bgmtts.Voice.WOMAN)
        }
    }

    private fun writeWav(file: File, audio: FloatArray) {
        DataOutputStream(file.outputStream().buffered()).use { out ->
            fun le32(v: Int) = out.writeInt(Integer.reverseBytes(v))
            fun le16(v: Int) = out.writeShort(java.lang.Short.reverseBytes(v.toShort()).toInt())
            out.writeBytes("RIFF"); le32(36 + audio.size * 2); out.writeBytes("WAVEfmt "); le32(16); le16(1); le16(1)
            le32(Bgmtts.SAMPLE_RATE); le32(Bgmtts.SAMPLE_RATE * 2); le16(2); le16(16); out.writeBytes("data"); le32(audio.size * 2)
            for (x in audio) le16((x.coerceIn(-1f, 1f) * 32767).toInt())
        }
    }

    companion object {
        private lateinit var tts: Bgmtts

        @BeforeClass
        @JvmStatic
        fun load() {
            val dir = File(System.getProperty("bgmtts.models"))
            tts = Bgmtts(
                File(dir, "text.int8.onnx").readBytes(),
                File(dir, "decoder.int8.onnx").readBytes(),
                File(dir, "stress_small.onnx").readBytes(),
            )
        }

        @AfterClass
        @JvmStatic
        fun close() = tts.close()
    }
}

/** Just enough JSON reading for samples.json: a list of objects with string fields. */
internal object Json {
    fun parseSamples(json: String): List<Triple<String, String, String>> {
        val result = ArrayList<Triple<String, String, String>>()
        var id = ""
        var text = ""
        var i = 0
        fun readString(): String {
            val sb = StringBuilder()
            i++ // opening quote
            while (json[i] != '"') {
                if (json[i] == '\\') {
                    i++
                    when (json[i]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'u' -> {
                            sb.append(json.substring(i + 1, i + 5).toInt(16).toChar())
                            i += 4
                        }
                        else -> sb.append(json[i])
                    }
                } else {
                    sb.append(json[i])
                }
                i++
            }
            i++
            return sb.toString()
        }
        while (i < json.length) {
            if (json[i] != '"') {
                i++
                continue
            }
            val key = readString()
            while (json[i].isWhitespace()) i++
            if (json[i] != ':') continue
            i++
            while (json[i].isWhitespace()) i++
            if (json[i] != '"') continue
            val value = readString()
            when (key) {
                "id" -> id = value
                "text" -> text = value
                "processed" -> result.add(Triple(id, text, value))
            }
        }
        return result
    }
}
