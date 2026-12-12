package bg.pdftospeech.text

/**
 * One unit of speech: a sentence and the PDF page (1-based) it starts on.
 * [paragraph] marks the first sentence of a paragraph, [heading] a chapter title or similar.
 */
data class Sentence(
    val text: String,
    val page: Int,
    val paragraph: Boolean = false,
    val heading: Boolean = false,
    /** Names of the pictures (illustrations, diagrams, tables) that stand in the book just before this sentence. */
    val figures: List<String> = emptyList(),
    /**
     * For a [heading] whose rank the book itself gives (by its markup or the size of its letters):
     * 1 for the title of a chapter, 2 and 3 for the titles under it. 0 when the book does not say.
     */
    val level: Int = 0,
)

/**
 * Turns the raw text of PDF pages into continuous prose: drops page numbers,
 * rejoins words hyphenated across lines and pages, and collapses line breaks.
 */
object TextCleaner {
    private val pageNumberLine = Regex("""^[\s\-–—.]*\d{1,4}[\s\-–—.]*$""")
    private const val SOFT_HYPHEN = '\u00AD'

    /** Hyphen-minus and the typographic hyphens that typesetting programs put at a line break. */
    private const val LINE_HYPHENS = "-\u2010\u2011"

    private val looseHyphens = Regex("""(^|\s)-{1,2}(?=\s)""")

    /** Prefixes that keep their hyphen in Bulgarian ("по-добре", "най-много"). */
    private val hyphenKeepingPrefixes = setOf("по", "най")

    /** Put by the PDF reader in front of a line that starts a paragraph (indented, or after a gap). */
    const val PARAGRAPH_MARK = '\u2029'

    /** Stands at the start of a line of page text that is not text but the name of a picture found at that place. */
    const val FIGURE_MARK = '\uFFFC'

    /**
     * Put by the PDF reader in front of a line set as a title (larger or bolder letters than the running text),
     * followed by a digit: the rank of the title, 1 for the largest.
     */
    const val HEADING_MARK = '\uE000'

    /** [figure] is the name of a picture standing here; such a line has no text. [level] above 0: a title of that rank. */
    class Line(val text: String, val paragraph: Boolean, val figure: String? = null, val level: Int = 0)

    /** The lines of one page that are worth reading: no blank lines and no page numbers. */
    fun lines(raw: String): List<Line> {
        val result = ArrayList<Line>()
        var paragraph = false
        for (rawLine in raw.replace(PARAGRAPH_MARK.toString(), "\n" + PARAGRAPH_MARK).lineSequence()) {
            if (PARAGRAPH_MARK in rawLine) paragraph = true
            var line = normalizeSpaces(rawLine.replace(PARAGRAPH_MARK.toString(), ""))
            var level = 0
            val mark = line.indexOf(HEADING_MARK)
            if (mark >= 0) {
                level = line.getOrNull(mark + 1)?.digitToIntOrNull() ?: 0
                line = normalizeSpaces(line.replace(Regex("$HEADING_MARK\\d?"), ""))
            }
            if (line.startsWith(FIGURE_MARK)) {
                result.add(Line("", false, figure = line.substring(1).trim()))
                continue
            }
            line = withoutLeaders(line)
            if (line.isEmpty() || pageNumberLine.matches(line)) continue
            result.add(Line(line, paragraph, level = level))
            paragraph = false
        }
        return result
    }

    /**
     * Text from the recognizer of scanned pages, in the form of PDF page text: the recognizer separates
     * paragraphs with an empty line, the builder wants [PARAGRAPH_MARK] in front of their first line.
     */
    fun fromRecognized(recognized: String): String {
        val out = StringBuilder()
        var paragraph = true
        for (line in recognized.lineSequence()) {
            if (line.isBlank()) {
                paragraph = true
                continue
            }
            if (paragraph) out.append(PARAGRAPH_MARK)
            // The long dash of dialogue comes back as one or two hyphens standing alone.
            out.append(line.trim().replace(looseHyphens, "$1—")).append('\n')
            paragraph = false
        }
        return out.toString()
    }

