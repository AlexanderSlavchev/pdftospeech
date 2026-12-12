package bg.pdftospeech.bgmtts

/** Bulgarian letters + stress -> IPA. A Kotlin port of the grapheme-to-phoneme rules of bgmtts 0.3.2 (MIT). */
internal object G2p {
    const val PRIMARY = "ˈ"
    private const val PALATAL = "ʲ"
    const val VOWEL_LETTERS = "аеиоуъюяѝ"

    private val VOWEL = mapOf('а' to "a", 'е' to "ɛ", 'и' to "i", 'ѝ' to "i", 'о' to "ɔ", 'у' to "u", 'ъ' to "ɤ", 'ю' to "u", 'я' to "a")
    private val CONS = mapOf(
        'б' to "b", 'в' to "v", 'г' to "ɡ", 'д' to "d", 'ж' to "ʒ", 'з' to "z", 'й' to "j", 'к' to "k", 'л' to "l", 'м' to "m",
        'н' to "n", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'ф' to "f", 'х' to "x", 'ц' to "ts", 'ч' to "tʃ", 'ш' to "ʃ",
    )
    private val DIGRAPHS = mapOf("дж" to "dʒ", "дз" to "dz")
    private val DEVOICE = mapOf("b" to "p", "d" to "t", "ɡ" to "k", "v" to "f", "z" to "s", "ʒ" to "ʃ", "dz" to "ts", "dʒ" to "tʃ")
    private val VOICE = DEVOICE.entries.associate { (k, v) -> v to k }
    private val VOICED_OBS = DEVOICE.keys
    private val VOICELESS_OBS = VOICE.keys + "x"
    private val OBSTRUENTS = VOICED_OBS + VOICELESS_OBS
    private val FRONT = setOf("ɛ", "i")

    fun vowelCount(word: String): Int = word.lowercase().count { it in VOWEL_LETTERS }

    private class Seg(var sym: String, val isVowel: Boolean, var palatal: Boolean, val stressed: Boolean)

    /**
     * [stressIdx] is the index of the stressed vowel, or null for no stress mark. [nextWord] is the
     * following word when this one has no vowel (a preposition that is pronounced together with it).
     * Letters outside the Bulgarian alphabet are skipped.
     */
    fun bg(word: String, stressIdxIn: Int?, nextWord: String? = null): String {
        val w = word.lowercase()
        var stressIdx = stressIdxIn
        if (stressIdx == null && 'ѝ' in w) stressIdx = w.filter { it in VOWEL_LETTERS }.indexOf('ѝ')
        val segs = ArrayList<Seg>()
        var vi = 0
        var i = 0
        while (i < w.length) {
            val ch = w[i]
            val two = if (i + 2 <= w.length) w.substring(i, i + 2) else ""
            val digraph = DIGRAPHS[two]
            if (digraph != null) {
                segs.add(Seg(digraph, false, false, false))
                i += 2
                continue
            }
            if (ch in VOWEL_LETTERS) {
                val stressed = vi == stressIdx
                vi++
                if (ch == 'ю' || ch == 'я') {
                    val prev = segs.lastOrNull()
                    if (prev != null && !prev.isVowel && prev.sym != "j" && i > 0 && w[i - 1] != 'ь') {
                        prev.palatal = true
                    } else {
                        segs.add(Seg("j", false, false, false))
                    }
                }
                segs.add(Seg(VOWEL.getValue(ch), true, false, stressed))
            } else if (ch == 'ь') {
                val prev = segs.lastOrNull()
                if (prev != null && !prev.isVowel) prev.palatal = true else segs.add(Seg("j", false, false, false))
            } else if (ch == 'щ') {
                segs.add(Seg("ʃ", false, false, false))
                segs.add(Seg("t", false, false, false))
            } else {
                CONS[ch]?.let { segs.add(Seg(it, false, false, false)) }
            }
            i++
        }
        // Voicing assimilation, from the end of the word backwards.
        var next: String? = null
        if (!nextWord.isNullOrEmpty()) {
            val first = nextWord.lowercase().take(2)
            var n = DIGRAPHS[first] ?: CONS[first[0]] ?: ""
            if (first[0] == 'щ') n = "ʃ"
            next = if (n in OBSTRUENTS) n else ""
        }
        for (s in segs.asReversed()) {
            var sym = s.sym
            if (!s.isVowel && sym in OBSTRUENTS) {
                if (next == null || next in VOICELESS_OBS) {
                    sym = DEVOICE[sym] ?: sym
                } else if (next in VOICED_OBS && next != "v") {
                    sym = VOICE[sym] ?: sym
                }
                s.sym = sym
            }
            next = if (!s.isVowel && sym in OBSTRUENTS) sym else ""
        }
        val out = StringBuilder()
        for ((k, s) in segs.withIndex()) {
            if (s.isVowel) {
                if (s.stressed) out.append(PRIMARY)
                out.append(s.sym)
                continue
            }
            var sym = s.sym
            if (sym == "l" && !s.palatal) {
                val follow = segs.getOrNull(k + 1)
                if (!(follow != null && follow.isVowel && follow.sym in FRONT)) sym = "ɫ"
            }
            out.append(sym)
            if (s.palatal) out.append(PALATAL)
        }
        return out.toString()
    }
}
