package bg.pdftospeech.ocr

import android.content.Context
import android.graphics.Bitmap
import bg.pdftospeech.text.TextCleaner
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
    fun recognize(page: Bitmap): String {
        api.setImage(page)
        val text = api.utF8Text.orEmpty()
        val confidence = api.meanConfidence()
        api.clear()
        // A picture or an empty page gives a few random letters with low confidence.
        if (confidence < MIN_CONFIDENCE) return ""
        return TextCleaner.fromRecognized(text)
    }

    override fun close() = api.recycle()

    companion object {
        private const val MIN_CONFIDENCE = 40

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
