package bg.pdftospeech

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import bg.pdftospeech.ocr.PageRecognizer
import bg.pdftospeech.text.BookTextBuilder
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Reads a page that imitates a photo taken with a phone: tilted, unevenly lit, slightly blurred. */
@RunWith(AndroidJUnit4::class)
class OcrTest {
    @Test
    fun readsAPhotographedPage() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val photo = instrumentation.context.assets.open("photo_page.jpg").use { BitmapFactory.decodeStream(it) }
        Log.i("OcrTest", "picture ${photo.width}x${photo.height}")
        val started = System.currentTimeMillis()
        val text = PageRecognizer(instrumentation.targetContext).use { it.recognize(photo) }
        Log.i("OcrTest", "recognized ${text.length} characters in ${System.currentTimeMillis() - started} ms")
        val sentences = BookTextBuilder.build(listOf(text)).map { it.text }
        sentences.take(4).forEach { Log.i("OcrTest", it) }
        assertTrue(sentences.any { it == "Никой не знаел откъде идва, нито какво търси в тези далечни земи." })
        assertTrue(sentences.any { "пристигнал непознат пътник с дълга сива брада" in it })
        assertTrue("paragraphs", BookTextBuilder.build(listOf(text)).count { it.paragraph } >= 5)
    }

    /** A picture chosen from the gallery becomes a page of a new book kept inside the app. */
    @Test
    fun importsPicturesAsABook() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val picture = java.io.File(context.cacheDir, "picked.jpg")
        instrumentation.context.assets.open("photo_page.jpg").use { input -> picture.outputStream().use { input.copyTo(it) } }
        val broken = java.io.File(context.cacheDir, "broken.jpg").apply { writeText("not a picture") }
        val store = bg.pdftospeech.ocr.ScanStore(context)
        val uris = listOf(picture, broken, picture).map { android.net.Uri.fromFile(it) }
        var progress = 0
        val book = store.import(uris) { done, _ -> progress = done }
        try {
            assertTrue(store.isScan(book))
            assertTrue("progress $progress", progress == 3)
            val pages = store.pages(book)
            assertTrue("pages ${pages.size}", pages.size == 2) // the broken one is skipped
            assertTrue(store.append(book, listOf(android.net.Uri.fromFile(picture))) { _, _ -> } == 1)
            assertTrue(store.pages(book).map { it.name } == listOf("0001.jpg", "0002.jpg", "0003.jpg"))
            val images = bg.pdftospeech.ocr.ScanPageImages(pages)
            val page = images.render(1)
            assertTrue("${page.width}x${page.height}", page.width == 1142 && page.height == 1579)
            val cover = java.io.File(context.cacheDir, "cover.jpg")
            assertTrue(bg.pdftospeech.pdf.CoverRenderer.fromPicture(pages[0], cover) && cover.length() > 1000)
        } finally {
            store.delete(book)
        }
        assertTrue(store.pages(book).isEmpty())
    }

    /** Pages recognized earlier are taken from the work folder and not read again. */
    @Test
    fun reusesPagesRecognizedEarlier() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val work = java.io.File(context.cacheDir, "ocr-test").apply {
            deleteRecursively()
            mkdirs()
        }
        java.io.File(work, "0.txt").writeText("Първа страница.")
        java.io.File(work, "1.txt").writeText("Втора страница.")
        val untouchable = object : bg.pdftospeech.ocr.PageImages {
            override val count = 2
            override fun render(index: Int): android.graphics.Bitmap = throw AssertionError("page $index was drawn again")
            override fun close() = Unit
        }
        var reported = -1
        val text = kotlinx.coroutines.runBlocking {
            bg.pdftospeech.ocr.BookRecognizer(context, work).recognize(untouchable, listOf(0, 1)) { reported = it }
        }
        assertTrue(text == mapOf(0 to "Първа страница.", 1 to "Втора страница."))
        assertTrue(reported == 2)
        work.deleteRecursively()
    }
}
