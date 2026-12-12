package bg.pdftospeech.figures

import android.graphics.Bitmap
import java.io.File

/** A page reduced to the small black-and-white picture that [FigureFinder] works on. */
class PageInk(val ink: BooleanArray, val width: Int, val height: Int, /** dots of ink per pixel of the page picture */ val scale: Float) {
    companion object {
        const val WIDTH = 480

        /** A pixel counts as drawn when it is darker than [threshold] (0 black to 255 white). */
        fun of(page: Bitmap, threshold: Int): PageInk {
            val scale = WIDTH.toFloat() / page.width
            val height = (page.height * scale).toInt().coerceAtLeast(1)
            val small = Bitmap.createScaledBitmap(page, WIDTH, height, true)
            val pixels = IntArray(WIDTH * height)
            small.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, height)
            if (small != page) small.recycle()
            val ink = BooleanArray(pixels.size) { i ->
                val p = pixels[i]
                val alpha = p ushr 24
                val light = (((p shr 16) and 0xFF) * 3 + ((p shr 8) and 0xFF) * 6 + (p and 0xFF)) / 10
                alpha > 128 && light < threshold
            }
            return PageInk(ink, WIDTH, height, scale)
        }

        /**
         * The same for a scanned or photographed page. A dot is drawn when the recognizer's own black-and-white
         * picture ([binary], same size as [page]) has it black, or when the page is clearly darker there than
         * around it. The first copes with photographs and uneven light, the second keeps the thin pale lines
         * of tables and frames, which the recognizer throws away.
         */
        fun ofScan(page: Bitmap, binary: Bitmap): PageInk {
            val scale = minOf(1f, WIDTH.toFloat() / page.width)
            val width = (page.width * scale).toInt().coerceAtLeast(1)
            val height = (page.height * scale).toInt().coerceAtLeast(1)
            val black = IntArray(width * height)
            val darkest = IntArray(width * height) { 255 }
            val row = IntArray(page.width)
            val sameSize = binary.width == page.width && binary.height == page.height
            for (y in 0 until page.height) {
                val line = minOf(height - 1, (y * scale).toInt()) * width
                page.getPixels(row, 0, page.width, 0, y, page.width, 1)
                for (x in row.indices) {
                    val p = row[x]
                    val light = (((p shr 16) and 0xFF) * 3 + ((p shr 8) and 0xFF) * 6 + (p and 0xFF)) / 10
                    val dot = line + minOf(width - 1, (x * scale).toInt())
                    if (light < darkest[dot]) darkest[dot] = light
                }
                if (sameSize) {
                    binary.getPixels(row, 0, page.width, 0, y, page.width, 1)
                    for (x in row.indices) {
                        val p = row[x]
                        if ((p ushr 24) > 128 && ((p shr 8) and 0xFF) < 128) black[line + minOf(width - 1, (x * scale).toInt())]++
                    }
                }
            }
            val local = darkerThanAround(darkest, width, height)
            return PageInk(BooleanArray(black.size) { black[it] >= 2 || local[it] }, width, height, scale)
        }

        /** Dots of [light] (0 black to 255 white) that are clearly darker than the page around them. */
        fun darkerThanAround(light: IntArray, width: Int, height: Int, reach: Int = 12, margin: Int = 32): BooleanArray {
            val sums = LongArray((width + 1) * (height + 1))
            for (y in 0 until height) {
                var run = 0L
                for (x in 0 until width) {
                    run += light[y * width + x]
                    sums[(y + 1) * (width + 1) + x + 1] = sums[y * (width + 1) + x + 1] + run
                }
            }
            return BooleanArray(light.size) { i ->
                val x = i % width
                val y = i / width
                val left = maxOf(0, x - reach)
                val top = maxOf(0, y - reach)
                val right = minOf(width, x + reach + 1)
                val bottom = minOf(height, y + reach + 1)
                val sum = sums[bottom * (width + 1) + right] - sums[top * (width + 1) + right] -
                    sums[bottom * (width + 1) + left] + sums[top * (width + 1) + left]
                light[i] < sum / ((right - left) * (bottom - top)) - margin
            }
        }

        /** Cuts [box] (in pixels of [page]) out and saves it; false when the piece is too small to be worth showing. */
        fun saveCrop(page: Bitmap, box: Box, target: File): Boolean {
            val left = box.left.toInt().coerceIn(0, page.width - 1)
            val top = box.top.toInt().coerceIn(0, page.height - 1)
            val width = (box.right.toInt().coerceAtMost(page.width) - left)
            val height = (box.bottom.toInt().coerceAtMost(page.height) - top)
            if (width < 48 || height < 48) return false
            val crop = Bitmap.createBitmap(page, left, top, width, height)
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, target.name + ".part")
            tmp.outputStream().use { crop.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            if (crop != page) crop.recycle()
            return tmp.renameTo(target)
        }
    }
}
