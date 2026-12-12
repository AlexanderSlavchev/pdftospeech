package bg.pdftospeech.bgmtts

import bg.pdftospeech.bgmtts.PyRe.re
import java.text.Normalizer as UnicodeNormalizer

/**
 * Text -> stress-marked text or IPA symbols. A Kotlin port of the text front end of bgmtts 0.3.2 (MIT).
 */
internal class TextFrontend(private val data: BgData, private val normalizer: Normalizer) {

    private enum class Kind { BG, EN, SPACE, PUNCT }
    private class Item(val kind: Kind, val value: String)

    // 1 en_tag, 2 en_body, 3 bg, 4 en, 5 num, 6 space, 7 other
    private val tokenRe = re(
        "(\\[en\\](.*?)\\[/en\\])|([+Ѐ-ӿ][+Ѐ-ӿ\\u0300\\u0301]*)|([A-Za-zÀ-ɏ][A-Za-zÀ-ɏ\\u0300-\\u036f]*(?:['’][A-Za-z]+)*)|(\\d+)|(\\s+)|(.)",
        RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL,
    )

    private fun prepare(text: String): String {
        var t = normalizer.expand(UnicodeNormalizer.normalize(text, UnicodeNormalizer.Form.NFC))
        for ((k, v) in DECOMPOSE) t = t.replace(k, v)
        return t
    }

    private fun items(text: String, enMode: Boolean = false, out: MutableList<Item> = ArrayList()): MutableList<Item> {
        for (m in tokenRe.findAll(text)) {
            val g = m.groups
            when {
                g[1] != null && !enMode -> items(g[2]!!.value, true, out)
                enMode && (g[3] != null || g[4] != null || g[5] != null) -> out.add(Item(Kind.EN, m.value))
                g[5] != null -> items(Numbers.plainNumber(m.value), false, out)
                g[6] != null -> out.add(Item(Kind.SPACE, " "))
                g[3] != null -> out.add(Item(Kind.BG, m.value))
                g[4] != null -> out.add(Item(Kind.EN, m.value))
                else -> {
                    val ch = PUNCT_MAP[m.value] ?: m.value
                    if (ch.length == 1 && ch[0] in PUNCTUATION && ch != " ") out.add(Item(Kind.PUNCT, ch)) else out.add(Item(Kind.SPACE, " "))
                }
            }
        }
        return out
    }

    /** Splits a word from its stress mark: '+' before the vowel, or an accent after it. Null index = no valid mark. */
    private fun parseStressMarks(word: String): Pair<String, Int?> {
        val plain = StringBuilder()
        var idx: Int? = null
        var pendingPlus = false
        var vowels = 0
        var valid = true
        for (ch in word) {
            if (ch == '+') {
                if (pendingPlus) valid = false
                pendingPlus = true
            } else if (ch == ACUTE || ch == GRAVE) {
                if (plain.isEmpty() || plain.last().lowercaseChar() !in G2p.VOWEL_LETTERS || idx != null) valid = false else idx = vowels - 1
            } else {
                val isVowel = ch.lowercaseChar() in G2p.VOWEL_LETTERS
                if (pendingPlus) {
                    if (!isVowel || idx != null) valid = false else idx = vowels
                    pendingPlus = false
                }
                plain.append(ch)
                if (isVowel) vowels++
            }
        }
        if (pendingPlus) valid = false
        if (!valid) return word.replace("+", "").replace(ACUTE.toString(), "").replace(GRAVE.toString(), "") to null
        return plain.toString() to idx
    }

    private fun stripMarks(s: String) = s.replace("+", "").replace(ACUTE.toString(), "").replace(GRAVE.toString(), "")

    private fun markWord(word: String, idx: Int?): String {
        if (idx == null) return word
        var k = -1
        for ((i, ch) in word.withIndex()) {
            if (ch.lowercaseChar() in G2p.VOWEL_LETTERS) {
                k++
                if (k == idx) return word.substring(0, i + 1) + GRAVE + word.substring(i + 1)
            }
        }
        return word
    }

    /** The stress of the words the normalizer writes itself (numbers, months, units). */
    private fun fixedStress(word: String): Int? = data.numStress[foldWord(word)]

    private fun foldWord(word: String): String {
        var w = UnicodeNormalizer.normalize(word.lowercase(), UnicodeNormalizer.Form.NFD)
        w = w.replace("̀", "").replace("́", "")
        return UnicodeNormalizer.normalize(w, UnicodeNormalizer.Form.NFC)
            .replace('ѐ', 'е').replace('ѝ', 'и').replace("`", "").replace("+", "")
    }

