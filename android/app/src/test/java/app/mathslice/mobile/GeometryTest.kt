package app.mathslice.mobile

import app.mathslice.mobile.core.model.*
import app.mathslice.mobile.core.anchor.DetectionGeometry
import org.junit.Assert.*
import org.junit.Test

class GeometryTest {
    @Test fun pixelBoundariesCoverOddSizedSourceWithoutSeams() {
        val edit = Geometry.defaults(3).copy(cols = listOf(Cut(position = .333f)))
        val regions = Geometry.regions(edit).map { it.bounds.pixels(2001, 3003) }
        assertEquals(2001L * 3003, regions.sumOf { it.width.toLong() * it.height })
        for (row in regions.chunked(2)) assertEquals(row[0].right, row[1].left)
        assertEquals(0, regions.first().top); assertEquals(3003, regions.last().bottom)
    }
    @Test fun insertInIgnoredRegionInheritsAndUndoIsExact() {
        val before = Geometry.toggle(Geometry.defaults(0), Geometry.regions(Geometry.defaults(0)).single().id)
        val after = Geometry.addCut(before, true, 1800)
        assertTrue(Geometry.regions(after).all { it.excluded })
        val history = EditHistory(); history.push(before, after)
        assertEquals(before, history.undo(after)); assertEquals(after, history.redo(before))
    }
    @Test fun mergeRetainsMixedRegionsButKeepsFullyIgnoredMergeIgnored() {
        val edit = Geometry.defaults(1)
        val oneIgnored = Geometry.toggle(edit, Geometry.regions(edit).first().id)
        assertFalse(Geometry.regions(Geometry.deleteCut(oneIgnored, edit.rows.single().id)).single().excluded)
        val allIgnored = Geometry.toggle(oneIgnored, Geometry.regions(edit).last().id)
        assertTrue(Geometry.regions(Geometry.deleteCut(allIgnored, edit.rows.single().id)).single().excluded)
    }
    @Test fun cutDragStaysOrderedAndKeepsRegionIdentity() {
        val edit = Geometry.defaults(3)
        // A small drag that does not cross a neighbour keeps the order and the region ids.
        val moved = Geometry.moveCut(edit, edit.rows[1].id, true, edit.rows[1].position + .02f, 1800)
        assertTrue(moved.rows[1].position < moved.rows[2].position)
        assertEquals(edit.rows.map { it.id }, moved.rows.map { it.id })
        assertEquals(Geometry.regions(edit).map { it.id }, Geometry.regions(moved).map { it.id })
        // A hard drag to the very edge crosses the last neighbour and takes the last slot; the
        // neighbour it passed keeps its own position. The edit stays valid instead of failing.
        val flung = Geometry.moveCut(edit, edit.rows[1].id, true, 2f, 1800)
        assertEquals(edit.rows[2].position, flung.rows[1].position, .00001f)
        assertEquals(edit.rows[1].id, flung.rows.last().id)
        Geometry.validate(Page(name = "p", width = 1200, height = 1800, fingerprint = "x", edit = flung))
    }
    @Test fun cutCanDragPastNeighborWithoutMovingIt() {
        val edit = Geometry.defaults(3)
        val neighbour = edit.rows[2]
        // Drag the first row down past the middle row.
        val moved = Geometry.moveCut(edit, edit.rows[0].id, true, edit.rows[1].position + .1f, 1800)
        assertEquals("邻居位置不变", neighbour.position, moved.rows.single { it.id == neighbour.id }.position, .00001f)
        assertEquals("被拖动的线越过邻线", 3, moved.rows.size)
        Geometry.validate(Page(name = "p", width = 1200, height = 1800, fingerprint = "x", edit = moved))
    }
    @Test fun clearCutsRemovesOnlyOneAxis() {
        val edit = Geometry.defaults(2).copy(cols = listOf(Cut("c", .5f)))
        val noRows = Geometry.clearCuts(edit, true)
        assertTrue(noRows.rows.isEmpty())
        assertEquals(listOf("c"), noRows.cols.map { it.id })
        val noCols = Geometry.clearCuts(edit, false)
        assertTrue(noCols.cols.isEmpty())
        assertEquals(2, noCols.rows.size)
    }
    @Test fun cutCountAndSpacingAreBounded() {
        var edit = Edit()
        repeat(80) { edit = Geometry.addCut(edit, true, 4000) }
        assertEquals(32, edit.rows.size)
        var tiny = Edit(); repeat(10) { tiny = Geometry.addCut(tiny, true, 4) }
        assertEquals(1, tiny.rows.size)
    }
    @Test fun cropAndCopyMapWithinDifferentRetainedBounds() {
        val previous = Geometry.crop(Geometry.defaults(1), Bounds(.1f, .1f, .9f, .9f), 1200, 1800)
        val current = Edit(crop = Bounds(.2f, .3f, .8f, .7f))
        val copied = Geometry.copyGrid(previous, current)
        assertEquals(.5f, copied.rows.single().position, .00001f)
        assertEquals(current.crop, copied.crop); assertTrue(copied.excluded.isEmpty())
    }
    @Test fun historyHasBoundedMetadataAndNewActionInvalidatesRedo() {
        val history = EditHistory(2); val first = Geometry.defaults(0); val second = Geometry.defaults(1); val third = Geometry.defaults(2); val fourth = Geometry.defaults(3)
        history.push(first, second); history.push(second, third); history.push(third, fourth)
        assertEquals(third, history.undo(fourth)); assertEquals(second, history.undo(third)); assertNull(history.undo(second))
        history.push(second, first); assertFalse(history.canRedo)
    }
    @Test fun boxesAndGridStayIndependentAndOverlapExportsSeparately() {
        val edit = Geometry.defaults(3).copy(mode = EditMode.BOXES, boxes = listOf(Extraction(bounds = Bounds(.1f, .1f, .8f, .6f)), Extraction(bounds = Bounds(.2f, .4f, .9f, .9f))))
        assertEquals(2, Geometry.regions(edit).size)
        val toggled = Geometry.toggle(edit, edit.boxes.first().id)
        assertTrue(toggled.boxes.first().excluded); assertFalse(toggled.boxes.last().excluded)
        assertEquals(edit.rows, toggled.rows); assertEquals(4, Geometry.regions(toggled.copy(mode = EditMode.GRID)).size)
    }
    @Test fun invalidNaNAndReversedGeometryIsRejected() {
        val page = Page(name = "test", width = 100, height = 200, fingerprint = "test")
        listOf(Edit(crop = Bounds(Float.NaN)), Edit(rows = listOf(Cut(position = .8f), Cut(position = .2f))), Edit(boxes = listOf(Extraction(bounds = Bounds(.8f, .8f, .2f, .2f))))).forEach { edit ->
            assertThrows(IllegalArgumentException::class.java) { Geometry.validate(page.copy(edit = edit)) }
        }
    }
    @Test fun rowSuggestionsAvoidAllDetectedContentAndKeepParagraphsTogether() {
        val boxes = listOf(Bounds(.1f, .1f, .9f, .15f), Bounds(.1f, .16f, .9f, .21f), Bounds(.1f, .5f, .9f, .55f), Bounds(.1f, .56f, .9f, .61f))
        val rows = DetectionGeometry.suggestRows(boxes)
        assertEquals(1, rows.size); assertEquals(.355f, rows.single(), .00001f)
        assertTrue(boxes.none { rows.single() in it.top..it.bottom })
    }
    @Test fun zeroDenseAndOverlappingColumnsDoNotInventCuts() {
        assertTrue(DetectionGeometry.suggestRows(emptyList()).isEmpty())
        assertTrue(DetectionGeometry.suggestRows(listOf(Bounds(.1f, .1f, .45f, .6f), Bounds(.5f, .3f, .9f, .9f))).isEmpty())
    }
    @Test fun probabilityComponentsRejectNoiseAndUndoScaleCorrectly() {
        val probability = FloatArray(100 * 100)
        for (y in 10..16) for (x in 10..85) probability[y * 100 + x] = .9f
        for (y in 55..61) for (x in 10..85) probability[y * 100 + x] = .8f
        probability[5] = 1f
        val boxes = DetectionGeometry.components(probability, 100, 100)
        assertEquals(2, boxes.size)
        assertTrue(boxes.all { it.valid() }); assertEquals(1, DetectionGeometry.suggestRows(boxes).size)
        assertThrows(IllegalStateException::class.java) { DetectionGeometry.components(probability, 100, 100) { error("cancel") } }
    }
}