    /** Cleans the lines of one page into a single line of prose. */
    fun cleanPage(raw: String): String {
        val out = StringBuilder()
        for (line in lines(raw)) appendFragment(out, line.text)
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

    /** One line of clean text: no tabs, no runs of spaces, nothing at the ends. */
    fun normalize(s: String): String = withoutLeaders(normalizeSpaces(s))

    private val leaders = Regex("""\s*(?:\.\s?){4,}\s*\d{0,4}\s*$""")

    /** A line of a table of contents without the row of dots that leads to its page number, and without the number. */
    fun withoutLeaders(line: String): String = if ("...." in line || ". . . ." in line) leaders.replace(line, "") else line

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

    /** Abbreviations that go with the number after them ("фиг. 3", "табл. 2", "чл. 5"). */
    private val beforeNumber = setOf("фиг", "табл", "рис", "сх", "обр", "ур", "гл", "чл", "ал", "бр", "прил", "изд", "т", "с")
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
        if (n.isDigit() && word.lowercase() in beforeNumber) return false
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

/** Recognizes lines that are titles ("Глава първа", "ЧАСТ II", "ЕПИЛОГ") rather than running text. */
object Headings {
    private const val MAX_LENGTH = 70

    /** Words that make a title when a number follows: "Глава 5", "Част втора". */
    private val numbered = setOf("глава", "част", "раздел", "книга", "том", "действие", "картина", "песен")

    /** Words that are a title when alone on a line. */
    private val standalone = setOf(
        "пролог", "епилог", "предговор", "послеслов", "увод", "въведение", "заключение", "съдържание",
        "благодарности", "бележки", "посвещение",
    )
    private val ordinalStems = listOf(
        "първ", "втор", "трет", "четвърт", "четири", "пет", "шест", "седм", "седем", "осм", "осем", "девет", "десет",
        "единадесет", "единайсет", "дванадесет", "дванайсет", "тринадесет", "тринайсет",
        "двадесет", "двайсет", "тридесет", "трийсет", "сто",
    )
    private val roman = Regex("^[IVXLC]{1,7}$")
    private val section = Regex("""^\d{1,2}(?:\.\d{1,2}){1,3}\.?\s+\p{Lu}""")

    /** True for the titles that open a chapter or a part of the book: "Глава 5", "Част втора", "Епилог". */
    fun isChapter(line: String): Boolean {
        val words = line.split(' ').map { word -> word.trim { !it.isLetterOrDigit() } }.filter { it.isNotEmpty() }
        if (words.isEmpty() || line.length > MAX_LENGTH) return false
        val first = words[0].lowercase()
        if (first in numbered && words.size >= 2 && isNumber(words[1])) return true
        return words.size == 1 && (first in standalone || roman.matches(words[0]))
    }

    fun isHeading(line: String): Boolean {
        if (line.length > MAX_LENGTH) return false
        val firstLetter = line.firstOrNull { it.isLetter() } ?: return false
        if (!firstLetter.isUpperCase()) return false
        val words = line.split(' ').map { word -> word.trim { !it.isLetterOrDigit() } }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val last = line.last()
        if (last in ",;:-–—") return false
        val first = words[0].lowercase()
        if (first in numbered && words.size in 2..9 && isNumber(words[1])) return true
        if (words.size == 1 && (first in standalone || roman.matches(words[0]))) return true
        // The title of a numbered section: "1.2 Звукова вълна".
        if (section.containsMatchIn(line) && last !in ".!?…") return true
        // A line all in capitals that does not end like a sentence: "ЗАВРЪЩАНЕТО НА ЦАРЯ".
        val letters = line.filter { it.isLetter() }
        return letters.length >= 4 && letters.all { it.isUpperCase() } && last !in ".!?…"
    }

    private fun isNumber(word: String): Boolean {
        if (word.all { it.isDigit() } || roman.matches(word)) return true
        val lower = word.lowercase()
        return lower.length <= 16 && ordinalStems.any { lower.startsWith(it) }
    }
}

/** Builds the sentence list of a whole book from the raw text of its pages. */
object BookTextBuilder {
    private const val SENTENCE_END = ".!?…\"'»“”’)]"
    private const val SENTENCE_START = "\"'«„“‘([—–-"

    fun build(rawPages: List<String>): List<Sentence> {
        val pages = rawPages.map { TextCleaner.lines(it).toMutableList() }
        dropRunningHeaders(pages)
        val full = StringBuilder()
        // pageStarts[i] = offset in `full` where text of page i+1 begins
        val pageStarts = IntArray(pages.size)
        val headings = ArrayList<IntRange>()
        val levels = ArrayList<Int>()
        // Pictures with the place in `full` where the text after them begins.
        val figures = ArrayList<Pair<Int, String>>()
        var afterHeading = false
        pages.forEachIndexed { index, lines ->
            pageStarts[index] = -1
            for (line in lines) {
                if (line.figure != null) {
                    figures.add(full.length to line.figure)
                    continue
                }
                val heading = line.level > 0 || Headings.isHeading(line.text)
                // A title set in large letters often runs over two lines: they are one title.
                if (line.level > 0 && afterHeading && levels.isNotEmpty() && levels.last() == line.level && headings.last().last == full.length - 1) {
                    val start = headings.last().first
                    TextCleaner.appendFragment(full, line.text)
                    headings[headings.size - 1] = start until full.length
                    continue
                }
                val newParagraph = heading || afterHeading ||
                    (line.paragraph && full.isNotEmpty() && full.last() in SENTENCE_END && startsSentence(line.text))
                if (full.isNotEmpty() && newParagraph) {
                    full.append('\n').append(line.text)
                } else {
                    TextCleaner.appendFragment(full, line.text)
                }
                // The line is exactly the tail that was just appended.
                val start = full.length - line.text.length
                if (pageStarts[index] < 0) pageStarts[index] = start
                if (heading) {
                    headings.add(start until full.length)
                    levels.add(line.level)
                }
                afterHeading = heading
            }
            if (pageStarts[index] < 0) pageStarts[index] = full.length // a page without text
        }
        val text = full.toString()
        val result = ArrayList<Sentence>()
        var previousEnd = 0
        var nextHeading = 0
        var nextFigure = 0
        for ((offset, sentence) in SentenceSplitter.splitWithOffsets(text)) {
            while (nextHeading < headings.size && headings[nextHeading].last < offset) nextHeading++
            // A picture is shown before the first sentence that starts after it, so no sentence is cut in two.
            val here = ArrayList<String>()
            while (nextFigure < figures.size && figures[nextFigure].first <= offset) here.add(figures[nextFigure++].second)
            result.add(
                Sentence(
                    text = sentence,
                    page = pageOf(offset, pageStarts),
                    paragraph = result.isEmpty() || here.isNotEmpty() || text.indexOf('\n', previousEnd) in previousEnd until offset,
                    heading = nextHeading < headings.size && offset in headings[nextHeading],
                    figures = here,
                    level = if (nextHeading < headings.size && offset in headings[nextHeading]) levels[nextHeading] else 0,
                )
            )
            previousEnd = offset + sentence.length
        }
        return withTrailingFigures(result, figures.drop(nextFigure).map { it.second })
    }

    /** Pictures after the last sentence of the book have no sentence to stand before; they join the last one. */
    private fun withTrailingFigures(sentences: ArrayList<Sentence>, rest: List<String>): List<Sentence> {
        if (rest.isNotEmpty() && sentences.isNotEmpty()) {
            val last = sentences.last()
            sentences[sentences.size - 1] = last.copy(paragraph = true, figures = last.figures + rest)
        }
        return sentences
    }

    /** Sentences of a book whose file marks its paragraphs and titles. Such books have no pages, so a page is counted every [PAGE_CHARS] characters. */
    fun fromBlocks(blocks: List<Block>): List<Sentence> {
        val result = ArrayList<Sentence>()
        var chars = 0
        val pending = ArrayList<String>()
        // Books number their titles as they like (chapters under h1 in one, under h3 in another): what counts is the order.
        val marked = blocks.filter { it.heading && it.level > 0 }.map { it.level }
        val ranks = marked.distinct().sorted()
        // A rank used once at the very top is the title of the book; the chapters under it are still chapters.
        val bookTitle = if (ranks.size > 1 && marked.count { it == ranks[0] } == 1) 1 else 0
        for (block in blocks) {
            if (block.image != null) {
                pending.add(block.image)
                continue
            }
            val text = TextCleaner.normalize(block.text)
            if (text.none { it.isLetterOrDigit() }) continue
            val heading = block.heading || Headings.isHeading(text)
            SentenceSplitter.split(text).forEachIndexed { index, sentence ->
                val level = if (block.heading && block.level > 0) (ranks.indexOf(block.level) + 1 - bookTitle).coerceIn(1, 3) else 0
                result.add(Sentence(sentence, 1 + chars / PAGE_CHARS, paragraph = index == 0, heading = heading, figures = pending.toList(), level = level))
                pending.clear()
                chars += sentence.length + 1
            }
        }
        return withTrailingFigures(result, pending)
    }

    const val PAGE_CHARS = 1800

    private fun startsSentence(line: String): Boolean {
        val c = line[0]
        return c.isUpperCase() || c.isDigit() || c in SENTENCE_START
    }

    /**
     * Removes the book title, author or chapter name that is printed at the top or bottom of every page.
     * A line counts as such when the same words open or close at least three pages.
     */
    private fun dropRunningHeaders(pages: List<MutableList<TextCleaner.Line>>) {
        if (pages.size < 4) return
        fun key(line: TextCleaner.Line): String? {
            val text = line.text
            if (text.length > 70 || text.last() in ".!?…") return null
            return text.filter { it.isLetter() }.lowercase().takeIf { it.length >= 4 }
        }
        fun edges(lines: List<TextCleaner.Line>): List<Int> {
            val first = lines.indexOfFirst { it.figure == null }
            val last = lines.indexOfLast { it.figure == null }
            return if (first < 0) emptyList() else if (first == last) listOf(first) else listOf(first, last)
        }

        val counts = HashMap<String, Int>()
        for (lines in pages) for (i in edges(lines)) key(lines[i])?.let { counts[it] = (counts[it] ?: 0) + 1 }
        val bookWide = maxOf(3, pages.count { page -> page.any { it.figure == null } } * 3 / 10)
        val seen = HashSet<String>()
        for (lines in pages) {
            for (i in edges(lines).reversed()) {
                val k = key(lines[i]) ?: continue
                val count = counts[k] ?: 0
                if (count < 3) continue
                // Printed on a few pages only, it is a chapter name: its first appearance is the chapter's own title.
                if (count >= bookWide || !seen.add(k)) lines.removeAt(i)
            }
        }
    }

    private fun pageOf(offset: Int, pageStarts: IntArray): Int {
        var page = 1
        for (i in pageStarts.indices) {
            if (pageStarts[i] <= offset) page = i + 1
        }
        return page
    }
}

/** A run of sentences shown as one block of text. */
class Paragraph(val first: Int, val last: Int, val heading: Boolean, val indent: Boolean, private val starts: IntArray) {
    /** Offset of sentence [index] in the paragraph's text (sentences joined with single spaces). */
    fun offsetOf(index: Int): Int = starts[(index - first).coerceIn(0, starts.size - 1)]

    /** The sentence that the character at [offset] belongs to. */
    fun sentenceAt(offset: Int): Int {
        var i = starts.size - 1
        while (i > 0 && starts[i] > offset) i--
        return first + i
    }
}

object Paragraphs {
    /** Longer paragraphs are shown in pieces, so the screen never has to lay out a whole chapter at once. */
    const val MAX_CHARS = 1500

    fun group(sentences: List<Sentence>): List<Paragraph> {
        val result = ArrayList<Paragraph>()
        var first = 0
        while (first < sentences.size) {
            val head = sentences[first]
            val starts = ArrayList<Int>()
            starts.add(0)
            var length = head.text.length
            var last = first
            while (last + 1 < sentences.size) {
                val next = sentences[last + 1]
                if (next.paragraph || next.heading != head.heading || length + 1 + next.text.length > MAX_CHARS) break
                starts.add(length + 1)
                length += 1 + next.text.length
                last++
            }
            result.add(Paragraph(first, last, head.heading, indent = head.paragraph && !head.heading, starts = starts.toIntArray()))
            first = last + 1
        }
        return result
    }

    /** Index in [paragraphs] of the one that holds [sentence]. */
    fun indexOf(paragraphs: List<Paragraph>, sentence: Int): Int {
        var low = 0
        var high = paragraphs.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (paragraphs[mid].first <= sentence) low = mid else high = mid - 1
        }
        return low
    }
}

/** Finds the place of a sentence again after a book's text was split anew. */
object PositionMapper {
    fun map(old: List<String>, position: Int, new: List<Sentence>): Int {
        if (new.isEmpty() || old.isEmpty()) return 0
        val guess = (position.toLong() * new.size / old.size).toInt().coerceIn(0, new.size - 1)
        val probe = old.getOrNull(position)?.take(30) ?: return guess
        var best = -1
        for (i in new.indices) {
            if (probe in new[i].text && (best < 0 || kotlin.math.abs(i - guess) < kotlin.math.abs(best - guess))) best = i
        }
        return if (best >= 0) best else guess
    }
}

/** The reader's own corrections of where the stress of a word falls. */
object Stress {
    /** Written after the stressed vowel; the neural voice reads it as "the stress is here". */
    const val MARK = '\u0300'
    private const val VOWELS = "аъоуеиюяѝАЪОУЕИЮЯЍ"

