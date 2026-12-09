package app.mathslice.mobile.core.model

import kotlin.math.max

/**
 * Pure geometry over normalized page coordinates. No Android types are allowed here so the
 * whole grid/box model stays unit-testable on the JVM.
 */
object Geometry {
    const val MAX_CUTS = 32
    const val MAX_BOXES = 64

    /** Minimum normalized gap between two cuts: two source pixels, but never below .001. */
    fun gap(dimension: Int) = max(2f / dimension, .001f)

    fun defaults(rows: Int) = Edit(rows = (1..rows.coerceIn(0, MAX_CUTS)).map { Cut(position = it.toFloat() / (rows + 1)) })

    fun regions(edit: Edit): List<Region> {
        if (edit.mode == EditMode.BOXES) return edit.boxes.mapIndexed { i, box -> Region(box.id, box.bounds, box.excluded, "框 ${i + 1}") }
        val xs = listOf(Cut("left", edit.crop.left)) + edit.cols.sortedBy { it.position } + Cut("right", edit.crop.right)
        val ys = listOf(Cut("top", edit.crop.top)) + edit.rows.sortedBy { it.position } + Cut("bottom", edit.crop.bottom)
        return ys.zipWithNext().flatMapIndexed { row, (top, bottom) ->
            xs.zipWithNext().mapIndexed { col, (left, right) ->
                val id = "${top.id}:${bottom.id}:${left.id}:${right.id}"
                Region(id, Bounds(left.position, top.position, right.position, bottom.position), id in edit.excluded, "${row + 1}行${col + 1}列")
            }
        }
    }

    /** A split inherits exclusion only if its entire area was excluded before the edit. */
    fun inherit(before: Edit, after: Edit): Edit {
        val old = regions(before).filter { it.excluded }
        if (old.isEmpty()) return after.copy(excluded = emptySet())
        return after.copy(excluded = regions(after.copy(excluded = emptySet())).filter { region ->
            val area = region.bounds.width * region.bounds.height
            val covered = old.sumOf { a -> a.bounds.intersect(region.bounds).let { b -> if (b.valid()) (b.width * b.height).toDouble() else 0.0 } }
            covered >= area * .99999
        }.map { it.id }.toSet())
    }

    fun addCut(edit: Edit, horizontal: Boolean, dimension: Int): Edit {
        val lines = if (horizontal) edit.rows else edit.cols
        if (lines.size >= MAX_CUTS) return edit
        val start = if (horizontal) edit.crop.top else edit.crop.left
        val end = if (horizontal) edit.crop.bottom else edit.crop.right
        val largest = (listOf(start) + lines.sortedBy { it.position }.map { it.position } + end).zipWithNext().maxBy { it.second - it.first }
        if (largest.second - largest.first < gap(dimension) * 2) return edit
        val added = (lines + Cut(position = (largest.first + largest.second) / 2)).sortedBy { it.position }
        return inherit(edit, if (horizontal) edit.copy(rows = added) else edit.copy(cols = added))
    }

    fun moveCut(edit: Edit, id: String, horizontal: Boolean, position: Float, dimension: Int): Edit {
        val lines = if (horizontal) edit.rows else edit.cols
        val i = lines.indexOfFirst { it.id == id }
        if (i < 0 || !position.isFinite()) return edit
        val start = if (horizontal) edit.crop.top else edit.crop.left
        val end = if (horizontal) edit.crop.bottom else edit.crop.right
        val spacing = gap(dimension)
        val dragged = lines[i]
        // Everything except the dragged line, so it can be re-inserted on either side of a
        // neighbour. The neighbours keep their exact positions; only the dragged line moves.
        val others = lines.filterNot { it.id == id }.sortedBy { it.position }
        val target = position.coerceIn(start + spacing, end - spacing)
        val slot = others.indexOfFirst { it.position > target }.let { if (it < 0) others.size else it }
        val lo = (others.getOrNull(slot - 1)?.position ?: start) + spacing
        val hi = (others.getOrNull(slot)?.position ?: end) - spacing
        // No legal gap between two neighbours: keep the dragged line where it was rather than
        // producing an invalid edit.
        if (lo > hi) return edit
        val placed = others.toMutableList().apply { add(slot, dragged.copy(position = target.coerceIn(lo, hi))) }
        return if (horizontal) edit.copy(rows = placed) else edit.copy(cols = placed)
    }

    /** Moves a cut by an exact number of source pixels; used by the accessibility nudge buttons. */
    fun nudgeCut(edit: Edit, id: String, horizontal: Boolean, pixels: Int, dimension: Int): Edit {
        val line = (if (horizontal) edit.rows else edit.cols).firstOrNull { it.id == id } ?: return edit
        return moveCut(edit, id, horizontal, line.position + pixels.toFloat() / dimension, dimension)
    }

    fun deleteCut(edit: Edit, id: String): Edit = inherit(edit, edit.copy(rows = edit.rows.filterNot { it.id == id }, cols = edit.cols.filterNot { it.id == id }))

