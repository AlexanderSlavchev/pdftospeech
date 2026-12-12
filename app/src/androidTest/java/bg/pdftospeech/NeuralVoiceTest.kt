package bg.pdftospeech

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import bg.pdftospeech.bgmtts.Bgmtts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.text.Normalizer

/**
 * Runs the neural voice on a real Android runtime, whose regular-expression engine differs from
 * the desktop JVM the unit tests use.
 */
@RunWith(AndroidJUnit4::class)
class NeuralVoiceTest {

    private fun load(): Bgmtts {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        fun asset(name: String) = assets.open("bgmtts/$name").use { it.readBytes() }
        return Bgmtts(asset("text.int8.onnx"), asset("decoder.int8.onnx"), asset("stress_small.onnx"), threads = 1)
    }

    @Test
    fun readsAndSpeaksOnAndroid() {
        load().use { tts ->
            fun plain(text: String) = tts.stressText(text).replace("̀", "")
            assertEquals("петнайсти март две хиляди двайсет и седма година", plain("15 март 2027 г."))
            assertEquals("четиринайсет лева и осемдесет стотинки", plain("14,80 лв."))
            assertEquals("осемнайсет часа и трийсет минути", plain("18:30 ч."))
            assertEquals("Влакът вървеше със сто и двайсет километра в час.", plain("Влакът вървеше със 120 км/ч."))
            assertEquals("през деветнайсти век, тоест отдавна", plain("през XIX век, т.е. отдавна"))
            assertEquals("професор Иванов живее на улица Шипка номер шест", plain("проф. Иванов живее на ул. Шипка №6"))

            // The model card's own example, with every stress its reference implementation chose.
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
            assertEquals(nfd(expected), nfd(tts.stressText(text)))
            step("mixed example matches")

            val audio = tts.synthesize("Добър ден! Това е проба на гласа.", Bgmtts.Voice.WOMAN)
            val seconds = audio.size / Bgmtts.SAMPLE_RATE.toDouble()
            assertTrue("duration $seconds", seconds in 2.0..8.0)
            assertTrue("silent", audio.maxOf { kotlin.math.abs(it) } > 0.1f)
            step("synthesized $seconds s")
            for (odd in listOf("?", "café déjà vu", "Ctrl+C и 2+2=4", "ЫЭЁ", "😀 ok", "0888 123 456")) {
                tts.synthesize(odd, Bgmtts.Voice.MAN)
                step("odd input ok: $odd")
            }
        }
    }

    @Test
    fun readsSoundTermsAndEnglishOnAndroid() {
        load().use { tts ->
            fun plain(text: String) = Normalizer.normalize(nfd(tts.stressText(text)).replace("\u0300", ""), Normalizer.Form.NFC)
            assertEquals(
                "Записът е на четирсет и четири и сто килохерца и двайсет и четири бита, с минус шест децибела.",
                plain("Записът е на 44.1 kHz и 24-bit, с -6 dB."),
            )
            assertEquals("Акордът до диез минор седем в четири четвърти.", plain("Акордът C#m7 в 4/4."))
            tts.musicTerms = false
            assertEquals("C диез е език.", plain("C# е език."))
            tts.musicTerms = true
            assertEquals("тр+ешоулд", Bgmtts.latinReading("threshold"))
            step("terms read")
            // English words, one of them with the stress moved by the reader (as the app hands it over).
            val audio = tts.synthesize("Sidechain compressor и трешо\u0300улд.", Bgmtts.Voice.WOMAN)
            val seconds = audio.size / Bgmtts.SAMPLE_RATE.toDouble()
            assertTrue("duration $seconds", seconds in 1.5..7.0)
            assertTrue("silent", audio.maxOf { kotlin.math.abs(it) } > 0.1f)
            step("english synthesized $seconds s")
        }
    }

    private fun step(message: String) {
        Log.i("NeuralVoiceTest", message)
    }

    private fun nfd(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD)
}
