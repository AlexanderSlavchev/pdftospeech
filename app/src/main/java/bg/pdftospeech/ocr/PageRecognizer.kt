package bg.pdftospeech.ocr

import android.content.Context
import android.graphics.Bitmap
import bg.pdftospeech.figures.Box
import bg.pdftospeech.figures.FigureFinder
import bg.pdftospeech.figures.PageInk
import bg.pdftospeech.text.TextCleaner
import com.googlecode.leptonica.android.WriteFile
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * Reads the Bulgarian text on a picture of a page (Tesseract, on the phone itself).
 * One recognizer must be used from one thread at a time; several can work side by side.
 */
class PageRecognizer(context: Context) : Closeable {
    private val api = TessBaseAPI()

    init {
        val dataDir = prepareData(context.applicationContext)
        if (!api.init(dataDir.path, "bul", TessBaseAPI.OEM_LSTM_ONLY)) throw IOException("Tesseract could not start")
        api.pageSegMode = TessBaseAPI.PageSegMode.PSM_AUTO
        // Local (Sauvola) thresholding: a photo taken with a phone is never evenly lit, and with the default
        // global threshold the darker half of the page is lost.
        api.setVariable("thresholding_method", "2")
    }

    /**
     * The text of the page, in the form the text builder expects from a PDF page: one line of the page per
     * line, with [TextCleaner.PARAGRAPH_MARK] in front of lines that start a paragraph.
     */
    fun recognize(page: Bitmap, saveFigure: ((Bitmap, Box) -> String?)? = null): String {
        api.setImage(page)
        var text = api.utF8Text.orEmpty()
        val confidence = api.meanConfidence()
        // A picture or an empty page gives a few random letters with low confidence.
        if (confidence < MIN_CONFIDENCE) text = ""
        if (saveFigure != null) {
            text = try {
                withFigures(page, text, saveFigure)
            } catch (e: RuntimeException) {
                text // the page is read without its pictures
            } catch (e: OutOfMemoryError) {
                text
            }
        }
        api.clear()
        return TextCleaner.fromRecognized(text)
    }

    /**
     * Finds what is drawn on the page besides the text that was just read (illustrations, diagrams, tables),
     * hands each piece to [saveFigure] and puts a line with the name it returns into [text] at its place.
     * Lines read from inside a figure (labels, table cells) are taken out of the text.
     */
    private fun withFigures(page: Bitmap, text: String, saveFigure: (Bitmap, Box) -> String?): String {
        // The lines of text as the recognizer saw them, in the order they stand in [text].
        val lines = ArrayList<FigureFinder.TextLine>()
        // Words that were read with confidence: these are certainly text and not part of a drawing.
        val words = ArrayList<Box>()
        if (text.isNotBlank()) {
            val iterator = api.resultIterator
            if (iterator != null) {
                iterator.begin()
                do {
                    val line = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE).orEmpty()
                    if (line.isNotBlank()) {
                        val r = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                        lines.add(FigureFinder.TextLine(Box(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat()), line))
                    }
                } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE))
                iterator.begin()
                do {
                    val word = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD).orEmpty()
                    if (word.count { it.isLetterOrDigit() } >= 2 && iterator.confidence(TessBaseAPI.PageIteratorLevel.RIL_WORD) >= SURE_WORD) {
                        val r = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                        words.add(Box(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat()))
                    }
                } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
                iterator.delete()
            }
        }
        val pix = api.thresholdedImage ?: return text
        val binary = try {
            WriteFile.writeBitmap(pix)
        } finally {
            pix.recycle()
        } ?: return text
        val ink = PageInk.ofScan(page, binary)
        binary.recycle()
        val found = FigureFinder.find(ink.ink, ink.width, ink.height, words.map { it.scaled(ink.scale) })
        val figures = found.mapNotNull { box ->
            val onPage = FigureFinder.withLabels(box.scaled(1f / ink.scale), lines, page.height.toFloat())
            saveFigure(page, onPage)?.let { onPage to it }
        }
        if (figures.isEmpty()) return text
        fun mark(name: String) = "${TextCleaner.FIGURE_MARK}$name"
        val written = text.lines()
        if (written.count { it.isNotBlank() } != lines.size) {
            // The lines could not be matched to their places: the pictures go after the text of the page.
            return text + "\n" + figures.joinToString("\n") { mark(it.second) } + "\n"
        }
        val out = StringBuilder()
        val waiting = figures.toMutableList()
        var index = 0
        for (line in written) {
            if (line.isBlank()) {
                out.append('\n')
                continue
            }
            val box = lines[index++].box
            val middle = (box.top + box.bottom) / 2
            if (figures.any { it.first.contains((box.left + box.right) / 2, middle) }) continue
            val above = waiting.filter { (it.first.top + it.first.bottom) / 2 <= box.top }
            for (figure in above) out.append(mark(figure.second)).append('\n')
            waiting.removeAll(above)
            out.append(line).append('\n')
        }
        for (figure in waiting) out.append(mark(figure.second)).append('\n')
        return out.toString()
    }

    override fun close() = api.recycle()

    companion object {
        private const val MIN_CONFIDENCE = 40
        private const val SURE_WORD = 55

        /** Tesseract reads its language data from a real file, so the one packed in the app is copied out once. */
        @Synchronized
        private fun prepareData(context: Context): File {
            val root = File(context.filesDir, "tesseract")
            val target = File(root, "tessdata/bul.traineddata")
            if (!target.exists()) {
                target.parentFile?.mkdirs()
                val tmp = File(target.parentFile, "bul.part")
                context.assets.open("tessdata/bul.traineddata").use { input -> tmp.outputStream().use { input.copyTo(it) } }
                if (!tmp.renameTo(target)) throw IOException("Cannot store the recognition data")
            }
            return root
        }
    }
}
