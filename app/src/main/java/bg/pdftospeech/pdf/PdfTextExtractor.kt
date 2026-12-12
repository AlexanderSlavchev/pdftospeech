package bg.pdftospeech.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import bg.pdftospeech.figures.Box
import bg.pdftospeech.figures.FigureFinder
import bg.pdftospeech.figures.PageInk
import bg.pdftospeech.text.TextCleaner
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.StringWriter
import kotlin.coroutines.coroutineContext

/** A word of a PDF page: where it stands in the page's text and on the page itself (in points, from the top left). */
class PdfWord(
    val offset: Int,
    val length: Int,
    val box: Box,
    val startsLine: Boolean,
    /** Size of the letters in points, and whether they are bold. */
    val size: Float = 0f,
    val bold: Boolean = false,
)

/** The raw text of every page of a PDF, and its words with their places. */
class PdfText(val pages: MutableList<String>, val words: List<List<PdfWord>>)

class PdfTextExtractor(private val context: Context) {

    /** Writes the text of one page at a time and notes where every word is. */
    private class Stripper : PDFTextStripper() {
        var writer = StringWriter()
        var words = ArrayList<PdfWord>()
        private var lineStart = true

        fun page(document: PDDocument, number: Int): String {
            writer = StringWriter()
            words = ArrayList()
            lineStart = true
            startPage = number
            endPage = number
            writeText(document, writer)
            return writer.toString()
        }

        override fun writeString(text: String, textPositions: List<TextPosition>) {
            val before = writer.buffer.length
            super.writeString(text, textPositions)
            if (textPositions.isNotEmpty()) {
                var left = Float.MAX_VALUE
                var top = Float.MAX_VALUE
                var right = -Float.MAX_VALUE
                var bottom = -Float.MAX_VALUE
                var letters = 0f
                var boldLetters = 0
                for (p in textPositions) {
                    letters = maxOf(letters, p.fontSizeInPt)
                    if (isBold(p)) boldLetters++
                    val size = maxOf(p.heightDir, p.fontSizeInPt * 0.75f)
                    left = minOf(left, p.xDirAdj)
                    right = maxOf(right, p.xDirAdj + p.widthDirAdj)
                    top = minOf(top, p.yDirAdj - size)
                    bottom = maxOf(bottom, p.yDirAdj + size * 0.3f)
                }
                words.add(
                    PdfWord(
                        before, writer.buffer.length - before, Box(left, top, right, bottom), lineStart,
                        size = letters, bold = boldLetters * 2 > textPositions.size,
                    ),
                )
            }
            lineStart = false
        }

        private val boldFonts = HashMap<Any, Boolean>()

        private fun isBold(p: TextPosition): Boolean {
            val font = p.font ?: return false
            return boldFonts.getOrPut(font) {
                try {
                    val name = font.name.orEmpty().lowercase()
                    val descriptor = font.fontDescriptor
                    BOLD_NAMES.any { it in name } || (descriptor != null && (descriptor.isForceBold || descriptor.fontWeight >= 600f))
                } catch (e: Exception) {
                    false
                }
            }
        }

        override fun writeLineSeparator() {
            super.writeLineSeparator()
            lineStart = true
        }
    }

    /**
     * Reads the text layer of the PDF at [uri]: the raw text of every page.
     * Pages without text are scanned images; their text has to be recognized.
     */
    suspend fun extract(uri: Uri, onProgress: (page: Int, total: Int) -> Unit): PdfText =
        withContext(Dispatchers.IO) {
            PDFBoxResourceLoader.init(context.applicationContext)
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot open $uri")
            input.use { stream ->
                PDDocument.load(stream, MemoryUsageSetting.setupTempFileOnly()).use { document ->
                    val total = document.numberOfPages
                    val stripper = Stripper().apply {
                        sortByPosition = true
                        // Lets the text builder know where the paragraphs of the page start.
                        paragraphStart = TextCleaner.PARAGRAPH_MARK.toString()
                    }
                    val pages = ArrayList<String>(total)
                    val words = ArrayList<List<PdfWord>>(total)
                    for (page in 1..total) {
                        coroutineContext.ensureActive()
                        pages.add(stripper.page(document, page))
                        words.add(stripper.words)
                        onProgress(page, total)
                    }
                    markTitles(pages, words)
                    PdfText(pages, words)
                }
            }
        }

