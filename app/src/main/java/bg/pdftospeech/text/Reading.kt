package bg.pdftospeech.text

/** What a sentence is in the book; a reader says each of these in its own way. */
enum class Part { TITLE, SUBTITLE, SMALL_TITLE, CAPTION, NOTE, LIST_ITEM, DIALOGUE, ASIDE, BREAK, TEXT }

/**
 * How one sentence is said, next to the voice's general settings: silence [before] and [after] it in
 * milliseconds, tempo ([rate], 1 = as set), the voice lower or higher ([pitch], semitones), how much the
 * melody moves ([intonation]) and how strongly it is spoken ([energy]).
 */
data class Delivery(
    val before: Int = 0,
    val after: Int = 0,
    val rate: Float = 1f,
    val pitch: Float = 0f,
    val intonation: Float = 1f,
    val energy: Float = 1f,
) {
    companion object {
        val PLAIN = Delivery()
    }
}

/**
 * Reads a book the way a person would who looks at the page first: knows which lines are titles and of what
 * rank, which paragraphs are speech of the characters, items of a list, notes, captions or asides, and from
 * that decides where to stop for a moment, where to slow down and where to lower the voice.
 */
class ReadingPlan(val sentences: List<Sentence>) {
    private val parts = Array(sentences.size) { Part.TEXT }

    /** For the sentences of a title: its rank, 1 to 3. */
    private val levels = IntArray(sentences.size)

    init {
        val explicit = sentences.any { it.heading && it.level > 0 }
        val chapters = sentences.any { it.heading && Headings.isChapter(it.text) }
        var paragraphPart = Part.TEXT
        for ((i, s) in sentences.withIndex()) {
            if (s.heading) {
                val previous = if (i > 0 && sentences[i - 1].heading) levels[i - 1] else 0
                val numbers = SECTION.find(s.text)?.groupValues?.get(1)?.split('.')?.size ?: 0
                val level = when {
                    s.level > 0 -> s.level
                    Headings.isChapter(s.text) -> 1
                    numbers > 0 -> minOf(3, maxOf(numbers, if (chapters || explicit) 2 else 1))
                    previous > 0 -> previous // the name of the chapter under "Глава първа"
                    chapters || explicit -> 2
                    else -> 1
                }
                levels[i] = level
                parts[i] = when (level) {
                    1 -> Part.TITLE
                    2 -> Part.SUBTITLE
                    else -> Part.SMALL_TITLE
                }
                paragraphPart = Part.TEXT
                continue
            }
            val text = s.text
            if (text.none { it.isLetterOrDigit() }) {
                parts[i] = Part.BREAK
                continue
            }
            val starts = s.paragraph || i == 0 || sentences[i - 1].heading
            if (starts) {
                paragraphPart = when {
                    CAPTION.containsMatchIn(text) -> Part.CAPTION
                    NOTE.containsMatchIn(text) -> Part.NOTE
                    DIALOGUE.containsMatchIn(text) -> Part.DIALOGUE
                    LIST.containsMatchIn(text) -> Part.LIST_ITEM
                    else -> Part.TEXT
                }
            }
            parts[i] = if (paragraphPart == Part.TEXT && text.startsWith("(") && ASIDE_END.containsMatchIn(text)) Part.ASIDE else paragraphPart
        }
    }

    fun part(index: Int): Part = parts.getOrElse(index) { Part.TEXT }

    /** Rank of the title that sentence [index] belongs to (1 the highest), 0 for other sentences. */
    fun level(index: Int): Int = levels.getOrElse(index) { 0 }

    private fun startsParagraph(i: Int) = i == 0 || sentences[i].paragraph || sentences[i - 1].heading != sentences[i].heading

