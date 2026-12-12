package bg.pdftospeech

import android.net.Uri
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import bg.pdftospeech.pdf.PdfTextExtractor
import bg.pdftospeech.text.BookTextBuilder
import bg.pdftospeech.text.Part
import bg.pdftospeech.text.ReadingPlan
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A page with a title over two lines, two titles of sections, a bold line and a bold word inside a paragraph. */
class TitlesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun ranksTheTitlesOfAPdfByTheirLetters() = runBlocking {
        val pdf = File(context.cacheDir, "titles.pdf")
        instrumentation.context.assets.open("titles.pdf").use { input -> pdf.outputStream().use { input.copyTo(it) } }
        try {
            val text = PdfTextExtractor(context).extract(Uri.fromFile(pdf)) { _, _ -> }
            val sentences = BookTextBuilder.build(text.pages)
            val titles = sentences.filter { it.heading }
            titles.forEach { Log.i("TitlesTest", "${it.level} ${it.text}") }
            assertEquals(
                listOf("1 Основи на цифровия звук", "2 Честота и период", "3 Какво е амплитуда", "2 Дискретизация"),
                titles.map { "${it.level} ${it.text}" },
            )
            // The bold word inside a paragraph stays where it is.
            assertTrue(sentences.any { !it.heading && "удебелена" in it.text })
            val plan = ReadingPlan(sentences)
            val parts = sentences.indices.filter { sentences[it].heading }.map { plan.part(it) }
            assertEquals(listOf(Part.TITLE, Part.SUBTITLE, Part.SMALL_TITLE, Part.SUBTITLE), parts)
        } finally {
            pdf.delete()
        }
    }
}