    fun isVowel(c: Char): Boolean = c in VOWELS

    /** Positions in [word] of the vowels that can carry the stress. */
    fun vowels(word: String): List<Int> = word.indices.filter { isVowel(word[it]) }

    fun mark(word: String, index: Int): String = word.substring(0, index + 1) + MARK + word.substring(index + 1)

    private fun cyrillic(c: Char) = c in '\u0400'..'\u04FF'

    /** A letter of a word written in Latin letters (English and the like). */
    fun isLatin(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '\u00C0'..'\u024F'

    /** True when [word] is written in Latin letters. */
    fun isLatinWord(word: String): Boolean = word.isNotEmpty() && word.all { isLatin(it) }

    /** First and last position of the word around [offset] in [text] (Cyrillic or Latin), or null when there is none. */
    fun wordAt(text: String, offset: Int): IntRange? {
        fun kind(i: Int) = if (i !in text.indices) 0 else if (cyrillic(text[i])) 1 else if (isLatin(text[i])) 2 else 0
        var at = offset.coerceIn(0, maxOf(0, text.length - 1))
        if (kind(at) == 0 && kind(at - 1) != 0) at--
        val k = kind(at)
        if (k == 0) return null
        var start = at
        while (kind(start - 1) == k) start--
        var end = at
        while (kind(end + 1) == k) end++
        return start..end
    }

    /** The reading of a Latin word as the voice gives it ("тр+ешоулд") -> the plain word and the place of its stress. */
    fun parseReading(reading: String): Pair<String, Int?> {
        val at = reading.indexOf('+')
        val plain = reading.replace("+", "")
        return plain to (if (at in plain.indices && isVowel(plain[at])) at else null)
    }

    /**
     * Puts the stress mark into every word of [text] found in [corrections]
     * (lower-case word -> position of its stressed vowel). Words that already carry a mark are left alone.
     * A word in Latin letters is replaced by its reading in Bulgarian letters ([latinReading], '+' before the
     * stressed vowel) with the mark at the corrected place.
     */
    fun apply(text: String, corrections: Map<String, Int>, latinReading: ((String) -> String)? = null): String {
        if (corrections.isEmpty()) return text
        val out = StringBuilder(text.length + 8)
        var i = 0
        while (i < text.length) {
            val latin = latinReading != null && isLatin(text[i])
            if (!latin && !cyrillic(text[i])) {
                out.append(text[i++])
                continue
            }
            var end = i
            while (end < text.length && (if (latin) isLatin(text[end]) else cyrillic(text[end]))) end++
            val word = text.substring(i, end)
            val index = corrections[word.lowercase()]
            if (latin) {
                val said = if (index == null) null else parseReading(latinReading!!(word)).first
                out.append(if (said != null && index!! < said.length && isVowel(said[index]) && ' ' !in said) mark(said, index) else word)
            } else {
                val marked = end < text.length && (text[end] == MARK || text[end] == '\u0301')
                out.append(if (index != null && !marked && index < word.length) mark(word, index) else word)
            }
            i = end
        }
        return out.toString()
    }
}

class Chapter(val title: String, val start: Int)

/** The table of contents: every title found in the text starts a chapter. */
object Chapters {
    fun of(sentences: List<Sentence>): List<Chapter> {
        val result = ArrayList<Chapter>()
        var i = 0
        while (i < sentences.size) {
            if (!sentences[i].heading) {
                i++
                continue
            }
            // A title set on several lines ("ГЛАВА ПЪРВА" / "ГОСТ") is one chapter.
            val start = i
            val title = StringBuilder(sentences[i].text)
            while (i + 1 < sentences.size && sentences[i + 1].heading && title.length < 120) {
                i++
                title.append(if (title.last() in ".!?…:") " " else ". ").append(sentences[i].text)
            }
            result.add(Chapter(title.toString(), start))
            i++
        }
        return result
    }