    /**
     * Finds the lines set as titles (larger letters than the running text, or short lines all in bold) and puts
     * [TextCleaner.HEADING_MARK] with their rank in front of them. The places of the words are moved along.
     */
    private fun markTitles(pages: MutableList<String>, words: MutableList<List<PdfWord>>) {
        class TextLine(val page: Int, val first: Int, val last: Int, val size: Float, val bold: Boolean, val chars: Int)
        val lines = ArrayList<TextLine>()
        val sizes = HashMap<Int, Int>() // size in half points -> how many characters are set in it
        for ((page, list) in words.withIndex()) {
            var first = 0
            while (first < list.size) {
                var last = first
                while (last + 1 < list.size && !list[last + 1].startsLine) last++
                val part = list.subList(first, last + 1)
                val chars = part.sumOf { it.length }
                // The size of a line is that of most of its letters: one large initial does not make a title.
                val size = part.groupBy { Math.round(it.size * 2) }.maxByOrNull { g -> g.value.sumOf { it.length } }?.key ?: 0
                sizes[size] = (sizes[size] ?: 0) + chars
                lines.add(TextLine(page, first, last, size / 2f, part.all { it.bold }, chars))
                first = last + 1
            }
        }
        val body = (sizes.maxByOrNull { it.value }?.key ?: return) / 2f
        if (body <= 0f) return
        fun text(line: TextLine): String {
            val list = words[line.page]
            return pages[line.page].substring(list[line.first].offset, list[line.last].offset + list[line.last].length).trim()
        }
        fun candidate(line: TextLine): Boolean {
            if (line.chars < 2 || line.chars > 120) return false
            val t = text(line)
            if (t.none { it.isLetter() }) return false
            if (line.size >= body * 1.12f) return true
            return line.bold && line.size >= body * 0.98f && t.length <= 80 && t.last() !in ".,;:"
        }
        val titles = lines.filter(::candidate)
        // A book where a large part of the lines look like titles is set in some way these rules do not understand.
        if (titles.isEmpty() || titles.sumOf { it.chars } * 6 > lines.sumOf { it.chars }) return
        // Larger letters, higher rank; bold lines of the size of the text come last.
        val large = titles.filter { it.size >= body * 1.12f }.map { Math.round(it.size * 2) }.distinct().sortedDescending()
        fun rank(line: TextLine): Int =
            if (line.size >= body * 1.12f) minOf(3, large.indexOf(Math.round(line.size * 2)) + 1) else minOf(3, large.size + 1)
        for (page in pages.indices) {
            val here = titles.filter { it.page == page }.sortedBy { it.first }
            if (here.isEmpty()) continue
            val list = words[page]
            val text = StringBuilder(pages[page])
            val moved = ArrayList<PdfWord>(list.size)
            var shift = 0
            var next = 0
            for ((index, word) in list.withIndex()) {
                if (next < here.size && here[next].first == index) {
                    text.insert(word.offset + shift, TextCleaner.HEADING_MARK.toString() + rank(here[next]))
                    shift += 2
                    next++
                }
                moved.add(PdfWord(word.offset + shift, word.length, word.box, word.startsLine, word.size, word.bold))
            }
            pages[page] = text.toString()
            words[page] = moved
        }
    }

