package bg.pdftospeech.bgmtts

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioTermsTest {
    private val data = BgData.shared
    private val normalizer = Normalizer(data)
    private val frontend = TextFrontend(data, normalizer)

    /** The text as it will be said, without the stress marks. */
    private fun said(text: String, music: Boolean = true): String {
        normalizer.musicTerms = music
        val marked = java.text.Normalizer.normalize(frontend.normalizeText(text), java.text.Normalizer.Form.NFD)
        return java.text.Normalizer.normalize(marked.replace("\u0300", ""), java.text.Normalizer.Form.NFC)
    }

    @Test
    fun readsSampleRatesTheWayTheyAreSaid() {
        assertEquals("четирсет и четири и сто килохерца", said("44.1 kHz"))
        assertEquals("четирсет и четири и сто килохерца", said("44,1 кХц"))
        assertEquals("осемдесет и осем и двеста килохерца", said("88.2kHz"))
        assertEquals("четирсет и осем килохерца", said("48 kHz"))
        assertEquals("един килохерц", said("1 kHz"))
        assertEquals("две цяло и пет килохерца", said("2.5 kHz"))
        assertEquals("двайсет херца — двайсет килохерца", said("20 Hz – 20 kHz"))
        assertEquals("На четирсет и четири и сто звучи добре.", said("На 44.1 звучи добре."))
    }

    @Test
    fun readsLevelsBitsAndTimes() {
        assertEquals("минус шест децибела или плюс три децибела", said("-6 dB или +3 dB"))
        assertEquals("нула децибела фул скейл и минус четиринайсет луфс", said("0 dBFS и -14 LUFS"))
        assertEquals("двайсет и четири бита и трийсет и два бита float", said("24-bit и 32 bit float"))
        assertEquals("една милисекунда, десет милисекунди", said("1 ms, 10 ms"))
        assertEquals("двайсет и четири децибела на октава", said("24 dB/oct"))
        assertEquals("сто и двайсет удара в минута", said("120 BPM"))
        assertEquals("триста и двайсет килобита в секунда", said("320 kbps"))
    }

    @Test
    fun readsMetersAndNoteLengths() {
        assertEquals("в четири четвърти, после шест осми", said("в 4/4, после 6/8"))
        assertEquals("една шестнайста нота", said("1/16 нота"))
        // Not a meter: the general rules keep it.
        assertEquals(said("24/7", music = false), said("24/7"))
    }

    @Test
    fun readsNotesAndChordsOnlyWhenAsked() {
        assertEquals("до диез минор седем, си бемол и до мажор седем", said("C#m7, Bb и Cmaj7"))
        assertEquals("Акордите ла минор, сол седем и до с бас ми.", said("Акордите Am, G7 и C/E."))
        assertEquals("ла минор и ми бемол мажор", said("A minor и Eb major"))
        assertEquals("съотношение четири към едно", said("съотношение 4:1"))
        // Outside music the same letters mean other things.
        assertEquals("Страните от джи седем. I Am Legend.", said("Страните от G7. I Am Legend."))
        assertEquals("C диез и четири:едно", said("C# и 4:1", music = false))
    }

    @Test
    fun readsAcronymsAndItalianTerms() {
        assertEquals("уейв, флак, ем пе три и миди", said("WAV, FLAC, MP3 и MIDI"))
        assertEquals("ма нон тропо и а темпо", said("ma non troppo и a tempo"))
        assertEquals("пет точка едно surround", said("5.1 surround"))
    }

    @Test
    fun saysEnglishWordsItWasNeverTaught() {
        val english = English(data) { normalizer.spellLatin(it) }
        assertEquals("тр+ешоулд", english.reading("threshold")) // from the dictionary
        assertEquals("с+айдчейн", english.reading("Sidechain")) // my own list
        assertEquals("с+айдчейнинг", english.reading("sidechaining")) // a listed word with an ending
        assertEquals("пл+ъгинз", english.reading("plugins"))
        assertEquals("у+ейвтейбъл", english.reading("wavetable"))
        assertEquals("кр+осфейд", english.reading("crossfade")) // two listed words written together
        assertEquals("креш+ендо", english.reading("crescendo")) // Italian, as Bulgarian musicians say it
        assertEquals("зенх+айзер", english.reading("Sennheiser"))
        assertEquals("блимф+ейшън", english.reading("blimfation")) // read by its letters, the stress before -tion
    }
}
