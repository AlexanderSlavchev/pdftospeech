package bg.pdftospeech.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import java.io.Closeable
import java.io.File
import java.io.IOException

/** The pages of a book as pictures, for text recognition. [render] is called from one thread at a time. */
interface PageImages : Closeable {
    val count: Int
    fun render(index: Int): Bitmap

    /** Name under which the recognized text of a page is kept; it stays the same when pages are moved. */
    fun key(index: Int): String = index.toString()
}

/** Pages of a PDF, drawn at about 300 dots per inch for a page the size of a book. */
class PdfPageImages(context: Context, uri: Uri) : PageImages {
    private val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot open $uri")
    private val renderer = try {
        PdfRenderer(descriptor)
    } catch (e: Exception) {
        descriptor.close()
        throw IOException("Cannot draw the pages of this PDF", e)
    }
    override val count: Int get() = renderer.pageCount

    override fun render(index: Int): Bitmap = renderer.openPage(index).use { page ->
        val scale = minOf(WIDTH.toFloat() / maxOf(1, page.width), MAX_SIDE.toFloat() / maxOf(1, page.height))
        val bitmap = Bitmap.createBitmap(
            (page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888,
        )
        bitmap.eraseColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
        bitmap
    }

    override fun close() {
        renderer.close()
        descriptor.close()
    }

    private companion object {
        const val WIDTH = 1700
        const val MAX_SIDE = 2600
    }
}

/** Photographed pages kept by the app: one JPEG file per page, in the order they were taken. */
class ScanPageImages(private val files: List<File>) : PageImages {
    override val count: Int get() = files.size

    override fun render(index: Int): Bitmap {
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return BitmapFactory.decodeFile(files[index].path, options) ?: throw IOException("Cannot read ${files[index].name}")
    }

    override fun key(index: Int): String = ScanStore.key(files[index])

    override fun close() = Unit
}

/** Storage for books made of photographed pages. Such a book has the address "scan:<id>". */
class ScanStore(private val context: Context) {
    private val root = File(context.filesDir, "scans")

    fun isScan(uri: String): Boolean = uri.startsWith(SCHEME)

    private fun dir(uri: String) = File(root, uri.removePrefix(SCHEME).filter { it.isLetterOrDigit() })

    /** The pages in reading order: as the reader arranged them, then any others in the order they were taken. */
    fun pages(uri: String): List<File> {
        val files = dir(uri).listFiles { f -> f.name.endsWith(".jpg") }.orEmpty().sortedBy { it.name }
        val order = File(dir(uri), ORDER)
        if (!order.exists()) return files
        val byName = files.associateBy { it.name }
        val arranged = order.readLines().mapNotNull { byName[it] }.distinct()
        return arranged + (files - arranged.toSet())
    }

    private fun saveOrder(uri: String, pages: List<File>) {
        val tmp = File(dir(uri), "$ORDER.part")
        tmp.writeText(pages.joinToString("\n") { it.name })
        tmp.renameTo(File(dir(uri), ORDER))
    }

    /**
     * Recognized text used to be kept under the page's place in the book; it is now kept under the name of
     * its picture, so it survives moving and deleting pages. Must run before the first change of the pages.
     */
    fun migrateRecognized(uri: String, ocrDir: File) {
        val old = ocrDir.listFiles { f -> f.name.endsWith(".txt") && f.name.first().isDigit() }.orEmpty()
        if (old.isEmpty()) return
        val pages = pages(uri)
        for (file in old) {
            val page = file.name.removeSuffix(".txt").toIntOrNull()?.let { pages.getOrNull(it) }
            if (page == null || !file.renameTo(File(ocrDir, key(page) + ".txt"))) file.delete()
        }
    }

    /** Moves the page at [from] to the place [to]. */
    fun move(uri: String, from: Int, to: Int) {
        val pages = pages(uri).toMutableList()
        if (from !in pages.indices || to !in pages.indices) return
        pages.add(to, pages.removeAt(from))
        saveOrder(uri, pages)
    }

    fun deletePage(uri: String, index: Int, ocrDir: File) {
        val pages = pages(uri)
        val page = pages.getOrNull(index) ?: return
        File(ocrDir, key(page) + ".txt").delete()
        page.delete()
        saveOrder(uri, pages - page)
    }

    /** Turns the picture of a page a quarter to the right; its text has to be recognized again. */
    fun rotate(uri: String, index: Int, ocrDir: File) {
        val page = pages(uri).getOrNull(index) ?: return
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val bitmap = BitmapFactory.decodeFile(page.path, options) ?: throw IOException("Cannot read ${page.name}")
        val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(90f) }, true)
        val tmp = File(page.parentFile, "page.part")
        tmp.outputStream().use { turned.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bitmap.recycle()
        turned.recycle()
        tmp.renameTo(page)
        File(ocrDir, key(page) + ".txt").delete()
    }

    fun delete(uri: String) {
        if (isScan(uri)) dir(uri).deleteRecursively()
    }

    /**
     * Copies the pictures into the app (turned upright and reduced to what recognition needs) and returns
     * the address of the new book. Pictures that cannot be read are skipped.
     */
    fun import(pictures: List<Uri>, onProgress: (done: Int, total: Int) -> Unit): String {
        val uri = SCHEME + System.currentTimeMillis()
        if (save(uri, pictures, onProgress) == 0) {
            dir(uri).deleteRecursively()
            throw IOException("Нито една от снимките не можа да се прочете")
        }
        return uri
    }

    /** Adds [pictures] after the last page of the book at [uri]; returns how many were added. */
    fun append(uri: String, pictures: List<Uri>, onProgress: (done: Int, total: Int) -> Unit): Int {
        val added = save(uri, pictures, onProgress)
        if (added == 0) throw IOException("Нито една от снимките не можа да се прочете")
        return added
    }

    private fun save(uri: String, pictures: List<Uri>, onProgress: (done: Int, total: Int) -> Unit): Int {
        val dir = dir(uri).apply { mkdirs() }
        // Pages keep their numbers for good, so the text already recognized for them stays valid.
        var number = pages(uri).maxOfOrNull { it.name.substringBefore('.').toIntOrNull() ?: 0 } ?: 0
        var saved = 0
        pictures.forEachIndexed { index, picture ->
            try {
                val bitmap = load(picture)
                if (bitmap != null) {
                    val tmp = File(dir, "page.part")
                    tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                    bitmap.recycle()
                    if (tmp.renameTo(File(dir, "%04d.jpg".format(++number)))) saved++
                }
            } catch (e: Exception) {
                // An unreadable picture is left out; the others still make a book.
            } catch (e: OutOfMemoryError) {
                // The same for a picture too large for this phone.
            }
            onProgress(index + 1, pictures.size)
        }
        return saved
    }

    private fun load(picture: Uri): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(picture)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = resolver.openInputStream(picture)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val degrees = resolver.openInputStream(picture)?.use { stream ->
            when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(decoded.width, decoded.height))
        if (degrees == 0f && scale == 1f) return decoded
        val matrix = Matrix().apply {
            postScale(scale, scale)
            postRotate(degrees)
        }
        return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also { if (it != decoded) decoded.recycle() }
    }

    companion object {
        const val SCHEME = "scan:"
        private const val ORDER = "order.txt"

        fun key(page: File): String = "p" + page.nameWithoutExtension
        private const val MAX_SIDE = 2600
    }
}