    /**
     * Looks at every page of the PDF (except those in [skip]) for illustrations, diagrams and tables. Each
     * one is saved as a picture in [directory] and a line with its name is put into the page's text at its
     * place; the words that are part of it (labels of a diagram, cells of a table) are taken out of the text.
     */
    suspend fun addFigures(uri: Uri, text: PdfText, skip: Set<Int>, directory: File, onProgress: (page: Int, total: Int) -> Unit) =
        withContext(Dispatchers.IO) {
            val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return@withContext
            descriptor.use {
                PdfRenderer(descriptor).use { renderer ->
                    val total = minOf(renderer.pageCount, text.pages.size)
                    for (index in 0 until total) {
                        coroutineContext.ensureActive()
                        if (index !in skip) {
                            try {
                                renderer.openPage(index).use { page -> text.pages[index] = withFigures(page, index, text.pages[index], text.words[index], directory) }
                            } catch (e: OutOfMemoryError) {
                                // This page stays without its pictures.
                            } catch (e: RuntimeException) {
                                // The same when the page cannot be drawn.
                            }
                        }
                        onProgress(index + 1, total)
                    }
                }
            }
        }

    private fun draw(page: PdfRenderer.Page, width: Int): Bitmap {
        val height = (width.toLong() * page.height / maxOf(1, page.width)).toInt().coerceIn(1, width * 4)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return bitmap
    }

    private fun withFigures(page: PdfRenderer.Page, index: Int, raw: String, words: List<PdfWord>, directory: File): String {
        val small = draw(page, PageInk.WIDTH)
        val ink = PageInk.of(small, threshold = 235)
        small.recycle()
        val dotsPerPoint = ink.width.toFloat() / maxOf(1, page.width)
        val found = FigureFinder.find(ink.ink, ink.width, ink.height, words.map { it.box.scaled(dotsPerPoint) })
        if (found.isEmpty()) return raw
        val lines = lines(raw, words)
        val boxes = found.map { FigureFinder.withLabels(it.scaled(1f / dotsPerPoint), lines, page.height.toFloat()) }
        val large = draw(page, LARGE_WIDTH)
        val figures = ArrayList<Pair<Box, String>>() // in points
        try {
            for (box in boxes) {
                val name = "p${index + 1}_${figures.size}.jpg"
                if (PageInk.saveCrop(large, box.scaled(LARGE_WIDTH.toFloat() / maxOf(1, page.width)), File(directory, name))) {
                    figures.add(box to name)
                }
            }
        } finally {
            large.recycle()
        }
        if (figures.isEmpty()) return raw
        fun inFigure(word: PdfWord) = figures.any { it.first.contains((word.box.left + word.box.right) / 2, (word.box.top + word.box.bottom) / 2) }
        val kept = words.filterNot(::inFigure)
        // A figure goes in front of the first line of text that lies below its middle.
        val marks = HashMap<Int, StringBuilder>()
        for ((box, name) in figures) {
            val middle = (box.top + box.bottom) / 2
            val at = kept.firstOrNull { it.startsLine && it.box.top >= middle }?.offset ?: raw.length
            marks.getOrPut(at) { StringBuilder() }.append('\n').append(TextCleaner.FIGURE_MARK).append(name).append('\n')
        }
        val removed = words.filter(::inFigure)
        val out = StringBuilder(raw.length + 64)
        var at = 0
        var next = 0
        while (at <= raw.length) {
            marks[at]?.let { out.append(it) }
            while (next < removed.size && removed[next].offset < at) next++
            if (next < removed.size && removed[next].offset == at && removed[next].length > 0) {
                at += removed[next].length
                out.append(' ')
                continue
            }
            if (at < raw.length) out.append(raw[at])
            at++
        }
        return out.toString()
    }

    /** The lines of a page with their places, put together from its words. */
    private fun lines(raw: String, words: List<PdfWord>): List<FigureFinder.TextLine> {
        val lines = ArrayList<MutableList<PdfWord>>()
        for (word in words) {
            if (word.startsLine || lines.isEmpty()) lines.add(ArrayList())
            lines.last().add(word)
        }
        return lines.map { line ->
            FigureFinder.TextLine(
                Box(line.minOf { it.box.left }, line.minOf { it.box.top }, line.maxOf { it.box.right }, line.maxOf { it.box.bottom }),
                line.joinToString(" ") { raw.substring(it.offset, minOf(raw.length, it.offset + it.length)) },
            )
        }
    }

    private companion object {
        val BOLD_NAMES = listOf("bold", "black", "heavy", "semibold", "demi")
        const val LARGE_WIDTH = 1440
    }
}
