package bg.pdftospeech.text

/** One unit of speech: a sentence and the PDF page (1-based) it starts on. */
data class Sentence(val text: String, val page: Int)

/**
 * Turns the raw text of PDF pages into continuous prose: drops page numbers,
 * rejoins words hyphenated across lines and pages, and collapses line breaks.
 */
object TextCleaner {
    private val pageNumberLine = Regex("""^[\s\-–—.]*\d{1,4}[\s\-–—.]*$""")
    private const val SOFT_HYPHEN = '\u00AD'

    /** Hyphen-minus and the typographic hyphens that typesetting programs put at a line break. */
    private const val LINE_HYPHENS = "-\u2010\u2011"

    /** Prefixes that keep their hyphen in Bulgarian ("по-добре", "най-много"). */
    private val hyphenKeepingPrefixes = setOf("по", "най")

    /** Cleans the lines of one page into a single line of prose. */
    fun cleanPage(raw: String): String {
        val lines = raw.lineSequence()
            .map { normalizeSpaces(it) }
            .filter { it.isNotEmpty() && !pageNumberLine.matches(it) }
            .toList()
        val out = StringBuilder()
        for (line in lines) appendFragment(out, line)
        return out.toString()
    }

    /**
     * Appends [next] to [out] the way a reader would join two lines: a word broken
     * with a hyphen is glued back together, anything else gets a single space.
     */
    fun appendFragment(out: StringBuilder, next: String) {
        if (next.isEmpty()) return
        if (out.isEmpty()) {
            out.append(next)
            return
        }
        val last = out[out.length - 1]
        val continuesWord = next[0].isLetter() && next[0].isLowerCase()
        if (last == SOFT_HYPHEN && continuesWord) {
            out.setLength(out.length - 1)
        } else if (last in LINE_HYPHENS && continuesWord && out.length >= 2 && out[out.length - 2].isLetter()) {
            val wordStart = out.lastIndexOfAny(charArrayOf(' ', '\n'), out.length - 2) + 1
            val prefix = out.substring(wordStart, out.length - 1).lowercase()
            if (prefix !in hyphenKeepingPrefixes) out.setLength(out.length - 1)
        } else {
            out.append(' ')
        }
        out.append(next)
    }

    private fun normalizeSpaces(s: String): String =
        s.replace(' ', ' ').replace('\t', ' ').replace(Regex(" {2,}"), " ").trim()
}

/** Splits Bulgarian prose into sentences that are comfortable to speak one at a time. */
object SentenceSplitter {
    /** Abbreviations whose dot does not end a sentence even before a capital letter. */
    private val abbreviations = setOf(
        "проф", "доц", "акад", "инж", "арх", "ген", "полк", "кап", "св",
        "ул", "бул", "пл", "кв", "гр", "стр", "вж", "срв", "напр", "тел", "им",
    )
    private const val TERMINATORS = ".!?…"
    private const val CLOSERS = "\"'»“”’)]"
    private const val OPENERS = "\"'«„“‘([—–-"
    const val MAX_LENGTH = 450

    /** Returns the start offset and text of every sentence in [text]. */
    fun splitWithOffsets(text: String): List<Pair<Int, String>> {
        val result = ArrayList<Pair<Int, String>>()
        var start = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n') {
                emit(text, start, i, result)
                start = i + 1
            } else if (c in TERMINATORS) {
                var end = i + 1
                while (end < text.length && (text[end] in TERMINATORS || text[end] in CLOSERS)) end++
                if (end >= text.length) break
                if (text[end] == ' ' && isBoundary(text, i, end)) {
                    emit(text, start, end, result)
                    start = end + 1
                }
                i = end
                continue
            }
            i++
        }
        emit(text, start, text.length, result)
        return result
    }

    fun split(text: String): List<String> = splitWithOffsets(text).map { it.second }

    private fun isBoundary(text: String, terminatorIndex: Int, spaceIndex: Int): Boolean {
        var next = spaceIndex
        while (next < text.length && text[next] == ' ') next++
        if (next >= text.length) return true
        val n = text[next]
        val startsSentence = n.isUpperCase() || n.isDigit() || n in OPENERS
        if (!startsSentence) return false
        if (text[terminatorIndex] != '.') return true
        // Look at the word right before the dot: initials and known abbreviations
        // ("Й. Йовков", "проф. Иванов", "т. нар.") do not end the sentence.
        var wordStart = terminatorIndex
        while (wordStart > 0 && text[wordStart - 1].isLetter()) wordStart--
        val word = text.substring(wordStart, terminatorIndex)
        if (word.length == 1) return false
        if (word.lowercase() in abbreviations) return false
        return true
    }

    private fun emit(text: String, start: Int, end: Int, out: MutableList<Pair<Int, String>>) {
        var s = start
        var e = end
        while (s < e && text[s].isWhitespace()) s++
        while (e > s && text[e - 1].isWhitespace()) e--
        if (s >= e) return
        val sentence = text.substring(s, e)
        if (sentence.none { it.isLetterOrDigit() }) return
        if (sentence.length <= MAX_LENGTH) {
            out.add(s to sentence)
            return
        }
        // Very long sentence: cut at the last comma/semicolon (or space) before the limit.
        var from = 0
        while (sentence.length - from > MAX_LENGTH) {
            val limit = from + MAX_LENGTH
            var cut = sentence.lastIndexOfAny(charArrayOf(',', ';', ':'), limit - 1)
            if (cut <= from + MAX_LENGTH / 3) cut = sentence.lastIndexOf(' ', limit - 1)
            if (cut <= from) cut = limit - 1
            out.add((s + from) to sentence.substring(from, cut + 1).trim())
            from = cut + 1
            while (from < sentence.length && sentence[from] == ' ') from++
        }
        if (from < sentence.length) out.add((s + from) to sentence.substring(from))
    }
}

/** Builds the sentence list of a whole book from the raw text of its pages. */
object BookTextBuilder {
    fun build(rawPages: List<String>): List<Sentence> {
        val full = StringBuilder()
        // pageStarts[i] = offset in `full` where text of page i+1 begins
        val pageStarts = IntArray(rawPages.size)
        rawPages.forEachIndexed { index, raw ->
            val cleaned = TextCleaner.cleanPage(raw)
            TextCleaner.appendFragment(full, cleaned)
            // The page's text is exactly the tail that was just appended.
            pageStarts[index] = full.length - cleaned.length
        }
        return SentenceSplitter.splitWithOffsets(full.toString()).map { (offset, text) ->
            Sentence(text, pageOf(offset, pageStarts))
        }
    }

    private fun pageOf(offset: Int, pageStarts: IntArray): Int {
        var page = 1
        for (i in pageStarts.indices) {
            if (pageStarts[i] <= offset) page = i + 1 else break
        }
        return page
    }
}
