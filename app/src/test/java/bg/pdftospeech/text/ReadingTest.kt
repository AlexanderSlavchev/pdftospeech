package bg.pdftospeech.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTest {
    private fun plan(vararg paragraphs: String): ReadingPlan =
        ReadingPlan(BookTextBuilder.fromBlocks(paragraphs.map { Block(it) }))

    @Test
    fun knowsWhatEverySentenceIs() {
        val plan = plan(
            "Глава първа",
            "ЗАВРЪЩАНЕТО НА ЦАРЯ",
            "Беше късна есен. Вятърът носеше листа.",
            "– Къде отиваш? – попита тя. Той не отговори.",
            "• мляко",
            "1. Първо се включва уредът.",
            "Фиг. 3. Схема на усилвателя. Вижда се входът.",
            "Бел. прев. Така е в оригинала.",
            "(Това го знаем от писмата му.)",
            "* * *",
            "Епилог",
        )
        val parts = plan.sentences.indices.associate { plan.sentences[it].text to plan.part(it) }
        fun part(start: String) = parts.entries.first { it.key.startsWith(start) }.value
        assertEquals(Part.TITLE, part("Глава първа"))
        assertEquals(Part.TITLE, part("ЗАВРЪЩАНЕТО"))
        assertEquals(Part.TEXT, part("Вятърът"))
        assertEquals(Part.DIALOGUE, part("– Къде"))
        assertEquals(Part.DIALOGUE, part("Той не отговори"))
        assertEquals(Part.LIST_ITEM, part("• мляко"))
        assertEquals(Part.LIST_ITEM, part("Първо се включва"))
        assertEquals(Part.CAPTION, part("Фиг. 3."))
        assertEquals(Part.CAPTION, part("Вижда се"))
        assertEquals(Part.NOTE, part("Бел. прев."))
        assertEquals(Part.ASIDE, part("(Това"))
        assertEquals(Part.TITLE, part("Епилог"))
        // A line of signs between two scenes, as a PDF gives it: a long pause and nothing said.
        val scenes = ReadingPlan(BookTextBuilder.build(listOf("\u2029Той си тръгна.\n\u2029* * *\n\u2029На сутринта валеше.\n")))
        val stars = scenes.sentences.indexOfFirst { it.text.none { c -> c.isLetterOrDigit() } }
        if (stars >= 0) {
            assertEquals(Part.BREAK, scenes.part(stars))
            assertEquals("", scenes.spoken(stars))
            assertTrue(scenes.delivery(stars).before >= 1000)
        }
    }

    @Test
    fun ranksTitles() {
        // By the words of the title, when the book says nothing itself.
        val guessed = plan("Глава 2", "1.1 Звукова вълна", "Текст.", "1.1.2 Честота", "Текст.", "ИЗВОДИ")
        assertEquals(listOf(1, 2, 0, 3, 0, 2), guessed.sentences.indices.map { guessed.level(it) })
        // By the book's own marks; one top title is the name of the book, so chapters keep the first rank.
        val marked = ReadingPlan(
            BookTextBuilder.fromBlocks(
                listOf(
                    Block("Звукът", heading = true, level = 1), Block("Вълни", heading = true, level = 2), Block("Текст."),
                    Block("Честота", heading = true, level = 3), Block("Текст."), Block("Уреди", heading = true, level = 2),
                ),
            ),
        )
        assertEquals(listOf(1, 1, 0, 2, 0, 1), marked.sentences.indices.map { marked.level(it) })
    }

    @Test
    fun pausesAndSlowsDownWhereAPersonWould() {
        val plan = plan("Увод", "Това е текст. Още текст.", "Нов абзац.", "Глава 1", "ИМЕТО НА ГЛАВАТА", "Текст.")
        val d = plan.sentences.indices.map { plan.delivery(it) }
        assertEquals(0, d[0].before) // nothing to wait for at the start of the book
        assertTrue(d[0].after >= 500 && d[0].rate < 1f)
        assertEquals(0, d[1].before) // the pause after the title is enough
        assertEquals(0, d[2].before) // inside a paragraph
        assertTrue(d[3].before in 200..400) // a new paragraph
        assertTrue(d[4].before >= 800) // a new chapter
        assertEquals(0, d[4].after) // its name follows at once…
        assertTrue(d[5].before in 100..300 && d[5].after >= 500) // …and then the stop
        assertEquals(Delivery.PLAIN.rate, d[6].rate, 0f)
    }

    @Test
    fun leavesOutWhatIsOnlyForTheEye() {
        val plan = plan(
            "ЗАВРЪЩАНЕТО НА ЦАРЯ",
            "Това твърди авторът¹, а и други[12]. Виж бележката*.",
            "• мляко",
            "Глава втора .......... 45",
            "Текст след съдържанието.",
            "1.2 Звукова вълна",
        )
        assertEquals("Завръщането на царя.", plan.spoken(0))
        assertEquals("Това твърди авторът, а и други.", plan.spoken(1))
        assertEquals("Виж бележката.", plan.spoken(2))
        assertEquals("мляко", plan.spoken(3))
        assertEquals("Глава втора.", plan.spoken(4))
        assertEquals("1 точка 2. Звукова вълна.", plan.spoken(6))
    }

    @Test
    fun takesTitlesFromTheSizeOfTheLetters() {
        val mark = TextCleaner.HEADING_MARK
        val page = "${mark}1Основи на\n${mark}1звука\n Звукът е вълна. Тя се движи.\n${mark}2Честота\n Честотата се мери в херци.\n"
        val sentences = BookTextBuilder.build(listOf(page))
        assertEquals(listOf("Основи на звука", "Звукът е вълна.", "Тя се движи.", "Честота", "Честотата се мери в херци."), sentences.map { it.text })
        assertEquals(listOf(1, 0, 0, 2, 0), sentences.map { it.level })
        assertEquals(listOf(true, false, false, true, false), sentences.map { it.heading })
    }
}