    /** Index of the chapter that [sentence] is in, or -1 before the first title. */
    fun indexAt(chapters: List<Chapter>, sentence: Int): Int {
        var low = -1
        var high = chapters.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (chapters[mid].start <= sentence) low = mid else high = mid - 1
        }
        return low
    }

    /** First sentence after the chapter that [sentence] is in ([total] at the end of the book). */
    fun endOf(chapters: List<Chapter>, sentence: Int, total: Int): Int =
        chapters.getOrNull(indexAt(chapters, sentence) + 1)?.start ?: total
}

/** The reader's own "read X as Y": names, abbreviations and foreign words the voice gets wrong. */
object Replacements {
    /** [replacements] maps a lower-case word to what should be said instead. */
    fun apply(text: String, replacements: Map<String, String>): String {
        if (replacements.isEmpty()) return text
        val out = StringBuilder(text.length + 16)
        var i = 0
        while (i < text.length) {
            if (!text[i].isLetterOrDigit()) {
                out.append(text[i++])
                continue
            }
            var end = i
            while (end < text.length && text[end].isLetterOrDigit()) end++
            val word = text.substring(i, end)
            out.append(replacements[word.lowercase()] ?: word)
            i = end
        }
        return out.toString()
    }
}

/** Moving through a book by time, although it is kept as sentences. */
object Timing {
    /** About how many characters a voice says in a second at normal speed. */
    const val CHARS_PER_SECOND = 14f

