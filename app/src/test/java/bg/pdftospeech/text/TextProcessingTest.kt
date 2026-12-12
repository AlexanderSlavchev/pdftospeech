package bg.pdftospeech.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextProcessingTest {

    @Test
    fun joinsLinesAndHyphenatedWords() {
        val raw = "Имало едно вре-\nме един цар, който\nживеел в голям дворец."
        assertEquals("Имало едно време един цар, който живеел в голям дворец.", TextCleaner.cleanPage(raw))
    }

    @Test
    fun joinsWordsBrokenWithATypographicHyphen() {
        assertEquals("слънцето изгрява над планината.", TextCleaner.cleanPage("слънцето изгрява над плани\u2010\nната."))
    }

    @Test
    fun keepsHyphenAfterPoAndNai() {
        assertEquals("Той беше по-добър и най-силен.", TextCleaner.cleanPage("Той беше по-\nдобър и най-\nсилен."))
    }

    @Test
    fun removesSoftHyphenAtLineEnd() {
        assertEquals("книгата", TextCleaner.cleanPage("кни\u00AD\nгата"))
    }

    @Test
    fun dropsPageNumberLines() {
        assertEquals("Първи ред. Втори ред.", TextCleaner.cleanPage("Първи ред.\n  12  \nВтори ред.\n— 13 —\n"))
    }

    @Test
    fun splitsOnSentenceEnd() {
        assertEquals(
            listOf("Валеше дъжд.", "Къде отиваш?", "Никъде!", "Той замълча…", "После тръгна."),
            SentenceSplitter.split("Валеше дъжд. Къде отиваш? Никъде! Той замълча… После тръгна."),
        )
    }

    @Test
    fun doesNotSplitOnInitialsAndAbbreviations() {
        assertEquals(
            listOf("Разказът е от Й. Йовков и проф. Иванов.", "Вж. стр. 5 за повече."),
            SentenceSplitter.split("Разказът е от Й. Йовков и проф. Иванов. Вж. стр. 5 за повече."),
        )
    }

    @Test
    fun doesNotSplitBeforeLowercase() {
        assertEquals(
            listOf("Купи хляб, сирене и т.н. от магазина."),
            SentenceSplitter.split("Купи хляб, сирене и т.н. от магазина."),
        )
    }

    @Test
    fun keepsClosingQuoteWithItsSentence() {
        assertEquals(
            listOf("„Ела тук!“", "— Идвам — каза тя."),
            SentenceSplitter.split("„Ела тук!“ — Идвам — каза тя."),
        )
    }

    @Test
    fun skipsFragmentsWithoutLetters() {
        assertEquals(listOf("Край на главата.", "Нова глава."), SentenceSplitter.split("Край на главата.\n* * *\nНова глава."))
    }

    @Test
    fun breaksVeryLongSentences() {
        val long = (1..200).joinToString(", ") { "дума$it" } + "."
        val parts = SentenceSplitter.split(long)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= SentenceSplitter.MAX_LENGTH })
        assertEquals(long.replace(" ", ""), parts.joinToString("").replace(" ", ""))
    }

    @Test
    fun buildsBookAcrossPages() {
        val pages = listOf(
            "Първа страница. Изречението продъл-\n1",
            "жава на втората страница. Тук е второто.\n2",
            "",
            "Четвърта страница.",
        )
        assertEquals(
            listOf(
                Sentence("Първа страница.", 1, paragraph = true),
                Sentence("Изречението продължава на втората страница.", 1),
                Sentence("Тук е второто.", 2),
                Sentence("Четвърта страница.", 4),
            ),
            BookTextBuilder.build(pages),
        )
    }

    @Test
    fun recognizesHeadings() {
        for (line in listOf("Глава първа", "ГЛАВА XII", "Част 2", "Глава 5. Бурята", "ЕПИЛОГ", "Пролог", "IV", "ЗАВРЪЩАНЕТО НА ЦАРЯ")) {
            assertTrue(line, Headings.isHeading(line))
        }
        for (line in listOf("Част от хората бяха дошли рано", "— ПОМОЩ!", "Той каза: НЕ.", "Глава", "Имало едно време един цар", "глава първа")) {
            assertFalse(line, Headings.isHeading(line))
        }
    }

    @Test
    fun headingBecomesItsOwnSentence() {
        val book = BookTextBuilder.build(listOf("Глава първа\nИмало едно време един цар. Той бил\nдобър.\nГлава втора\nМинали години."))
        assertEquals(listOf("Глава първа", "Имало едно време един цар.", "Той бил добър.", "Глава втора", "Минали години."), book.map { it.text })
        assertEquals(listOf(true, false, false, true, false), book.map { it.heading })
        assertEquals(listOf(true, true, false, true, true), book.map { it.paragraph })
    }

    @Test
    fun paragraphMarksStartParagraphsOnlyAfterAFinishedSentence() {
        val m = TextCleaner.PARAGRAPH_MARK
        // The reader marks the top of every page; the sentence that runs over the page break must stay whole.
        val book = BookTextBuilder.build(listOf("${m}Първо изречение. Второ\nизречение.\n${m}— Нов абзац — каза той и про-", "${m}дължи нататък.\n${m}Трети абзац."))
        assertEquals(listOf("Първо изречение.", "Второ изречение.", "— Нов абзац — каза той и продължи нататък.", "Трети абзац."), book.map { it.text })
        assertEquals(listOf(true, false, true, true), book.map { it.paragraph })
        assertEquals(listOf(1, 1, 1, 2), book.map { it.page })
    }

    @Test
    fun dropsRunningHeadersButKeepsChapterTitle() {
        val pages = (1..10).map { n ->
            val chapter = if (n <= 5) "ГЛАВА ПЪРВА" else "ГЛАВА ВТОРА"
            "$n ИВАН ВАЗОВ\n" + (if (n % 2 == 0) "$chapter\n" else "") + "Текст на страница номер $n.\nПод игото $n"
        }
        // Even pages: author on top, then the chapter name as the second line (not an edge) - kept as written.
        val text = BookTextBuilder.build(pages).map { it.text }
        assertFalse(text.any { "ВАЗОВ" in it })
        assertFalse(text.any { "Под игото" in it })
        assertEquals(10, text.count { it.startsWith("Текст на страница") })
    }

    @Test
    fun chapterNameRepeatedOnTopOfPagesIsReadOnce() {
        val pages = (1..20).map { n -> (if (n in 4..8) "БУРЯТА\n" else "") + "Текст на страница номер $n." }
        val text = BookTextBuilder.build(pages).map { it.text }
        assertEquals(1, text.count { it == "БУРЯТА" })
        assertEquals("БУРЯТА", text[3])
    }

    @Test
    fun groupsSentencesIntoParagraphs() {
        val s = listOf(
            Sentence("Заглавие", 1, paragraph = true, heading = true),
            Sentence("Едно.", 1, paragraph = true), Sentence("Две.", 1), Sentence("Три.", 1, paragraph = true),
        )
        val p = Paragraphs.group(s)
        assertEquals(listOf(0 to 0, 1 to 2, 3 to 3), p.map { it.first to it.last })
        assertTrue(p[0].heading)
        assertEquals(6, p[1].offsetOf(2))
        assertEquals(1, p[1].sentenceAt(5))
        assertEquals(2, p[1].sentenceAt(6))
        assertEquals(1, Paragraphs.indexOf(p, 2))
        assertEquals(2, Paragraphs.indexOf(p, 3))
        val long = Paragraphs.group(List(40) { Sentence("x".repeat(99) + ".", 1) })
        assertTrue(long.size > 1 && long.all { it.last - it.first < 15 })
    }

    @Test
    fun findsThePlaceAgainAfterResplitting() {
        val old = listOf("Глава първа Имало едно време един цар.", "Той бил добър.", "Минали години.")
        val new = listOf("Глава първа", "Имало едно време един цар.", "Той бил добър.", "Минали години.").map { Sentence(it, 1) }
        assertEquals(2, PositionMapper.map(old, 1, new))
        assertEquals(3, PositionMapper.map(old, 2, new))
    }

    @Test
    fun appliesStressCorrections() {
        val fixes = mapOf("вълна" to 4, "пара" to 1)
        assertEquals("Голяма вълна\u0300 заля брега. Па\u0300ра излизаше.", Stress.apply("Голяма вълна заля брега. Пара излизаше.", fixes))
        assertEquals("ВЪЛНА\u0300, вълнат", Stress.apply("ВЪЛНА, вълнат", fixes))
        assertEquals("въ\u0300лна", Stress.apply("въ\u0300лна", fixes)) // already marked by hand
        assertEquals(listOf(1, 4), Stress.vowels("вълна"))
        assertEquals(7..11, Stress.wordAt("Голяма вълна заля", 9))
        assertEquals(7..11, Stress.wordAt("Голяма вълна заля", 12))
        assertEquals(null, Stress.wordAt("1  2", 1))
        // Words in Latin letters: found under the finger, and said with the stress the reader chose.
        assertEquals(4..12, Stress.wordAt("При threshold от", 6))
        val reading = { word: String -> if (word.lowercase() == "threshold") "тр+ешоулд" else "ф+еб ф+илтър" }
        assertEquals("трешоулд" to 2, Stress.parseReading("тр+ешоулд"))
        assertEquals(
            "При трешо\u0300улд, FabFilter и трешо\u0300улд.",
            Stress.apply("При threshold, FabFilter и Threshold.", mapOf("threshold" to 4, "fabfilter" to 1), reading),
        )
    }

    /** What Tesseract really returned for a tilted, unevenly lit photo of a book page. */
    @Test
    fun buildsABookFromRecognizedText() {
        val recognized = javaClass.getResource("/ocr_photo_page.txt")!!.readText()
        val book = BookTextBuilder.build(listOf(TextCleaner.fromRecognized(recognized)))
        val text = book.map { it.text }
        assertTrue(text.toString(), "Никой не знаел откъде идва, нито какво търси в тези далечни земи." in text)
        assertTrue("Всяка сутрин той излизал на балкона и гледал как слънцето изгрява над долината, а птиците запявали своите песни." in text)
        assertTrue("— Какъв хубав ден!" in text)
        assertTrue("— казвал си той и се усмихвал." in text)
        assertTrue("paragraphs: ${book.count { it.paragraph }}", book.count { it.paragraph } in 6..12)
    }
}
