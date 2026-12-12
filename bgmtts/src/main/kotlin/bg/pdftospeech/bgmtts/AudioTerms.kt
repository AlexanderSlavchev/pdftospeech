package bg.pdftospeech.bgmtts

import bg.pdftospeech.bgmtts.PyRe.re

/**
 * Writing peculiar to texts about sound and music, turned into what a person would say:
 * "44.1 kHz", "-6 dB", "24-bit", "4/4", "4:1", "F#m7", "ma non troppo".
 * It runs before the general rules, which then read the numbers and the units it leaves behind.
 */
internal object AudioTerms {

    private val ic = RegexOption.IGNORE_CASE
    private const val NUMBER = "\\d+(?:[.,]\\d+)?"

    // Units are matched whatever their capitals and brought to one spelling, which the unit table knows.
    private val UNITS: List<Pair<Regex, String>> = listOf(
        "khz|кхц" to "kHz", "mhz|мхц" to "MHz", "ghz|гхц" to "GHz", "hz|хц" to "Hz",
        "dbfs" to "dBFS", "dbtp" to "dBTP", "dbu" to "dBu", "dbv" to "dBV", "dba" to "dBA", "db|дб" to "dB",
        "lufs" to "LUFS", "bpm" to "BPM", "kbps|kbit/s|kb/s" to "kbps", "mbps|mbit/s" to "Mbps",
        "ms|мс" to "ms", "bits?" to "bit",
    ).map { (from, to) -> re("(?<![\\w.,])($NUMBER)[ \\u00a0\\-]?(?:$from)(?![\\w])", ic) to to }

    private val minus = re("(?<![\\w.,)])[-−–]\\s?(?=(?:$NUMBER|∞)\\s?(?:dB|LUFS|LU\\b|дБ|%|°))", ic)
    private val plusMinus = Regex("±\\s?")
    private val infinity = Regex("∞")

    // 44.1 kHz is said "forty-four and one hundred": the hundreds of hertz, not a decimal fraction.
    private val sampleRate = re("(?<![\\w.,])(44|88|176|352)[.,]([1248])(?=\\s?kHz)(?![.,]?\\d)", ic)
    private val sampleRateBare = re("(?<![\\w.,/])(44[.,]1|88[.,]2|176[.,]4)(?![\\w]|[.,]\\d)")
    private val lowRate = re("(?<![\\w.,])(11)[.,]025|(?<![\\w.,])(22)[.,]05(?=\\s?kHz)", ic)

    private val fraction = re("(?<![\\w/.,])(\\d{1,2})/(2|4|8|16|32|64)(?![\\w/]|[.,]\\d)")
    private val ratio = re("(?<![\\w.,:])($NUMBER|∞)\\s?:\\s?1(?![\\w:]|[.,]\\d)")
    private val surround = re("(?<![\\w.,])([2579])\\.([0124])(?:\\.([246]))?(?=\\s?(?:surround|съраунд|звук|канал|mix|микс|систем|system|atmos|dolby|dts|формат))", ic)
    private val perOctave = re("(?<=dB)\\s?/\\s?(?:oct(?:ave)?|окт)\\.?(?![\\w])", ic)

    private const val ACC = "[#♯b♭]"
    private val chord = re(
        "(?<![\\w#♯♭+\\-])([A-H])($ACC)?(maj|min|dim|aug|sus|add|m|M)?(\\d{1,2})?(?:(sus|add)(\\d{1,2}))?(?:/([A-H])($ACC)?)?(?![\\w#♯♭+])",
    )
    private val key = re("(?<![\\w#♯♭])([A-H])($ACC)?[ \\-](major|minor|dur|moll|мажор|минор)(?![\\w])", ic)
    private val musicCue = re(
        "акорд|тоналност|мажор|минор|диез|бемол|гама|гами|нота|ноти|октав|септакорд|тризвуч|арпеж|прогреси|" +
            "chord|key of|major|minor|scale|\\b[A-H][#♯b♭]|\\b[A-H](?:maj|min|dim|aug|sus|add)|\\b[A-H]m?7?[\\s,–\\-]+[A-H]m7?\\b",
        ic,
    )
    private val latinWord = Regex("[A-Za-z]+")

    private val NOTES = mapOf('C' to "до", 'D' to "ре", 'E' to "ми", 'F' to "фа", 'G' to "сол", 'A' to "ла", 'B' to "си", 'H' to "си")
    private val DENOMINATORS = mapOf(
        "2" to ("втора" to "втори"), "4" to ("четвърт" to "четвърти"), "8" to ("осма" to "осми"),
        "16" to ("шестнайста" to "шестнайсти"), "32" to ("трийсет и втора" to "трийсет и втори"),
        "64" to ("шейсет и четвърта" to "шейсет и четвърти"),
    )

