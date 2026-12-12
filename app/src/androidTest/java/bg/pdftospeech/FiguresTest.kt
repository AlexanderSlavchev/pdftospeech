package bg.pdftospeech

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import bg.pdftospeech.figures.PageInk
import bg.pdftospeech.ocr.PageRecognizer
import bg.pdftospeech.pdf.PdfTextExtractor
import bg.pdftospeech.text.BookTextBuilder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A textbook chapter with a photograph, a line diagram and a ruled table. */
class FiguresTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun findsTheFiguresOfAPdf() = runBlocking {
        val pdf = File(context.cacheDir, "figures.pdf")
        instrumentation.context.assets.open("figures.pdf").use { input -> pdf.outputStream().use { input.copyTo(it) } }
        val directory = File(context.cacheDir, "figures-test").apply { deleteRecursively() }
        try {
            val extractor = PdfTextExtractor(context)
            val text = extractor.extract(Uri.fromFile(pdf)) { _, _ -> }
            extractor.addFigures(Uri.fromFile(pdf), text, emptySet(), directory) { _, _ -> }
            val sentences = BookTextBuilder.build(text.pages)
            sentences.filter { it.figures.isNotEmpty() || it.text.length < 40 }.forEach { Log.i("FiguresTest", "${it.figures} ${it.text}") }
            assertEquals(listOf("p1_0.jpg", "p2_0.jpg", "p2_1.jpg"), sentences.flatMap { it.figures })
            // Each picture stands in front of its caption.
            assertTrue(sentences.first { "p1_0.jpg" in it.figures }.text.startsWith("Фиг. 1."))
            assertTrue(sentences.first { "p2_0.jpg" in it.figures }.text.startsWith("Фиг. 2."))
            assertTrue(sentences.first { "p2_1.jpg" in it.figures }.text.startsWith("Табл. 1."))
            // What is written inside a figure is seen, not read aloud; the text around it is all there.
            val all = sentences.joinToString(" ") { it.text }
            assertFalse(all, "Водород" in all || "опит" in all || "Температура, K" in all)
            assertTrue(all, "Запомнете." in all && "Скорост на реакциите" in all)
            for (name in listOf("p1_0.jpg", "p2_0.jpg", "p2_1.jpg")) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(File(directory, name).path, bounds)
                assertTrue("$name ${bounds.outWidth}x${bounds.outHeight}", bounds.outWidth > 300 && bounds.outHeight > 150)
            }
        } finally {
            directory.deleteRecursively()
            pdf.delete()
        }
    }

    @Test
    fun findsTheFiguresOfAScannedPage() {
        val page = instrumentation.context.assets.open("figures_page.png").use { BitmapFactory.decodeStream(it) }
        val directory = File(context.cacheDir, "figures-scan").apply { deleteRecursively() }
        try {
            var count = 0
            val raw = PageRecognizer(context).use { recognizer ->
                recognizer.recognize(page) { picture, box ->
                    val name = "f${count}.jpg"
                    Log.i("FiguresTest", "figure $box")
                    if (PageInk.saveCrop(picture, box, File(directory, name))) name.also { count++ } else null
                }
            }
            val sentences = BookTextBuilder.build(listOf(raw))
            sentences.forEach { Log.i("FiguresTest", "${it.figures} ${it.text.take(60)}") }
            assertEquals(listOf("f0.jpg", "f1.jpg"), sentences.flatMap { it.figures })
            assertTrue(sentences.first { "f0.jpg" in it.figures }.text.startsWith("Фиг. 2"))
            val all = sentences.joinToString(" ") { it.text }
            assertFalse(all, "Водород" in all || "Кислород" in all || "Температура, " in all)
            assertTrue(all, "Константи на скоростта" in all)
            assertTrue(all, "Скоростта на реакцията" in all)
        } finally {
            directory.deleteRecursively()
        }
    }
}
