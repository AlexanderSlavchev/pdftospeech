package bg.pdftospeech.pdf

import android.content.Context
import android.net.Uri
import bg.pdftospeech.text.BookTextBuilder
import bg.pdftospeech.text.Sentence
import bg.pdftospeech.text.TextCleaner
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.coroutineContext

class PdfTextExtractor(private val context: Context) {

    /**
     * Reads the text layer of the PDF at [uri] and returns it as sentences.
     * An empty result means the PDF has no text layer (a scanned book).
     */
    suspend fun extract(uri: Uri, onProgress: (page: Int, total: Int) -> Unit): List<Sentence> =
        withContext(Dispatchers.IO) {
            PDFBoxResourceLoader.init(context.applicationContext)
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot open $uri")
            input.use { stream ->
                PDDocument.load(stream, MemoryUsageSetting.setupTempFileOnly()).use { document ->
                    val total = document.numberOfPages
                    val stripper = PDFTextStripper().apply {
                        sortByPosition = true
                        // Lets the text builder know where the paragraphs of the page start.
                        paragraphStart = TextCleaner.PARAGRAPH_MARK.toString()
                    }
                    val pages = ArrayList<String>(total)
                    for (page in 1..total) {
                        coroutineContext.ensureActive()
                        stripper.startPage = page
                        stripper.endPage = page
                        pages.add(stripper.getText(document))
                        onProgress(page, total)
                    }
                    BookTextBuilder.build(pages)
                }
            }
        }
}
