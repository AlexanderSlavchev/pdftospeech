package bg.pdftospeech.bgmtts

import java.text.Normalizer as UnicodeNormalizer

/**
 * How a word written in Latin letters is said, spelled with Bulgarian letters and a '+' before the stressed
 * vowel ("threshold" -> "тр+ешоулд"). Looks the word up in the dictionaries; a word that is not there is taken
 * apart (plugins = plugin + s, sidechaining = side + chain + ing) and only then read by its letters.
 */
internal class English(private val data: BgData, private val spell: (String) -> String) {

    fun reading(word: String): String {
        val k = word.lowercase().replace('’', '\'')
        listed(k)?.let { return it }
        if (k.endsWith("'s")) listed(k.dropLast(2))?.let { return it + plural(it) }
        if (CAPS.matches(word)) return spell(word)
        val parts = word.split(CAMEL).filter { it.isNotEmpty() }
        if (parts.size > 1) return parts.joinToString(" ") { if (it[0].isDigit()) it else reading(it) }
        val letters = fold(k)
        if (letters.isEmpty()) return ""
        return listed(letters) ?: derived(letters, true) ?: compound(letters) ?: guess(letters)
    }

    private fun listed(k: String): String? = data.enExtra[k] ?: data.enBg[k]

    private fun fold(k: String): String =
        MARKS.replace(UnicodeNormalizer.normalize(k, UnicodeNormalizer.Form.NFD), "")
            .replace("ß", "ss").replace("ø", "o").replace("æ", "e").replace("œ", "e").replace("ł", "l").replace("đ", "d")
            .filter { it in 'a'..'z' }

    private fun plain(reading: String) = reading.replace("+", "")

    private fun plural(reading: String): String = when (reading.lastOrNull()) {
        'с', 'з', 'ш', 'ж', 'ч', 'ц' -> "из"
        'п', 'т', 'к', 'ф' -> "с"
        else -> "з"
    }

    private fun past(reading: String): String = when (reading.lastOrNull()) {
        'т', 'д' -> "ид"
        'п', 'к', 'ф', 'с', 'ш', 'ч', 'ц' -> "т"
        else -> "д"
    }

    /** A listed word with an ending: plugins, panned, mixing, limiter. */
    private fun derived(k: String, deep: Boolean): String? {
        for (ending in ENDINGS) {
            if (!k.endsWith(ending) || k.length - ending.length < 3) continue
            val stem = k.dropLast(ending.length)
            if (ending == "s" && stem.endsWith("s")) continue
            val stems = ArrayList<String>(4)
            stems.add(stem)
            if (ending != "s" && ending != "ly") stems.add(stem + "e")
            if (stem.length > 3 && stem[stem.length - 1] == stem[stem.length - 2]) stems.add(stem.dropLast(1))
            if (ending == "es" && stem.endsWith("i")) stems.add(stem.dropLast(1) + "y")
            for (s in stems) {
                val base = listed(s) ?: (if (deep) compound(s) else null) ?: continue
                return base + when (ending) {
                    "s", "es" -> plural(base)
                    "ed" -> past(base)
                    "ing" -> "инг"
                    "ings" -> "ингз"
                    "er", "or" -> "ър"
                    "ers", "ors" -> "ърз"
                    "ly" -> "ли"
                    "ness" -> "нъс"
                    "less" -> "лъс"
                    "ment" -> "мънт"
                    "ments" -> "мънтс"
                    "ful" -> "фъл"
                    else -> "ъбъл"
                }
            }
        }
        return null
    }

    /** Two listed words written together (wavetable), or a listed word with a prefix (preamp). */
    private fun compound(k: String): String? {
        var best: String? = null
        var bestScore = 0
        for (cut in 2..k.length - 3) {
            val head = k.substring(0, cut)
            val tail = k.substring(cut)
            if (tail.length < 4 && tail !in SHORT) continue
            val prefix = PREFIXES[head]
            if (prefix == null && head.length < 4 && head !in SHORT) continue
            val first = prefix ?: listed(head) ?: continue
            val second = listed(tail) ?: derived(tail, false) ?: continue
            // The most even split is the likeliest one: over+tone rather than overt+one.
            val score = minOf(head.length, tail.length) * 2 + (if (prefix != null) 3 else 0)
            if (score > bestScore) {
                bestScore = score
                best = if (prefix != null) prefix + second else first + plain(second)
            }
        }
        return best
    }

    // ------------------------------------------------------------------ a word nobody listed