    /** Removes every cut on one axis. Crop, boxes and the other axis are kept. */
    fun clearCuts(edit: Edit, horizontal: Boolean): Edit =
        inherit(edit, if (horizontal) edit.copy(rows = emptyList()) else edit.copy(cols = emptyList()))

    fun toggle(edit: Edit, id: String): Edit = if (edit.mode == EditMode.BOXES) edit.copy(boxes = edit.boxes.map { if (it.id == id) it.copy(excluded = !it.excluded) else it })
    else edit.copy(excluded = if (id in edit.excluded) edit.excluded - id else edit.excluded + id)

    fun addBox(edit: Edit, bounds: Bounds): Edit {
        if (edit.boxes.size >= MAX_BOXES) return edit
        val pixels = bounds.pixels(1, 1)
        if (!bounds.valid() || pixels.width <= 0 || pixels.height <= 0) return edit
        return edit.copy(boxes = edit.boxes + Extraction(bounds = bounds))
    }

    fun updateBox(edit: Edit, id: String, bounds: Bounds): Edit = edit.copy(boxes = edit.boxes.map { if (it.id == id) it.copy(bounds = bounds) else it })

    fun deleteBox(edit: Edit, id: String): Edit = edit.copy(boxes = edit.boxes.filterNot { it.id == id })

    fun crop(edit: Edit, crop: Bounds, width: Int, height: Int): Edit {
        if (!crop.valid() || crop.width < gap(width) * 2 || crop.height < gap(height) * 2) return edit
        return inherit(edit, edit.copy(
            crop = crop,
            rows = edit.rows.filter { it.position >= crop.top + gap(height) && it.position <= crop.bottom - gap(height) },
            cols = edit.cols.filter { it.position >= crop.left + gap(width) && it.position <= crop.right - gap(width) }
        ))
    }

    /** Copies the previous page's row/col rhythm into the current retained area, keeping crop and boxes. */
    fun copyGrid(previous: Edit, current: Edit): Edit = current.copy(
        rows = previous.rows.map { Cut(position = current.crop.top + (it.position - previous.crop.top) / previous.crop.height * current.crop.height) },
        cols = previous.cols.map { Cut(position = current.crop.left + (it.position - previous.crop.left) / previous.crop.width * current.crop.width) },
        excluded = emptySet()
    )

    /** Suggests rows from OCR anchors; keeps columns, crop, mode and boxes untouched. */
    fun withSuggestedRows(edit: Edit, suggestions: List<Float>, merge: Boolean, width: Int, height: Int): Edit {
        val base = if (merge) edit.rows else emptyList()
        val rows = (base + suggestions.map { Cut(position = it) }).sortedBy { it.position }
        val unique = mutableListOf<Cut>()
        for (cut in rows) {
            if (cut.position < edit.crop.top + gap(height) || cut.position > edit.crop.bottom - gap(height)) continue
            if (unique.lastOrNull()?.let { cut.position - it.position >= gap(height) } == false) continue
            unique += cut
        }
        return inherit(edit, edit.copy(rows = unique.take(MAX_CUTS)))
    }

    fun validate(page: Page) {
        require(page.width in 1..32767 && page.height in 1..32767 && page.width.toLong() * page.height <= 48_000_000) { "图片尺寸超过限制" }
        require(page.edit.crop.valid()) { "裁边数据无效" }
        for (lines in listOf(LineSet(page.edit.rows, page.edit.crop.top, page.edit.crop.bottom, page.height), LineSet(page.edit.cols, page.edit.crop.left, page.edit.crop.right, page.width))) {
            require(lines.cuts.size <= MAX_CUTS && lines.cuts.map { it.id }.distinct().size == lines.cuts.size)
            val values = listOf(lines.start) + lines.cuts.map { it.position } + lines.end
            require(values.all { it.isFinite() } && values.zipWithNext().all { it.second - it.first >= gap(lines.dimension) - .000001f }) { "切线数据无效" }
        }
        require(page.edit.boxes.size <= MAX_BOXES && page.edit.boxes.map { it.id }.distinct().size == page.edit.boxes.size)
        require(page.edit.boxes.all { it.bounds.valid() && it.bounds.pixels(page.width, page.height).let { p -> p.width >= 2 && p.height >= 2 } }) { "框选数据无效" }
    }

    private data class LineSet(val cuts: List<Cut>, val start: Float, val end: Float, val dimension: Int)
}

/** Bounded undo/redo of edit metadata only; the original image is never touched. */
class EditHistory(private val limit: Int = 60) {
    private val past = ArrayDeque<Edit>()
    private val future = ArrayDeque<Edit>()
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()
    fun push(before: Edit, after: Edit) {
        if (before == after) return
        past.addLast(before); if (past.size > limit) past.removeFirst(); future.clear()
    }
    fun undo(current: Edit): Edit? = if (past.isEmpty()) null else { future.addLast(current); past.removeLast() }
    fun redo(current: Edit): Edit? = if (future.isEmpty()) null else { past.addLast(current); future.removeLast() }
    fun clear() { past.clear(); future.clear() }
}
