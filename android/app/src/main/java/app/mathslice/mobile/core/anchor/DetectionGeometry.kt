package app.mathslice.mobile.core.anchor

import app.mathslice.mobile.core.model.Bounds
import kotlin.math.max
import kotlin.math.min

/**
 * Turns a DB probability map into axis-aligned line boxes. Rotation is projected onto page axes
 * because only horizontal cuts are proposed. Kept free of Android types for JVM tests.
 */
object DetectionGeometry {
    private const val THRESHOLD = .2f
    private const val MEAN_PROBABILITY = .45f
    private const val MAX_COMPONENTS = 3000
    private const val MAX_BOXES = 4000

    fun components(probability: FloatArray, width: Int, height: Int, cancelled: () -> Unit = {}): List<Bounds> {
        require(width > 0 && height > 0 && probability.size == width * height)
        val visited = BooleanArray(probability.size)
        val queue = IntArray(probability.size)
        val result = mutableListOf<Bounds>()
        for (index in probability.indices) {
            if (index % 4096 == 0) cancelled()
            if (visited[index] || probability[index] < THRESHOLD) continue
            var head = 0
            var tail = 1
            queue[0] = index
            visited[index] = true
            var left = index % width
            var right = left
            var top = index / width
            var bottom = top
            var score = 0.0
            while (head < tail) {
                val p = queue[head++]
                val x = p % width
                val y = p / width
                score += probability[p]
                left = min(left, x); right = max(right, x); top = min(top, y); bottom = max(bottom, y)
                fun visit(n: Int) { if (!visited[n] && probability[n] >= THRESHOLD) { visited[n] = true; queue[tail++] = n } }
                if (x > 0) visit(p - 1)
                if (x < width - 1) visit(p + 1)
                if (y > 0) visit(p - width)
                if (y < height - 1) visit(p + width)
                if (head % 8192 == 0) cancelled()
            }
            if (tail < 4 || score / tail < MEAN_PROBABILITY || right - left < 2 || bottom - top < 1) continue
            val expand = tail * 1.4f / (2 * ((right - left + 1) + (bottom - top + 1)))
            result += Bounds(
                ((left - expand) / width).coerceAtLeast(0f), ((top - expand) / height).coerceAtLeast(0f),
                ((right + 1 + expand) / width).coerceAtMost(1f), ((bottom + 1 + expand) / height).coerceAtMost(1f)
            )
            if (result.size >= MAX_COMPONENTS) break
        }
        return result
    }

    /**
     * Merges boxes on the same line and returns cut positions where the vertical gap between text
     * bands is wide enough to be a question boundary.
     */
    fun suggestRows(boxes: List<Bounds>, crop: Bounds = Bounds()): List<Float> {
        val inside = boxes.map { it.intersect(crop) }.filter { it.valid() && it.height > .001f }.sortedBy { it.top }
        if (inside.size < 2) return emptyList()
        val median = inside.map { it.height }.sorted().let { it[it.size / 2] }
        val bands = mutableListOf<Bounds>()
        for (box in inside) {
            val previous = bands.lastOrNull()
            if (previous != null && box.top <= previous.bottom + median * .35f) {
                bands[bands.lastIndex] = Bounds(min(previous.left, box.left), previous.top, max(previous.right, box.right), max(previous.bottom, box.bottom))
            } else bands += box
        }
        return bands.zipWithNext()
            .filter { (a, b) -> b.top - a.bottom >= max(.012f * crop.height, median * .85f) }
            .map { (a, b) -> (a.bottom + b.top) / 2 }
            .take(32)
    }

    /**
     * Groups boxes into visual lines by baseline proximity. Used to attach recognized left-band text
     * back to the detection box it came from.
     */
    fun groupLines(boxes: List<Bounds>): List<List<Bounds>> {
        if (boxes.isEmpty()) return emptyList()
        val sorted = boxes.sortedBy { it.top }
        val median = sorted.map { it.height }.sorted().let { it[it.size / 2] }.coerceAtLeast(.001f)
        val lines = mutableListOf<MutableList<Bounds>>()
        for (box in sorted) {
            val current = lines.lastOrNull()
            if (current != null && box.top <= current.last().bottom - median * .2f) current += box
            else lines += mutableListOf(box)
        }
        return lines
    }
}