    private val PHRASES: List<Pair<Regex, String>> = listOf(
        "ma non troppo" to "ма нон тр+опо", "ma non tanto" to "ма нон т+анто", "con brio" to "кон бр+ио", "con moto" to "кон м+ото",
        "con fuoco" to "кон фу+око", "con spirito" to "кон сп+ирито", "con amore" to "кон ам+оре", "con sordino" to "кон сорд+ино",
        "senza sordino" to "с+енца сорд+ино", "a tempo" to "а т+емпо", "a cappella" to "а кап+ела", "a capella" to "а кап+ела",
        "da capo" to "да к+апо", "dal segno" to "дал с+еньо", "al fine" to "ал ф+ине", "al coda" to "ал к+ода",
        "col legno" to "кол л+еньо", "sul ponticello" to "сул понтич+ело", "sul tasto" to "сул т+асто",
        "sotto voce" to "с+ото в+оче", "mezza voce" to "м+еца в+оче", "poco a poco" to "п+око а п+око",
        "bel canto" to "бел к+анто", "basso continuo" to "б+асо кон+тинуо", "ad libitum" to "ад л+ибитум",
        "più mosso" to "пю м+осо", "piu mosso" to "пю м+осо", "meno mosso" to "м+ено м+осо", "tempo primo" to "т+емпо пр+имо",
        "tempo giusto" to "т+емпо дж+усто", "volti subito" to "в+олти с+убито", "l'istesso tempo" to "лист+есо т+емпо",
        "hi-hat" to "х+айхет", "hi-hats" to "х+айхетс", "hi-fi" to "х+айфай", "lo-fi" to "л+оуфай", "de-esser" to "ди+есър",
        "r&b" to "ар ен б+и", "r'n'b" to "ар ен б+и", "rock'n'roll" to "рокендр+ол", "drum'n'bass" to "др+ъм ен б+ейс",
        "drum and bass" to "др+ъм енд б+ейс", "pro tools" to "проут+улс", "auto-tune" to "+ототюн",
    ).map { (from, to) -> re("(?<![\\w])" + Regex.escape(from).replace(" ", "\\E\\s+\\Q") + "(?![\\w])", ic) to to }

    private fun feminine(n: String): String = Numbers.cardinal(n.toLong(), 'f')

    private fun accidental(mark: String?): String = when (mark) {
        null, "" -> ""
        "#", "♯" -> " диез"
        else -> " бемол"
    }

    private fun quality(q: String?): String = when (q) {
        null, "" -> ""
        "m", "min" -> " минор"
        "maj", "M" -> " мажор"
        "dim" -> " умален"
        "aug" -> " увеличен"
        "sus" -> " сус"
        else -> " ад"
    }

    /** [music] also reads what is only certainly music in a text about music: note and chord names, "4:1". */
    fun expand(input: String, music: Boolean): String {
        var text = input
        for ((pattern, said) in PHRASES) text = pattern.replace(text) { said }
        if (music) text = chords(text)
        text = minus.replace(text) { "минус " }
        text = plusMinus.replace(text) { "плюс-минус " }
        for ((pattern, unit) in UNITS) text = pattern.replace(text) { m -> m.groupValues[1] + " " + unit }
        text = perOctave.replace(text) { " на октава" }
        text = lowRate.replace(text) { m ->
            if (m.groupValues[1].isNotEmpty()) "11 цяло нула 25" else "22 цяло нула 5"
        }
        text = sampleRate.replace(text) { m -> m.groupValues[1] + " и " + m.groupValues[2] + "00" }
        if (music) text = sampleRateBare.replace(text) { m -> m.value.substring(0, m.value.length - 2) + " и " + m.value.last() + "00" }
        text = surround.replace(text) { m ->
            m.groupValues[1] + " точка " + m.groupValues[2] + (if (m.groupValues[3].isNotEmpty()) " точка " + m.groupValues[3] else "")
        }
        if (music) {
            text = ratio.replace(text) { m -> (if (m.groupValues[1] == "∞") "безкрайност" else m.groupValues[1]) + " към 1" }
        }
        text = fraction.replace(text) { m ->
            val n = m.groupValues[1]
            val (one, many) = DENOMINATORS.getValue(m.groupValues[2])
            if (n.toInt() == 0 || n.toInt() > 32) m.value else feminine(n) + " " + (if (n.toInt() == 1) one else many)
        }
        return infinity.replace(text) { " безкрайност " }
    }

    private fun chords(input: String): String {
        var text = key.replace(input) { m ->
            val kind = m.groupValues[3].lowercase()
            NOTES.getValue(m.groupValues[1][0].uppercaseChar()) + accidental(m.groupValues[2]) +
                (if (kind == "major" || kind == "dur" || kind == "мажор") " мажор" else " минор")
        }
        val cued = musicCue.containsMatchIn(text)
        text = chord.replace(text) { m ->
            val g = m.groupValues
            val acc = g[2]
            val kind = g[3]
            val number = g[4]
            val plainLetter = acc.isEmpty() && kind.isEmpty() && g[5].isEmpty()
            // A bare letter is no chord; a letter with a number (G7, A4) or "Am" is one only where music is spoken of.
            val bass = g[7].isNotEmpty()
            if (plainLetter && number.isEmpty() && !(bass && cued)) return@replace m.value
            if (plainLetter && number.isNotEmpty() && (!cued || number !in setOf("5", "6", "7", "9", "11", "13"))) return@replace m.value
            if (kind == "M" && number.isEmpty()) return@replace m.value
            if (acc.isEmpty() && (kind == "m" || kind == "add" || kind == "dim" || kind == "sus" || kind == "aug" || kind == "min" || kind == "maj") && !cued) {
                val before = text.substring(0, m.range.first).trimEnd().takeLastWhile { it.isLetter() }
                val after = text.substring(m.range.last + 1).trimStart().takeWhile { it.isLetter() }
                if (latinWord.matches(before) || latinWord.matches(after)) return@replace m.value
            }
            if (g[1] == "H" && acc.isEmpty() && kind.isEmpty()) return@replace m.value
            val out = StringBuilder(NOTES.getValue(g[1][0])).append(accidental(acc)).append(quality(kind))
            if (number.isNotEmpty()) out.append(' ').append(number)
            if (g[5].isNotEmpty()) out.append(quality(g[5])).append(' ').append(g[6])
            if (g[7].isNotEmpty()) out.append(" с бас ").append(NOTES.getValue(g[7][0])).append(accidental(g[8]))
            out.toString()
        }
        return text
    }
}
