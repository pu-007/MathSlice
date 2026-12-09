package app.mathslice.mobile.core.model

/**
 * Lossless quarter-turn rotation stored in the edit, so the original stays untouched and the
 * rotation is undoable. [quarterTurns] is always 0..3 (0/90/180/270° clockwise).
 */
enum class Rotation(val quarterTurns: Int) {
    NONE(0), CLOCKWISE(1), HALF(2), COUNTER_CLOCKWISE(3);

    fun clockwise(): Rotation = of(quarterTurns + 1)
    fun counterClockwise(): Rotation = of(quarterTurns + 3)

    /** Dimensions after this rotation is applied to [width] x [height]. */
    fun size(width: Int, height: Int): Pair<Int, Int> =
        if (quarterTurns % 2 == 0) width to height else height to width

    val isQuarterTurn get() = quarterTurns % 2 == 1

    companion object {
        fun of(turns: Int): Rotation = entries[((turns % 4) + 4) % 4]
        fun ofName(name: String?): Rotation = entries.firstOrNull { it.name == name } ?: NONE
    }
}

/**
 * Pure rotation of page coordinates and edits.
 *
 * A quarter turn physically turns a horizontal cut into a vertical one, so rows and columns swap;
 * boxes and the crop rectangle are rotated as areas, and exclusion is re-derived from area coverage
 * instead of string-patching region ids.
 */
object RotationMath {
    /** Old orientation point -> same physical point after [rotation] (clockwise). */
    fun point(x: Float, y: Float, rotation: Rotation): Pair<Float, Float> = when (rotation) {
        Rotation.NONE -> x to y
        Rotation.CLOCKWISE -> (1f - y) to x
        Rotation.HALF -> (1f - x) to (1f - y)
        Rotation.COUNTER_CLOCKWISE -> y to (1f - x)
    }

    fun bounds(bounds: Bounds, rotation: Rotation): Bounds {
        if (rotation == Rotation.NONE) return bounds
        val a = point(bounds.left, bounds.top, rotation)
        val b = point(bounds.right, bounds.bottom, rotation)
        return Bounds(
            minOf(a.first, b.first), minOf(a.second, b.second),
            maxOf(a.first, b.first), maxOf(a.second, b.second)
        )
    }

    /**
     * Rotates an edit. [width]/[height] are the dimensions *before* the rotation; pass the page size
     * only to document intent, since all math is normalized.
     */
    fun edit(edit: Edit, rotation: Rotation): Edit {
        if (rotation == Rotation.NONE) return edit
        val quarter = rotation.isQuarterTurn
        // A line at normalized position p along its axis maps to a line in the other axis.
        fun map(line: Bounds): Bounds = bounds(line, rotation)
        fun cuts(lines: List<Cut>, horizontal: Boolean): List<Cut> = lines.map { cut ->
            val line = if (horizontal) Bounds(0f, cut.position, 1f, cut.position) else Bounds(cut.position, 0f, cut.position, 1f)
            val mapped = map(line)
            Cut(cut.id, if (horizontal == quarter) mapped.left else mapped.top)
        }
        // A quarter turn can mirror an axis (p -> 1 - p). Cuts must stay ascending or validation
        // rejects the saved edit with "切线数据无效".
        val rows = cuts(edit.rows, true).sortedBy { it.position }
        val cols = cuts(edit.cols, false).sortedBy { it.position }
        val oldIgnored = Geometry.regions(edit).filter { it.excluded }.map { bounds(it.bounds, rotation) }
        val rotated = edit.copy(
            rows = if (quarter) cols else rows,
            cols = if (quarter) rows else cols,
            crop = bounds(edit.crop, rotation),
            boxes = edit.boxes.map { it.copy(bounds = bounds(it.bounds, rotation)) },
            excluded = emptySet()
        )
        val inherited = Geometry.regions(rotated).filter { region ->
            val area = region.bounds.width * region.bounds.height
            val covered = oldIgnored.sumOf { old ->
                old.intersect(region.bounds).let { i -> if (i.valid()) (i.width * i.height).toDouble() else 0.0 }
            }
            covered >= area * .99999
        }.map { it.id }.toSet()
        return rotated.copy(excluded = inherited)
    }

    /**
     * Applies [rotation] to a page's size and edit together, and records the accumulated turn in
     * `edit.rotation` so the exporter and preview know to transform the original.
     */
    fun page(page: Page, rotation: Rotation): Page {
        if (rotation == Rotation.NONE) return page
        val (width, height) = rotation.size(page.width, page.height)
        val accumulated = Rotation.of(page.edit.rotation.quarterTurns + rotation.quarterTurns)
        return page.copy(
            width = width,
            height = height,
            edit = edit(page.edit, rotation).copy(rotation = accumulated)
        )
    }
}
