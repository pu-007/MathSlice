package app.mathslice.mobile.ocr

import android.graphics.Bitmap
import app.mathslice.mobile.core.model.Bounds
import app.mathslice.mobile.core.model.PixelBounds
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Recognition input contract for PP-OCRv6 CTC recognizers (tiny/small/medium share the same
 * interface): height 48, width a multiple of 32 up to 3200, right zero padding, scaled to
 * (x/255 - .5) / .5, channel-first in BGR order.
 */
object RecognizerInput {
    const val HEIGHT = 48
    const val MAX_WIDTH = 3200
    private const val ALIGN = 32

    data class Prepared(val data: FloatArray, val width: Int)

    fun targetWidth(sourceWidth: Int, sourceHeight: Int, height: Int = HEIGHT): Int {
        if (sourceHeight <= 0) return ALIGN
        val scaled = (height * sourceWidth.toFloat() / sourceHeight).roundToInt().coerceIn(1, MAX_WIDTH)
        return max(ALIGN, ((scaled + ALIGN - 1) / ALIGN) * ALIGN)
    }

    fun prepare(bitmap: Bitmap, rect: PixelBounds, height: Int = HEIGHT): Prepared {
        require(rect.width > 0 && rect.height > 0)
        val width = targetWidth(rect.width, rect.height, height)
        val crop = Bitmap.createBitmap(bitmap, rect.left, rect.top, rect.width, rect.height)
        val scaled = Bitmap.createScaledBitmap(crop, width, height, true)
        if (scaled !== crop) crop.recycle()
        val pixels = IntArray(width * height)
        try {
            scaled.getPixels(pixels, 0, width, 0, 0, width, height)
        } finally {
            scaled.recycle()
        }
        val plane = pixels.size
        val data = FloatArray(plane * 3)
        for (i in pixels.indices) {
            val pixel = pixels[i]
            data[i] = ((pixel and 255) / 255f - .5f) / .5f
            data[plane + i] = (((pixel shr 8) and 255) / 255f - .5f) / .5f
            data[plane * 2 + i] = (((pixel shr 16) and 255) / 255f - .5f) / .5f
        }
        return Prepared(data, width)
    }

    /** Source pixels covered by a normalized band, clamped into the bitmap. */
    fun pixels(bounds: Bounds, width: Int, height: Int): PixelBounds {
        val p = bounds.pixels(width, height)
        return PixelBounds(
            p.left.coerceIn(0, width - 1), p.top.coerceIn(0, height - 1),
            p.right.coerceIn(p.left + 1, width), p.bottom.coerceIn(p.top + 1, height)
        )
    }
}

/**
 * CTC greedy decoder over the packed PP-OCRv6 dictionary: index 0 is blank, the last appended entry
 * is a trailing space that must never be emitted.
 */
class CtcDecoder(dictionary: List<String>) {
    private val labels: List<String> = dictionary

    data class Recognition(val text: String, val confidence: Float)

    fun decode(logits: FloatArray, steps: Int, classes: Int): Recognition {
        require(logits.size == steps * classes)
        val builder = StringBuilder()
        var previous = -1
        var minimum = 1f
        for (t in 0 until steps) {
            val base = t * classes
            var best = 0
            var bestScore = logits[base]
            var runnerUp = Float.NEGATIVE_INFINITY
            for (c in 1 until classes) {
                val score = logits[base + c]
                if (score > bestScore) { runnerUp = bestScore; best = c; bestScore = score } else if (score > runnerUp) runnerUp = score
            }
            if (best != 0 && best != previous) {
                val label = labels.getOrNull(best - 1)
                if (label != null) {
                    builder.append(label)
                    val gap = (bestScore - runnerUp).coerceIn(0f, 20f)
                    minimum = min(minimum, 1f / (1f + kotlin.math.exp(-gap)))
                }
            }
            previous = best
        }
        return Recognition(builder.toString().trim(), if (builder.isEmpty()) 0f else minimum)
    }
}