    fun delivery(index: Int): Delivery {
        if (index !in sentences.indices) return Delivery.PLAIN
        val part = parts[index]
        val first = startsParagraph(index) || (sentences[index].heading && levels[index] != levels.getOrElse(index - 1) { 0 })
        val titleGoesOn = index + 1 < sentences.size && sentences[index + 1].heading && levels[index + 1] == levels[index]
        val titleBefore = index > 0 && sentences[index - 1].heading
        fun before(ms: Int) = if (index == 0) 0 else if (first) ms else 0
        return when (part) {
            Part.TITLE -> Delivery(
                before = if (titleBefore && levels[index - 1] == 1) 200 else before(900), after = if (titleGoesOn) 0 else 650,
                rate = 0.92f, pitch = -0.4f, energy = 1.05f,
            )
            Part.SUBTITLE -> Delivery(
                before = if (titleBefore) 250 else before(650), after = if (titleGoesOn) 0 else 450, rate = 0.95f, pitch = -0.2f,
            )
            Part.SMALL_TITLE -> Delivery(before = if (titleBefore) 200 else before(450), after = if (titleGoesOn) 0 else 350, rate = 0.97f)
            Part.CAPTION -> Delivery(before = before(450), after = if (endsParagraph(index)) 450 else 0, rate = 0.97f, pitch = -0.5f, intonation = 0.9f)
            Part.NOTE -> Delivery(
                before = before(350), after = if (endsParagraph(index)) 350 else 0,
                rate = 1.04f, pitch = -1f, intonation = 0.85f, energy = 0.92f,
            )
            Part.LIST_ITEM -> Delivery(before = before(300))
            Part.DIALOGUE -> Delivery(before = before(180), intonation = 1.12f)
            Part.ASIDE -> Delivery(before = before(280), rate = 1.04f, pitch = -0.8f, intonation = 0.9f)
            Part.BREAK -> Delivery(before = 1200)
            Part.TEXT -> Delivery(before = if (titleBefore) 0 else before(280))
        }
    }

    private fun endsParagraph(i: Int) = i + 1 >= sentences.size || sentences[i + 1].paragraph || sentences[i + 1].heading

    /** Sentence [index] as it is handed to the voice: without the marks that are for the eye only. */
    fun spoken(index: Int): String {
        if (index !in sentences.indices) return ""
        var text = sentences[index].text
        val part = parts[index]
        if (part == Part.BREAK) return ""
        text = LEADERS.replace(text, "")
        text = FOOTNOTE_MARK.replace(text, "")
        if (part == Part.LIST_ITEM) text = BULLET.replace(text, "")
        if (sentences[index].heading) {
            // "1.2.3 Title": said as a number of a section, with a stop before the title itself.
            text = SECTION.replace(text) { m ->
                val numbers = m.groupValues[1].split('.')
                if (numbers.size == 1) m.value else numbers.joinToString(" точка ") + ". "
            }
            // A title set in capitals is still words, not abbreviations to spell out.
            val letters = text.filter { it.isLetter() }
            if (letters.length >= 4 && letters.all { it.isUpperCase() } && text.split(' ').size > 1) {
                text = text.lowercase().replaceFirstChar { it.uppercaseChar() }
            }
            // A full stop makes the voice end the title instead of leaving it hanging.
            val last = text.trimEnd().lastOrNull()
            if (last != null && last.isLetterOrDigit()) text = text.trimEnd() + "."
        }
        return text.ifBlank { sentences[index].text }
    }

    private companion object {
        val SECTION = Regex("""^(\d{1,3}(?:\.\d{1,3}){0,3})\.?\s+(?=\p{L})""")
        val CAPTION = Regex("""^(?:Фиг|Фигура|Табл|Таблица|Схема|Снимка|Графика|Диаграма|Илюстрация|Карта|Fig|Figure|Table)\.?\s*\d""", RegexOption.IGNORE_CASE)
        val NOTE = Regex("""^(?:\(?Бел\.|\(?Бележка|\(?Забележка|\*+\s?\p{L}|[¹²³⁴⁵⁶⁷⁸⁹⁰]+\s?\p{L}|\[\d{1,3}\]\s?\p{L})""")
        val DIALOGUE = Regex("""^[–—―\-]\s?\p{L}""")
        val LIST = Regex("""^(?:[•·▪■□●○◦‣➢➤✓✔►▶]\s?|\(?\d{1,2}[.)](?:\s+(?=\p{L})|$)|\(?[a-zа-я]\)\s+(?=\p{L}))""")
        val BULLET = Regex("""^[•·▪■□●○◦‣➢➤✓✔►▶]\s?""")
        val ASIDE_END = Regex("""\)[.!?…]?$""")

        /** The dots that lead to a page number in a table of contents, with the number. */
        val LEADERS = Regex("""\s*(?:\.\s?){4,}\s*\d{0,4}\s*$""")

        /** Marks that send the eye to a footnote: a raised number, "[12]", an asterisk after a word. */
        val FOOTNOTE_MARK = Regex("""(?<=[\p{L}»“”".,!?)])(?:[¹²³⁴⁵⁶⁷⁸⁹⁰]+|\[\d{1,3}\]|\*+(?=[\s.,;:!?)]|$))""")
    }
}