    private fun guess(s: String): String {
        val out = StringBuilder()
        var stressAt = -1
        val n = s.length
        fun at(i: Int) = if (i in 0 until n) s[i] else ' '
        fun vowel(c: Char) = c in "aeiouy"
        val manyVowels = s.count { it in "aeiou" } >= 2
        var i = 0
        while (i < n) {
            val rest = n - i
            var hit: String? = null
            var used = 0
            if (i > 0) {
                for ((from, to) in AT_END) if (rest == from.length && s.startsWith(from, i)) {
                    if (to.endsWith("шън") || to.endsWith("жън")) stressAt = out.length + to.length - 3
                    hit = to
                    used = from.length
                    break
                }
            } else {
                for ((from, to) in AT_START) if (s.startsWith(from)) {
                    hit = to
                    used = from.length
                    break
                }
            }
            if (hit == null) {
                for ((from, to) in ANYWHERE) if (s.startsWith(from, i)) {
                    hit = to
                    used = from.length
                    break
                }
            }
            if (hit != null) {
                out.append(hit)
                i += used
                continue
            }
            val c = s[i]
            val next = at(i + 1)
            if (c == next && !vowel(c)) {
                i++
                continue
            }
            val silentE = at(i + 2) == 'e' && i + 3 == n && !vowel(next) && next != ' ' && next != 'x'
            val open = !vowel(next) && vowel(at(i + 2))
            out.append(
                when (c) {
                    'a' -> if (silentE) "ей" else "а"
                    'e' -> if (i == n - 1 && manyVowels) "" else if (silentE) "и" else "е"
                    'i' -> if (silentE) "ай" else "и"
                    'o' -> if (silentE) "оу" else "о"
                    'u' -> if (silentE || open) "ю" else "ъ"
                    'y' -> if (i == 0 && vowel(next)) "й" else if (i == n - 1 && i > 0 && s.none { it in "aeiou" }) "ай" else "и"
                    'c' -> if (next in "eiy") "с" else "к"
                    'g' -> if (next == 'e' && i + 2 == n) "дж" else "г"
                    's' -> if (i > 0 && vowel(at(i - 1)) && vowel(next)) "з" else "с"
                    else -> LETTERS[c] ?: ""
                },
            )
            i++
        }
        val text = DOUBLED.replace(out.toString()) { it.value.substring(0, 1) }
        // English words mostly carry the stress at the front; "-tion" pulls it to the syllable before itself.
        var mark = text.indexOfFirst { it in CYR_VOWELS }
        if (stressAt > 0) {
            var k = minOf(stressAt, text.length) - 1
            while (k >= 0 && text[k] !in CYR_VOWELS) k--
            if (k > 0 && text[k] == 'у' && text[k - 1] in "оа") k--
            if (k >= 0) mark = k
        }
        if (mark < 0 || text.count { it in CYR_VOWELS } < 2) return text
        return text.substring(0, mark) + "+" + text.substring(mark)
    }

    companion object {
        private val CAPS = Regex("[A-Z]{2,5}")
        private val CAMEL = Regex("(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|(?<=[A-Za-z])(?=\\d)|(?<=\\d)(?=[A-Za-z])")
        private val MARKS = Regex("\\p{M}+")
        private val DOUBLED = Regex("([а-я])\\1")
        private const val CYR_VOWELS = "аъоуеиюя"

        private val ENDINGS = listOf("s", "es", "ed", "ings", "ing", "ers", "er", "ors", "or", "ly", "ness", "less", "ments", "ment", "ful", "able")

        private val PREFIXES = mapOf(
            "re" to "ри", "un" to "ън", "pre" to "при", "de" to "ди", "sub" to "съб", "multi" to "мълти", "non" to "нон",
            "anti" to "анти", "auto" to "ото", "micro" to "майкро", "mini" to "мини", "super" to "супър", "inter" to "интър",
            "semi" to "семи", "over" to "оувър", "under" to "ъндър", "up" to "ъп", "out" to "аут", "down" to "даун",
            "mid" to "мид", "post" to "поуст", "mono" to "моно", "poly" to "поли", "bi" to "бай", "tri" to "трай",
            "hyper" to "хайпър", "ultra" to "ултра", "mega" to "мега", "electro" to "електро", "psycho" to "сайко",
        )

        /** Short words that do take part in compounds; other short pieces are usually a chance match. */
        private val SHORT = setOf(
            "mix", "dub", "amp", "low", "mid", "top", "bit", "cut", "off", "out", "pad", "pan", "hat", "sub", "pop", "box",
            "man", "key", "set", "air", "ear", "end", "net", "web", "way", "day", "toy", "tab", "tap", "tag", "one", "two",
            "up", "in", "on", "eq", "fx", "pro", "max", "tom", "fi", "hi", "lo",
        )

        private val AT_START = listOf("kn" to "н", "wr" to "р", "ps" to "с", "gh" to "г", "x" to "з")

        private val AT_END = listOf(
            "ization" to "изейшън", "isation" to "изейшън", "ation" to "ейшън", "ssion" to "шън", "tion" to "шън", "sion" to "жън", "cian" to "шън", "ture" to "чър", "sure" to "жър",
            "ious" to "иъс", "ous" to "ъс", "able" to "ъбъл", "ible" to "ибъл", "ize" to "айз", "ise" to "айз",
            "igh" to "ай", "ow" to "оу", "ew" to "ю", "ue" to "ю", "ey" to "и", "ie" to "и", "le" to "ъл",
            "er" to "ър", "or" to "ър", "re" to "ър",
        )

        private val ANYWHERE = listOf(
            "tion" to "шън", "ssion" to "шън", "ight" to "айт", "ough" to "оу", "augh" to "оф", "eigh" to "ей",
            "tch" to "ч", "sch" to "ш", "dge" to "дж", "ch" to "ч", "sh" to "ш", "ph" to "ф", "th" to "т", "wh" to "у",
            "ck" to "к", "qu" to "ку", "gh" to "", "ee" to "и", "ea" to "и", "oo" to "у", "ou" to "ау", "ow" to "ау",
            "oa" to "оу", "ai" to "ей", "ay" to "ей", "ei" to "ай", "eu" to "ой", "oi" to "ой", "oy" to "ой",
            "au" to "о", "aw" to "о", "ew" to "ю", "ie" to "и", "ar" to "ар", "er" to "ър", "ir" to "ър", "ur" to "ър",
            "x" to "кс",
        )

        private val LETTERS = mapOf(
            'b' to "б", 'd' to "д", 'f' to "ф", 'h' to "х", 'j' to "дж", 'k' to "к", 'l' to "л", 'm' to "м", 'n' to "н",
            'p' to "п", 'q' to "к", 'r' to "р", 't' to "т", 'v' to "в", 'w' to "у", 'z' to "з",
        )
    }
}
