package app.mathslice.mobile.core.anchor

import app.mathslice.mobile.core.model.Bounds
import kotlin.math.max
import kotlin.math.min

/**
 * Narrow left-band extraction: for each detected line, decide whether the leftmost box can hold a
 * question number, and produce the crop that gets sent to the recognition model.
 */
object AnchorBand {
    /** A number is rarely wider than ~3.5x the line height. */
    private const val MAX_WIDTH_RATIO = 3.5f

    /**
     * @param bounds the narrow strip that is sent to the recognizer
     * @param cover all boxes of the line; the union is used to position the resulting anchor
     */
    data class Band(val bounds: Bounds, val cover: List<Bounds>)

    fun bands(lines: List<List<Bounds>>): List<Band> = lines.mapNotNull { boxes ->
        if (boxes.isEmpty()) return@mapNotNull null
        val line = union(boxes)
        val left = boxes.minByOrNull { it.left } ?: return@mapNotNull null
        val height = max(line.height, .001f)
        // A very wide left box is body text, not a numbering prefix.
        if (left.width > height * MAX_WIDTH_RATIO) return@mapNotNull null
        if (left.height > height * 1.6f) return@mapNotNull null
        val start = left.left.coerceIn(0f, 1f)
        Band(Bounds(start, line.top, min(1f, start + max(left.width, height * .9f)), line.bottom), boxes)
    }

    fun union(boxes: List<Bounds>): Bounds = Bounds(
        boxes.minOf { it.left }, boxes.minOf { it.top },
        boxes.maxOf { it.right }, boxes.maxOf { it.bottom }
    )
}
