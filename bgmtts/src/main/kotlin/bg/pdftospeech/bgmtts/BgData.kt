package bg.pdftospeech.bgmtts

import java.text.Normalizer
import java.util.zip.GZIPInputStream

/** The lookup tables shipped with the bgmtts model (see resources/bgmtts/LICENSE). */
internal class BgData {
    /** WordPiece vocabulary of the stress model: token -> id. */
    val vocab: Map<String, Int>

    /** Whole words of the vocabulary, used to recognise real Bulgarian words. */
    val knownWords: Set<String>
    val acronymsBg: Map<String, String> = acronymTable("acronyms_bg.tsv")
    val acronymsLatin: Map<String, String> = acronymTable("acronyms_latin.tsv")

    /** English word -> Bulgarian spelling of how it sounds. */
    val enBg: Map<String, String>

    /** Words the dictionary above lacks or says in a way a Bulgarian reader would not: sound and music terms, makers' names. */
    val enExtra: Map<String, String> = lines("en_extra.tsv").filter { '\t' in it && !it.startsWith("#") }.associate {
        val (word, reading) = it.split('\t')
        word to reading
    }

    /** Index of the stressed vowel for the words the normalizer itself writes. */
    val numStress: Map<String, Int>

    /** Written-out numerals -> their spoken forms. */
    val spoken: Map<String, String>

    /** Symbol -> token id of the voice model. */
    val symbols: Map<Char, Int>

    init {
        val lines = lines("vocab.txt", keepLast = true)
        val v = HashMap<String, Int>(lines.size * 2)
        lines.forEachIndexed { i, w -> v[w] = i }
        vocab = v
        knownWords = lines.asSequence()
            .filter { it.isNotEmpty() && !it.startsWith("##") }
            .map { Normalizer.normalize(it, Normalizer.Form.NFC) }
            .toHashSet()

        val en = HashMap<String, String>()
        val raw = GZIPInputStream(stream("en_bg.tsv.gz")).use { it.readBytes().toString(Charsets.UTF_8) }
        for (line in splitLines(raw)) {
            val tab = line.indexOf('\t')
            if (tab >= 0) en[line.substring(0, tab)] = line.substring(tab + 1)
        }
        enBg = en

        numStress = lines("num_stress.tsv").filter { '\t' in it }.associate {
            val (word, index) = it.split('\t')
            word to index.toInt()
        }
        spoken = lines("spoken.tsv").filter { '\t' in it }.associate {
            val (from, to) = it.split('\t')
            from to to
        }
        symbols = parseSymbols(stream("symbols.json").use { it.readBytes().toString(Charsets.UTF_8) })
    }

    private fun acronymTable(name: String): Map<String, String> {
        val table = HashMap<String, String>()
        for (line in lines(name)) {
            val r = line.split('\t')
            if (r.size > 1 && !r[0].startsWith("#")) {
                table[r[0]] = r[1].replace("ѐ", "ѐ").replace("ѝ", "ѝ")
            }
        }
        return table
    }

    /** A JSON array of one-character strings; later duplicates win, as in the reference. */
    private fun parseSymbols(json: String): Map<Char, Int> {
        val result = HashMap<Char, Int>()
        var index = 0
        var i = json.indexOf('[') + 1
        while (i < json.length) {
            if (json[i] != '"') {
                i++
                continue
            }
            val sb = StringBuilder()
            i++
            while (json[i] != '"') {
                if (json[i] == '\\') {
                    i++
                    when (json[i]) {
                        'u' -> {
                            sb.append(json.substring(i + 1, i + 5).toInt(16).toChar())
                            i += 4
                        }
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        else -> sb.append(json[i])
                    }
                } else {
                    sb.append(json[i])
                }
                i++
            }
            i++
            if (sb.length == 1) result[sb[0]] = index
            index++
        }
        return result
    }

    private fun lines(name: String, keepLast: Boolean = false): List<String> {
        val text = stream(name).use { it.readBytes().toString(Charsets.UTF_8) }
        val all = splitLines(text)
        return if (keepLast) all else all.filter { it.isNotEmpty() }
    }

    /** Python's universal-newline reading followed by `split('\n')`. */
    private fun splitLines(text: String): List<String> = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')

    companion object {
        /** The tables are large; everything that needs them shares one copy. */
        val shared: BgData by lazy { BgData() }
    }

    private fun stream(name: String) =
        BgData::class.java.getResourceAsStream("/bgmtts/$name") ?: error("Missing resource bgmtts/$name")
}