    private fun convert(text: String, toIpa: Boolean, depth: Int): String {
        val items = items(prepare(text))
        val plan = StringBuilder()
        var k = 0
        while (k < items.size) {
            val item = items[k]
            if (item.kind == Kind.EN) {
                val words = mutableListOf(item.value)
                var j = k + 1
                while (j + 1 < items.size && items[j].kind == Kind.SPACE && items[j + 1].kind == Kind.EN) {
                    words.add(items[j + 1].value)
                    j += 2
                }
                plan.append(if (toIpa) latinToIpa(words, depth) else words.joinToString(" "))
                k = j
                continue
            }
            if (item.kind == Kind.BG) {
                var (plain, idx) = parseStressMarks(item.value)
                val word = plain.lowercase()
                val n = G2p.vowelCount(word)
                val next = items.getOrNull(k + 1)
                val next2 = items.getOrNull(k + 2)
                if (idx == null && n > 1) {
                    idx = if (toIpa) fixedStress(plain) else null
                    if (idx != null && idx !in 0 until n) idx = null
                } else if (idx == null && (word == "по" || word == "най") &&
                    next != null && next.kind == Kind.PUNCT && next.value == "-" && next2 != null && next2.kind == Kind.BG
                ) {
                    idx = 0
                }
                if (idx != null && idx !in 0 until n) idx = null
                var following: String? = null
                if (n == 0 && next != null && next.kind == Kind.SPACE && next2 != null && next2.kind == Kind.BG) {
                    following = stripMarks(next2.value)
                }
                plan.append(if (toIpa) G2p.bg(word, idx, following) else markWord(plain, idx))
            } else {
                plan.append(item.value)
            }
            k++
        }
        val joined = PyRe.collapseWhitespace(plan.toString())
        return if (toIpa) joined else UnicodeNormalizer.normalize(joined, UnicodeNormalizer.Form.NFC)
    }

    // ------------------------------------------------------------------ Latin-script words

    private val caps = Regex("[A-Z]{2,5}")
    private val camelSplit = re("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|(?<=[A-Za-z])(?=\\d)|(?<=\\d)(?=[A-Za-z])")
    private val combining = Regex("\\p{M}+")

    private fun translit(s: String): String {
        var t = combining.replace(UnicodeNormalizer.normalize(s.lowercase(), UnicodeNormalizer.Form.NFD), "")
        for ((a, b) in TRANSLIT) t = t.replace(a, b)
        // Whatever is still Latin (ß, ø, …) has no Bulgarian reading; leaving it would loop back here.
        return t.filter { it !in 'a'..'z' && it !in 'À'..'ɏ' }
    }

    private fun enWord(w: String, depth: Int = 0): String {
        val k = w.lowercase()
        data.enBg[k]?.let { return it }
        if (k.endsWith("'s")) data.enBg[k.dropLast(2)]?.let { return it + "с" }
        if (caps.matches(w)) return normalizer.spellLatin(w)
        val parts = if (depth > 0) listOf(w) else w.split(camelSplit).filter { it.isNotEmpty() }
        if (parts.size > 1) return parts.joinToString(" ") { enWord(it, 1) }
        return translit(w)
    }

    private fun latinToIpa(words: List<String>, depth: Int): String {
        if (depth > 3) return ""
        val bulgarian = words.joinToString(" ").split(" ").joinToString(" ") { enWord(it) }
        return convert(bulgarian, toIpa = true, depth = depth + 1)
    }

    // ------------------------------------------------------------------ public API

    /** Text -> IPA; stress comes from the marks already in the text and from the fixed table. */
    fun textToIpa(text: String): String = convert(text, toIpa = true, depth = 0)

    /** Text -> normalized text in which the user's own stress marks are kept as a grave accent after the vowel. */
    fun normalizeText(text: String): String = convert(text, toIpa = false, depth = 0)

    companion object {
        const val ACUTE = '́'
        const val GRAVE = '̀'
        private const val PUNCTUATION = " .,!?;:-—…\"'()"
        private val PUNCT_MAP = mapOf(
            "„" to "\"", "“" to "\"", "”" to "\"", "«" to "\"", "»" to "\"", "‘" to "'", "’" to "'", "–" to "—", "‐" to "-", "‑" to "-",
        )
        private val DECOMPOSE = mapOf("ѝ" to "ѝ", "Ѝ" to "Ѝ", "ѐ" to "ѐ", "Ѐ" to "Ѐ")
        private val TRANSLIT = listOf(
            "sh" to "ш", "ch" to "ч", "zh" to "ж", "ts" to "ц", "ya" to "я", "yu" to "ю", "ph" to "ф", "th" to "т", "oo" to "у",
            "ee" to "и", "ck" to "к", "qu" to "кв", "a" to "а", "b" to "б", "c" to "к", "d" to "д", "e" to "е", "f" to "ф",
            "g" to "г", "h" to "х", "i" to "и", "j" to "дж", "k" to "к", "l" to "л", "m" to "м", "n" to "н", "o" to "о",
            "p" to "п", "q" to "к", "r" to "р", "s" to "с", "t" to "т", "u" to "у", "v" to "в", "w" to "у", "x" to "кс",
            "y" to "и", "z" to "з",
        )
    }
}