    fun seconds(sentence: Sentence, rate: Float): Float = (sentence.text.length + 8) / (CHARS_PER_SECOND * rate)

    /** The sentence that was being read about [seconds] ago (or will be, for a negative value). */
    fun shifted(sentences: List<Sentence>, current: Int, seconds: Float, rate: Float): Int {
        if (sentences.isEmpty()) return 0
        var index = current.coerceIn(0, sentences.size - 1)
        var left = kotlin.math.abs(seconds)
        val step = if (seconds > 0) -1 else 1
        while (index + step in sentences.indices) {
            val passed = seconds(sentences[if (step < 0) index - 1 else index], rate)
            index += step
            left -= passed
            if (left <= 0) break
        }
        return index
    }

    /** Time needed to read sentences [from] until [to] (exclusive), in seconds. */
    fun duration(sentences: List<Sentence>, from: Int, to: Int, rate: Float): Float {
        var total = 0f
        for (i in from until minOf(to, sentences.size)) total += seconds(sentences[i], rate)
        return total
    }
}

object Search {
    /** Indices of the sentences that contain [query], whatever the letter case; at most [limit]. */
    fun find(sentences: List<Sentence>, query: String, limit: Int = 200): List<Int> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val result = ArrayList<Int>()
        for (i in sentences.indices) {
            if (sentences[i].text.contains(q, ignoreCase = true)) {
                result.add(i)
                if (result.size >= limit) break
            }
        }
        return result
    }
}
