package bg.pdftospeech.figures

/** A rectangle on a page, in the units of whoever made it (pixels of a picture, points of a PDF page). */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    fun contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom
    fun scaled(by: Float): Box = Box(left * by, top * by, right * by, bottom * by)
}

/**
 * Finds the illustrations, diagrams and ruled tables on a page: whatever is drawn on it and is not text.
 * It gets a small black-and-white picture of the page and the places of its text; what stays after the
 * text is taken away and holds together in a patch of some size is a figure.
 */
object FigureFinder {
    private const val CELL = 4

    /**
     * @param ink the page as [width] x [height] dots, row after row; true where something is drawn
     * @param text boxes of the words or lines of text, in the same dots
     * @return the figures from top to bottom
     */
    fun find(ink: BooleanArray, width: Int, height: Int, text: List<Box>): List<Box> {
        if (width < 40 || height < 40) return emptyList()
        val cols = (width + CELL - 1) / CELL
        val rows = (height + CELL - 1) / CELL
        val drawn = ink.copyOf()
        for (box in text) {
            val x0 = (box.left.toInt() - 1).coerceIn(0, width - 1)
            val x1 = (box.right.toInt() + 1).coerceIn(0, width - 1)
            val y0 = (box.top.toInt() - 1).coerceIn(0, height - 1)
            val y1 = (box.bottom.toInt() + 1).coerceIn(0, height - 1)
            for (y in y0..y1) java.util.Arrays.fill(drawn, y * width + x0, y * width + x1 + 1, false)
        }
        val counts = IntArray(cols * rows)
        for (y in 0 until height) {
            val row = (y / CELL) * cols
            for (x in 0 until width) if (drawn[y * width + x]) counts[row + x / CELL]++
        }
        val on = BooleanArray(cols * rows) { counts[it] >= 2 }

        // Patches of drawn cells; cells up to two apart belong together, so dashed lines and hatching hold.
        class Patch(var left: Int, var top: Int, var right: Int, var bottom: Int, var cells: Int) {
            val w get() = right - left + 1
            val h get() = bottom - top + 1
            fun near(o: Patch, gap: Int) = o.left <= right + gap && o.right >= left - gap && o.top <= bottom + gap && o.bottom >= top - gap
            fun add(o: Patch) {
                left = minOf(left, o.left); top = minOf(top, o.top); right = maxOf(right, o.right); bottom = maxOf(bottom, o.bottom)
                cells += o.cells
            }
        }
        val patches = ArrayList<Patch>()
        val seen = BooleanArray(cols * rows)
        val queue = IntArray(cols * rows)
        for (start in on.indices) {
            if (!on[start] || seen[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            seen[start] = true
            val patch = Patch(start % cols, start / cols, start % cols, start / cols, 0)
            while (head < tail) {
                val cell = queue[head++]
                val cx = cell % cols
                val cy = cell / cols
                patch.cells++
                if (cx < patch.left) patch.left = cx
                if (cx > patch.right) patch.right = cx
                if (cy < patch.top) patch.top = cy
                if (cy > patch.bottom) patch.bottom = cy
                for (ny in maxOf(0, cy - 2)..minOf(rows - 1, cy + 2)) {
                    for (nx in maxOf(0, cx - 2)..minOf(cols - 1, cx + 2)) {
                        val next = ny * cols + nx
                        if (on[next] && !seen[next]) {
                            seen[next] = true
                            queue[tail++] = next
                        }
                    }
                }
            }
            patches.add(patch)
        }

        fun bigEnough(p: Patch): Boolean {
            val w = p.w.toFloat() / cols
            val h = p.h.toFloat() / rows
            if (w < 0.12f || h < 0.05f || w * h < 0.012f) return false
            val fill = p.cells.toFloat() / (p.w * p.h)
            if (fill < 0.03f) return false
            if (w * h > 0.7f && fill < 0.15f) return false // a frame around the whole page
            // The dark edge of a photographed page, the gutter of a book, a shadow.
            val atSide = p.left == 0 || p.right == cols - 1
            val atEnd = p.top == 0 || p.bottom == rows - 1
            if ((atSide || atEnd) && minOf(w, h) < 0.15f) return false
            if (atSide && h > 0.85f || atEnd && w > 0.85f) return false
            return true
        }
        val figures = patches.filter(::bigEnough).toMutableList()
        // Small pieces next to a figure (a legend, an arrow, a label that was not read as text) are part of it.
        for (patch in patches) {
            if (patch in figures) continue
            figures.firstOrNull { it.near(patch, 3) && patch.w <= it.w && patch.h <= it.h }?.add(patch)
        }
        var merged = true
        while (merged) {
            merged = false
            loop@ for (i in figures.indices) {
                for (j in i + 1 until figures.size) {
                    if (figures[i].near(figures[j], 2)) {
                        figures[i].add(figures[j])
                        figures.removeAt(j)
                        merged = true
                        break@loop
                    }
                }
            }
        }

        // A frame with running text inside (a note, a quotation in a box) is text, not a picture. Lines of
        // text are counted with the space between them, so a block of text fills its frame.
        val covered = BooleanArray(cols * rows)
        for (box in text) {
            val grow = box.height / 2
            val x0 = (box.left / CELL).toInt().coerceIn(0, cols - 1)
            val x1 = (box.right / CELL).toInt().coerceIn(0, cols - 1)
            val y0 = ((box.top - grow) / CELL).toInt().coerceIn(0, rows - 1)
            val y1 = ((box.bottom + grow) / CELL).toInt().coerceIn(0, rows - 1)
            for (y in y0..y1) java.util.Arrays.fill(covered, y * cols + x0, y * cols + x1 + 1, true)
        }
        return figures.filter { p ->
            var textCells = 0
            for (y in p.top..p.bottom) for (x in p.left..p.right) if (covered[y * cols + x]) textCells++
            if (textCells < 0.5f * p.w * p.h) return@filter true
            // Full of text: a table if it is ruled inside as well, otherwise a frame around a piece of text.
            var inside = 0
            for (y in p.top + 2..p.bottom - 2) for (x in p.left + 2..p.right - 2) if (on[y * cols + x]) inside++
            inside >= (p.w + p.h) / 2
        }.sortedBy { it.top }.map { p ->
            Box(
                maxOf(0, (p.left - 1) * CELL).toFloat(),
                maxOf(0, (p.top - 1) * CELL).toFloat(),
                minOf(width, (p.right + 2) * CELL).toFloat(),
                minOf(height, (p.bottom + 2) * CELL).toFloat(),
            )
        }
    }

    /** A line of text on the page, for [withLabels]. */
    class TextLine(val box: Box, val text: String)

    private val caption = Regex("""^(фиг|рис|табл|схема|диагр|граф|карта|снимка|илюстр|обр|прил|fig|tab)""", RegexOption.IGNORE_CASE)

    /**
     * A figure grown to take in the short lines of text right above or below it: the name of an axis, a
     * legend. They belong to the drawing and make no sense read aloud. Captions ("Фиг. 2. …") stay text.
     */
    fun withLabels(figure: Box, lines: List<TextLine>, pageHeight: Float): Box {
        var box = figure
        val gap = pageHeight * 0.035f
        val slack = pageHeight * 0.006f
        repeat(3) {
            for (line in lines) {
                val l = line.box
                val beside = l.top - box.bottom in -slack..gap || box.top - l.bottom in -slack..gap
                if (!beside || l.left < box.left - slack || l.right > box.right + slack || l.width > 0.6f * box.width) continue
                if (caption.containsMatchIn(line.text.trim())) continue
                box = Box(box.left, minOf(box.top, l.top), box.right, maxOf(box.bottom, l.bottom))
            }
        }
        return box
    }
}
