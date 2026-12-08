package app.mathslice.mobile.ocr

import android.graphics.Bitmap
import app.mathslice.mobile.core.model.Bounds
import app.mathslice.mobile.core.model.PixelBounds
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Converts an oriented preview bitmap into the detector's CHW float tensor and back.
 * The official pipeline uses BGR with 1/255 scaling and ImageNet mean/std.
 */
object DetectorInput {
    private val mean = floatArrayOf(.485f, .456f, .406f)
    private val std = floatArrayOf(.229f, .224f, .225f)
    private const val MAX_SIDE = 1280f
    private const val ALIGN = 32

    data class Prepared(val data: FloatArray, val width: Int, val height: Int)

    fun targetSize(width: Int, height: Int, longestSide: Float = MAX_SIDE, align: Int = ALIGN): Pair<Int, Int> {
        val scale = minOf(1f, longestSide / max(width, height))
        val w = max(align, ((width * scale) / align).roundToInt() * align)
        val h = max(align, ((height * scale) / align).roundToInt() * align)
        return w to h
    }

    fun prepare(bitmap: Bitmap, longestSide: Float = MAX_SIDE, align: Int = ALIGN, cancelled: (Int) -> Unit = {}): Prepared {
        val (width, height) = targetSize(bitmap.width, bitmap.height, longestSide, align)
        val resized = if (bitmap.width == width && bitmap.height == height) bitmap else Bitmap.createScaledBitmap(bitmap, width, height, true)
        val pixels = IntArray(width * height)
        try {
            resized.getPixels(pixels, 0, width, 0, 0, width, height)
        } finally {
            if (resized !== bitmap) resized.recycle()
        }
        val plane = pixels.size
        val data = FloatArray(plane * 3)
        for (i in pixels.indices) {
            if (i % 8192 == 0) cancelled(i)
            val pixel = pixels[i]
            // Official DecodeImage is BGR, so channel 0 is blue.
            data[i] = ((pixel and 255) / 255f - mean[0]) / std[0]
            data[plane + i] = (((pixel shr 8) and 255) / 255f - mean[1]) / std[1]
            data[plane * 2 + i] = (((pixel shr 16) and 255) / 255f - mean[2]) / std[2]
        }
        return Prepared(data, width, height)
    }

    /** Maps normalized page bounds onto the padded detector grid. */
    fun pixelBounds(bounds: Bounds, width: Int, height: Int): PixelBounds = bounds.pixels(width, height)
}
