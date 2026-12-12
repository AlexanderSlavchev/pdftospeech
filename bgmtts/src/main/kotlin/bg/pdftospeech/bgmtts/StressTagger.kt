package bg.pdftospeech.bgmtts

import bg.pdftospeech.bgmtts.PyRe.end
import bg.pdftospeech.bgmtts.PyRe.re
import bg.pdftospeech.bgmtts.PyRe.start
import java.text.Normalizer as UnicodeNormalizer

/** Inputs of the stress model for one sentence. */
internal class StressFeatures(
    val ids: LongArray,
    val tokWord: LongArray,
    val chars: Array<LongArray>,
    val vpos: Array<LongArray>,
    val vmask: Array<BooleanArray>,
    val cap: FloatArray,
)

/**
 * Puts a grave accent after the stressed vowel of every word with two or more vowels. The position
 * comes from the neural stress model; marks already in the text win. A Kotlin port of the stress
 * front end of bgmtts 0.3.2 (MIT).
 */
internal class StressTagger(
    private val data: BgData,
    private val frontend: TextFrontend,
    /** Runs the stress model: returns, for every word, the index of its stressed vowel. */
    private val predict: (StressFeatures) -> IntArray,
) {
    private val tok = Regex("[а-яА-ЯѝЍѐЀ̀́]+")
    private val segmentBreak = re("(?<=[.!?…])\\s+|\\n")

    private class Word(val start: Int, val end: Int, val folded: String, val vowels: Int, val cap: Boolean)

    private fun fold(w: String): String = w.lowercase().replace('ѝ', 'и').replace('ѐ', 'е')

    private fun unmark(s: String): String = s.replace("̀", "").replace("́", "")

    private fun decompose(token: String): String = token
        .replace("ѝ", "ѝ").replace("Ѝ", "Ѝ").replace("ѐ", "ѐ").replace("Ѐ", "Ѐ")

    /** (index of the vowel carrying a stress mark or null, number of vowels). */
    private fun manual(token: String): Pair<Int?, Int> {
        var n = 0
        var idx: Int? = null
        for (ch in fold(token)) {
            if (ch in VOW) n++ else if ((ch == '̀' || ch == '́') && n > 0) idx = n - 1
        }
        return idx to n
    }

    private fun numMark(token: String): String {
        val i = data.numStress[fold(token)] ?: return token
        if (manual(token).first != null) return token
        val pos = fold(token).withIndex().filter { it.value in VOW }.map { it.index }
        return if (i < pos.size) token.substring(0, pos[i] + 1) + '̀' + token.substring(pos[i] + 1) else token
    }

    private fun words(plain: String): List<Word> = tok.findAll(plain).mapNotNull { m ->
        val w = fold(m.value)
        val nv = w.count { it in VOW }
        if (nv >= 2) Word(m.start, m.end, w, nv, m.value[0].isUpperCase()) else null
    }.toList()

    private fun isPunct(c: Char): Boolean {
        val cp = c.code
        if (cp in 33..47 || cp in 58..64 || cp in 91..96 || cp in 123..126) return true
        return when (Character.getType(c).toByte()) {
            Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
            Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
            Character.OTHER_PUNCTUATION -> true
            else -> false
        }
    }

    /** WordPiece tokens of [text] and, for each, the offset in [text] of its first character (-1 for specials). */
    private fun tokenize(text: String): Pair<List<Int>, List<Int>> {
        val v = data.vocab
        val unk = v.getValue("[UNK]")
        val pieces = ArrayList<List<Pair<Char, Int>>>()
        var cur = ArrayList<Pair<Char, Int>>()
        for ((i, c) in text.withIndex()) {
            for (d in UnicodeNormalizer.normalize(c.toString(), UnicodeNormalizer.Form.NFD).lowercase()) {
                if (PyRe.isSpace(d)) {
                    if (cur.isNotEmpty()) pieces.add(cur)
                    cur = ArrayList()
                } else if (isPunct(d)) {
                    if (cur.isNotEmpty()) pieces.add(cur)
                    pieces.add(listOf(d to i))
                    cur = ArrayList()
                } else {
                    cur.add(d to i)
                }
            }
        }
        if (cur.isNotEmpty()) pieces.add(cur)
        val ids = arrayListOf(v.getValue("[CLS]"))
        val offs = arrayListOf(-1)
        for (p in pieces) {
            val s = String(CharArray(p.size) { p[it].first })
            if (s.length > 100) {
                ids.add(unk)
                offs.add(p[0].second)
                continue
            }
            val out = ArrayList<Pair<Int, Int>>()
            var start = 0
            while (start < s.length) {
                var end = s.length
                var hit: Int? = null
                while (start < end) {
                    hit = v[(if (start > 0) "##" else "") + s.substring(start, end)]
                    if (hit != null) break
                    end--
                }
                if (hit == null) {
                    out.clear()
                    out.add(unk to p[0].second)
                    break
                }
                out.add(hit to p[start].second)
                start = end
            }
            for ((t, o) in out) {
                ids.add(t)
                offs.add(o)
            }
        }
        val keep = minOf(ids.size, MAX_LEN - 1)
        return (ids.subList(0, keep) + v.getValue("[SEP]")) to (offs.subList(0, keep) + -1)
    }

    private fun features(plain: String, ws: List<Word>): StressFeatures {
        val (ids, offs) = tokenize(plain.lowercase())
        val tokWord = LongArray(offs.size) { t ->
            val o = offs[t]
            if (o < 0) -1L else ws.indexOfFirst { o >= it.start && o < it.end }.toLong()
        }
        val maxLen = maxOf(ws.maxOf { it.folded.length }, 1)
        val maxVowels = maxOf(ws.maxOf { it.vowels }, 2)
        val chars = Array(ws.size) { k -> LongArray(maxLen) { i -> ws[k].folded.getOrNull(i)?.let { ALPHA.indexOf(it).let { a -> if (a >= 0) a + 2L else 1L } } ?: 0L } }
        val vpos = Array(ws.size) { k ->
            val p = ws[k].folded.withIndex().filter { it.value in VOW }.map { it.index }
            LongArray(maxVowels) { i -> p.getOrNull(i)?.toLong() ?: 0L }
        }
        val vmask = Array(ws.size) { k -> BooleanArray(maxVowels) { i -> i < ws[k].vowels } }
        val cap = FloatArray(ws.size) { k -> if (ws[k].cap) 1f else 0f }
        return StressFeatures(LongArray(ids.size) { ids[it].toLong() }, tokWord, chars, vpos, vmask, cap)
    }

    /** Normalizes [text] (numbers and abbreviations become words) and marks the stress of every word. */
    fun stressText(input: String): String {
        var text = frontend.normalizeText(input)
        text = tok.replace(text) { m -> if (manual(m.value).second >= 2) decompose(m.value) else m.value }
        text = tok.replace(text) { m -> numMark(m.value) }

        val out = StringBuilder()
        var last = 0
        val breaks = segmentBreak.findAll(text).toList()
        for (b in breaks + null) {
            val seg = text.substring(last, b?.start ?: text.length)
            val sep = b?.value ?: ""
            last = b?.end ?: text.length
            out.append(markSegment(seg)).append(sep)
        }
        return out.toString()
    }

    private fun markSegment(seg: String): String {
        val plain = unmark(seg)
        val ws = words(plain)
        val marked = tok.findAll(seg).map { manual(it.value) }.filter { it.second >= 2 }.map { it.first }.toList()
        if (ws.isEmpty() || marked.size != ws.size) return if (ws.isEmpty()) plain else seg
        val predicted = if (marked.any { it == null }) predict(features(plain, ws)) else null
        val res = StringBuilder()
        var last = 0
        for ((k, w) in ws.withIndex()) {
            val idx = marked[k] ?: predicted?.getOrNull(k) ?: continue
            val pos = fold(plain.substring(w.start, w.end)).withIndex().filter { it.value in VOW }.map { it.index }
            if (pos.isEmpty()) continue
            val at = w.start + pos[minOf(maxOf(idx, 0), pos.size - 1)]
            res.append(plain, last, at + 1).append('̀')
            last = at + 1
        }
        return res.append(plain, last, plain.length).toString()
    }

    private companion object {
        const val VOW = "аеиоуъюя"
        const val ALPHA = "абвгдежзийклмнопрстуфхцчшщъьюя"
        const val MAX_LEN = 256
    }
}
