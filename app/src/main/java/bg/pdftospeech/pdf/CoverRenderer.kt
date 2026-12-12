package bg.pdftospeech.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import java.io.File

/** Draws the first page of a PDF as a small picture for the list of books. */
object CoverRenderer {
    private const val WIDTH = 360

    /** The same for a book of photographed pages: [page] is the picture of its first page. */
    fun fromPicture(page: File, target: File): Boolean = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(page.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= WIDTH) sample *= 2
        val bitmap = BitmapFactory.decodeFile(page.path, BitmapFactory.Options().apply { inSampleSize = sample })
        if (bitmap == null) {
            false
        } else {
            target.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out) }
            bitmap.recycle()
            true
        }
    } catch (e: Exception) {
        false
    } catch (e: OutOfMemoryError) {
        false
    }

    /** The cover picture that an EPUB or FB2 file carries inside. */
    fun fromBytes(bytes: ByteArray, target: File): Boolean = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= WIDTH) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        if (bitmap == null) {
            false
        } else {
            target.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out) }
            bitmap.recycle()
            true
        }
    } catch (e: Exception) {
        false
    } catch (e: OutOfMemoryError) {
        false
    }

    /** Returns false when the page could not be drawn (file gone, protected or damaged). */
    fun render(context: Context, uri: Uri, target: File): Boolean = try {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
        if (descriptor == null) {
            false
        } else {
            descriptor.use {
                PdfRenderer(it).use { renderer ->
                    renderer.openPage(0).use { page ->
                        val height = (WIDTH.toLong() * page.height / maxOf(1, page.width)).toInt().coerceIn(WIDTH / 2, WIDTH * 2)
                        val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val tmp = File(target.parentFile, target.name + ".tmp")
                        tmp.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out) }
                        bitmap.recycle()
                        tmp.renameTo(target)
                    }
                }
            }
        }
    } catch (e: Exception) {
        false
    } catch (e: OutOfMemoryError) {
        false
    }
}
