package bg.pdftospeech

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import bg.pdftospeech.ocr.ScanStore
import bg.pdftospeech.tts.AacWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class NewFeaturesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun writesSoundAsM4a() {
        val file = File(context.cacheDir, "test.m4a")
        val writer = AacWriter(file, 24000)
        // Three seconds of a tone, in pieces of uneven size like sentences are.
        val tone = FloatArray(24000) { (0.4 * sin(2 * PI * 440 * it / 24000)).toFloat() }
        writer.write(tone)
        writer.write(tone.copyOf(12000))
        writer.write(tone + tone.copyOf(12000))
        writer.finish()
        assertEquals(3f, writer.seconds, 0.01f)

        val extractor = MediaExtractor()
        extractor.setDataSource(file.path)
        assertEquals(1, extractor.trackCount)
        val format = extractor.getTrackFormat(0)
        assertEquals(MediaFormat.MIMETYPE_AUDIO_AAC, format.getString(MediaFormat.KEY_MIME))
        assertEquals(24000, format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
        val seconds = format.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0
        assertTrue("duration $seconds", seconds in 2.9..3.2)
        extractor.release()
        file.delete()
    }

    @Test
    fun movesTurnsAndDeletesPages() {
        val store = ScanStore(context)
        val sources = listOf(120 to 200, 130 to 200, 140 to 200).map { (width, height) ->
            val file = File(context.cacheDir, "src$width.jpg")
            file.outputStream().use { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
            Uri.fromFile(file)
        }
        val uri = store.import(sources) { _, _ -> }
        val ocr = File(context.cacheDir, "ocr-test").apply {
            deleteRecursively()
            mkdirs()
        }
        // Text recognized by an older version is kept under the page's place in the book.
        repeat(3) { File(ocr, "$it.txt").writeText("page $it") }
        try {
            fun widths() = store.pages(uri).map { page ->
                BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(page.path, it) }.outWidth
            }
            assertEquals(listOf(120, 130, 140), widths())
            store.migrateRecognized(uri, ocr)
            assertEquals(setOf("p0001.txt", "p0002.txt", "p0003.txt"), ocr.list()!!.toSet())

            store.move(uri, 2, 0)
            assertEquals(listOf(140, 120, 130), widths())
            store.rotate(uri, 1, ocr)
            assertEquals(listOf(140, 200, 130), widths())
            assertFalse(File(ocr, "p0001.txt").exists()) // the turned page has to be read again
            store.deletePage(uri, 0, ocr)
            assertEquals(listOf(200, 130), widths())
            assertEquals(setOf("p0002.txt"), ocr.list()!!.toSet())

            // New pages go to the end; no text of a deleted page is left to be taken for theirs.
            store.append(uri, listOf(sources[0])) { _, _ -> }
            assertEquals(listOf(200, 130, 120), widths())
            assertFalse(File(ocr, ScanStore.key(store.pages(uri).last()) + ".txt").exists())
        } finally {
            store.delete(uri)
            ocr.deleteRecursively()
        }
    }

    /** Opens a text file as a book and saves its only chapter as sound, the way the app does it. */
    @Test
    fun savesAChapterAsSound() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val reader = (context.applicationContext as ReaderApp).reader
        val book = File(context.filesDir, "export-test.txt")
        book.writeText("ГЛАВА I\n\nИмало едно време един цар. Той живеел в голям дворец.\n")
        val target = File(context.cacheDir, "chapter.m4a")
        target.delete()
        fun waitFor(what: String, seconds: Int, done: () -> Boolean) {
            val end = System.currentTimeMillis() + seconds * 1000L
            while (!done()) {
                assertTrue("timed out waiting for $what: ${reader.state.value.error} ${reader.export.value}", System.currentTimeMillis() < end)
                Thread.sleep(500)
            }
        }
        try {
            instrumentation.runOnMainSync { reader.openBook(Uri.fromFile(book)) }
            waitFor("the text", 60) { reader.state.value.sentences.isNotEmpty() && !reader.state.value.loading }
            val state = reader.state.value
            assertEquals(listOf("ГЛАВА I"), state.chapters.map { it.title })
            assertEquals(3, state.sentences.size)
            assertEquals("export-test", state.book?.title)
            waitFor("the voice", 300) { reader.engineStatus.value == bg.pdftospeech.tts.EngineStatus.READY }
            instrumentation.runOnMainSync {
                assertEquals(0..2, reader.exportRange())
                reader.exportAudio(Uri.fromFile(target))
            }
            waitFor("the recording", 2700) { reader.export.value?.let { it.finished || it.error != null } == true }
            assertEquals(null, reader.export.value?.error)
            val extractor = MediaExtractor()
            extractor.setDataSource(target.path)
            val seconds = extractor.getTrackFormat(0).getLong(MediaFormat.KEY_DURATION) / 1_000_000.0
            extractor.release()
            assertTrue("duration $seconds", seconds in 3.0..15.0)
        } finally {
            instrumentation.runOnMainSync {
                reader.cancelExport()
                reader.state.value.book?.let { reader.closeBook(); reader.removeBook(it) }
            }
            book.delete()
            target.delete()
        }
    }
}
