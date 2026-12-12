package bg.pdftospeech.text

import org.junit.Assert.assertEquals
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
                Sentence("Първа страница.", 1),
                Sentence("Изречението продължава на втората страница.", 1),
                Sentence("Тук е второто.", 2),
                Sentence("Четвърта страница.", 4),
            ),
            BookTextBuilder.build(pages),
        )
    }
}
