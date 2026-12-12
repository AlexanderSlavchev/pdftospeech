package bg.pdftospeech.figures

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FigureFinderTest {
    private val width = 480
    private val height = 680

    private class Page(val width: Int, val height: Int) {
        val ink = BooleanArray(width * height)
        val text = ArrayList<Box>()
        fun fill(x0: Int, y0: Int, x1: Int, y1: Int) {
            for (y in y0..y1) for (x in x0..x1) ink[y * width + x] = true
        }
        fun frame(x0: Int, y0: Int, x1: Int, y1: Int) {
            fill(x0, y0, x1, y0); fill(x0, y1, x1, y1); fill(x0, y0, x0, y1); fill(x1, y0, x1, y1)
        }
        /** Lines of text, 8 dots high and 14 apart, as words with gaps. */
        fun paragraph(x0: Int, y0: Int, x1: Int, lines: Int) {
            for (line in 0 until lines) {
                val top = y0 + line * 14
                var x = x0
                while (x + 30 <= x1) {
                    fill(x, top, x + 30, top + 8)
                    text.add(Box(x.toFloat(), top.toFloat(), x + 30f, top + 8f))
                    x += 36
                }
            }
        }
        fun find() = FigureFinder.find(ink, width, height, text)
    }

    @Test
    fun plainTextHasNoFigures() {
        val page = Page(width, height)
        page.paragraph(40, 40, 440, 40)
        page.fill(40, 30, 440, 30) // a rule under the running header
        page.fill(230, 650, 250, 658) // the page number, not known as text
        assertEquals(emptyList<Box>(), page.find())
    }

    @Test
    fun findsADiagramBetweenParagraphs() {
        val page = Page(width, height)
        page.paragraph(40, 40, 440, 12)
        // Axes, a curve drawn in dashes and two labels the reader of the text knows about.
        page.fill(100, 240, 100, 400)
        page.fill(100, 400, 380, 400)
        for (i in 0 until 260 step 8) page.fill(105 + i, 390 - i / 2, 108 + i, 391 - i / 2)
        page.fill(60, 300, 90, 308)
        page.text.add(Box(60f, 300f, 90f, 308f))
        page.fill(220, 410, 260, 418)
        page.text.add(Box(220f, 410f, 260f, 418f))
        page.paragraph(40, 450, 440, 12)
        val figures = page.find()
        assertEquals(1, figures.size)
        val figure = figures[0]
        assertTrue("$figure", figure.left in 85f..100f && figure.right in 380f..395f && figure.top in 225f..262f && figure.bottom in 400f..415f)
    }

    @Test
    fun findsAPhotographAndKeepsFramedTextAsText() {
        val page = Page(width, height)
        page.paragraph(40, 40, 440, 5)
        page.fill(120, 140, 360, 300) // a photograph
        page.paragraph(40, 330, 440, 5)
        // A note in a box: running text with a line around it.
        page.frame(40, 430, 440, 560)
        page.paragraph(52, 442, 430, 8)
        val figures = page.find()
        assertEquals(1, figures.size)
        assertTrue("${figures[0]}", figures[0].top in 130f..140f && figures[0].bottom in 300f..310f)
    }

    @Test
    fun aRuledTableIsAFigureAndPageEdgesAreNot() {
        val page = Page(width, height)
        page.paragraph(40, 40, 440, 6)
        // Three columns, five rows, a short word in each cell.
        for (row in 0..5) page.fill(60, 180 + row * 30, 420, 180 + row * 30)
        for (column in 0..3) page.fill(60 + column * 120, 180, 60 + column * 120, 330)
        for (row in 0 until 5) for (column in 0 until 3) {
            val x = 75 + column * 120
            val y = 191 + row * 30
            page.fill(x, y, x + 30, y + 8)
            page.text.add(Box(x.toFloat(), y.toFloat(), x + 30f, y + 8f))
        }
        // The shadow in the gutter of a photographed book and the table it lies on.
        page.fill(0, 0, 14, height - 1)
        page.fill(0, height - 20, width - 1, height - 1)
        val figures = page.find()
        assertEquals(1, figures.size)
        assertTrue("${figures[0]}", figures[0].top in 165f..180f && figures[0].bottom in 330f..345f && figures[0].left in 45f..60f)
    }

    /** Pages of a printed textbook: a photograph, a line diagram with labels, a ruled table, a note in a frame. */
    private fun figuresOnPage(number: Int): List<Box> {
        // A grey picture of the page, 480 dots wide, in the plain PGM format.
        val bytes = java.util.zip.GZIPInputStream(javaClass.getResourceAsStream("/figure_page$number.pgm.gz")).readBytes()
        var at = 0
        fun token(): String {
            while (bytes[at].toInt().toChar().isWhitespace()) at++
            val start = at
            while (!bytes[at].toInt().toChar().isWhitespace()) at++
            return String(bytes, start, at - start)
        }
        assertEquals("P5", token())
        val width = token().toInt()
        val height = token().toInt()
        token()
        at++
        val ink = BooleanArray(width * height) { (bytes[at + it].toInt() and 0xFF) < 235 }
        val words = javaClass.getResourceAsStream("/figure_page$number.words")!!.bufferedReader().readLines().filter { it.isNotBlank() }.map { line ->
            val (left, top, right, bottom) = line.split(' ').map { it.toFloat() }
            Box(left, top, right, bottom)
        }
        return FigureFinder.find(ink, width, height, words)
    }

    @Test
    fun findsTheFiguresOfARealPage() {
        val first = figuresOnPage(1)
        assertEquals("$first", 1, first.size) // the photograph
        assertTrue("$first", first[0].top in 240f..256f && first[0].bottom in 418f..434f && first[0].left in 100f..112f && first[0].right in 366f..380f)

        val second = figuresOnPage(2)
        assertEquals("$second", 2, second.size) // the diagram with its labels, then the table
        assertTrue("$second", second[0].top in 40f..58f && second[0].bottom in 208f..236f && second[0].left in 105f..120f)
        assertTrue("$second", second[1].top in 418f..430f && second[1].bottom in 535f..548f)

        assertEquals(emptyList<Box>(), figuresOnPage(3)) // the framed note is text
    }

    @Test
    fun seesPaleLinesButNotShadows() {
        val width = 120
        val height = 80
        // A page that gets darker towards one side (a shadow), with one thin pale line across it.
        val light = IntArray(width * height) { 250 - (it % width) / 2 }
        for (x in 10 until 110) light[40 * width + x] -= 50
        val ink = PageInk.darkerThanAround(light, width, height)
        assertEquals(100, ink.count { it })
        assertTrue((10 until 110).all { ink[40 * width + it] })
    }
}
