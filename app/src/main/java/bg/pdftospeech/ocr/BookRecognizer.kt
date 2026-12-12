package bg.pdftospeech.ocr

import android.content.Context
import bg.pdftospeech.figures.PageInk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Recognizes the text of many pages, a few at a time. The text of every finished page is written to
 * [workDir] at once, so work that was interrupted (the app closed, the phone restarted) goes on from
 * where it stopped instead of starting over.
 */
class BookRecognizer(
    private val context: Context,
    private val workDir: File,
    /** Where the illustrations found on the pages are saved; null to leave them out. */
    private val figureDir: File? = null,
) {

    /**
     * Returns the text of the pages listed in [pages] (indices into [images]) in the form of PDF page text.
     * [onProgress] gets the number of pages finished so far, counting those found in [workDir], and
     * [onPage] every page as its text becomes known (from several threads).
     */
    suspend fun recognize(
        images: PageImages,
        pages: List<Int>,
        onPage: (page: Int, text: String) -> Unit = { _, _ -> },
        onProgress: (done: Int) -> Unit,
    ): Map<Int, String> {
        workDir.mkdirs()
        val result = HashMap<Int, String>()
        val todo = ArrayList<Int>()
        for (page in pages) {
            val file = File(workDir, images.key(page) + ".txt")
            if (file.exists()) result[page] = file.readText() else todo.add(page)
        }
        for ((page, text) in result) onPage(page, text)
        val done = AtomicInteger(result.size)
        onProgress(done.get())
        if (todo.isEmpty()) return result

        val workers = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 3).coerceAtMost(todo.size)
        val queue = Channel<Int>(Channel.UNLIMITED)
        todo.forEach { queue.trySend(it) }
        queue.close()
        val drawing = Mutex() // the PDF renderer draws one page at a time
        val lock = Any()
        coroutineScope {
            repeat(workers) {
                launch(Dispatchers.Default) {
                    PageRecognizer(context).use { recognizer ->
                        for (page in queue) {
                            ensureActive()
                            val bitmap = drawing.withLock { withContext(Dispatchers.IO) { images.render(page) } }
                            val text = try {
                                var figures = 0
                                recognizer.recognize(
                                    bitmap,
                                    figureDir?.let { dir ->
                                        { picture, box ->
                                            val name = "${images.key(page)}_${figures}.jpg"
                                            if (PageInk.saveCrop(picture, box, File(dir, name))) name.also { figures++ } else null
                                        }
                                    },
                                )
                            } finally {
                                bitmap.recycle()
                            }
                            val tmp = File(workDir, images.key(page) + ".part")
                            tmp.writeText(text)
                            tmp.renameTo(File(workDir, images.key(page) + ".txt"))
                            synchronized(lock) { result[page] = text }
                            onPage(page, text)
                            onProgress(done.incrementAndGet())
                        }
                    }
                }
            }
        }
        return result
    }
}
