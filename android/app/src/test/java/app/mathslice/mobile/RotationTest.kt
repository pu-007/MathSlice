package app.mathslice.mobile

import app.mathslice.mobile.core.model.*
import org.junit.Assert.*
import org.junit.Test

class RotationTest {

    private fun page(edit: Edit = Edit(), width: Int = 1200, height: Int = 1800) =
        Page(name = "p", width = width, height = height, fingerprint = "x", edit = edit)

    @Test fun quarterTurnMapsPointsAndKeepsThemInRange() {
        // Clockwise: top-left goes to top-right.
        assertEquals(1f to 0f, RotationMath.point(0f, 0f, Rotation.CLOCKWISE))
        assertEquals(0f to 0f, RotationMath.point(0f, 1f, Rotation.CLOCKWISE))
        assertEquals(0f to 1f, RotationMath.point(1f, 1f, Rotation.CLOCKWISE))
        assertEquals(1f to 1f, RotationMath.point(1f, 0f, Rotation.CLOCKWISE))
        // Counter-clockwise is the inverse.
        assertEquals(0f to 1f, RotationMath.point(0f, 0f, Rotation.COUNTER_CLOCKWISE))
        // Four quarter turns are identity.
        assertEquals(0.25f to 0.75f, RotationMath.point(0.25f, 0.75f, Rotation.NONE))
    }

    @Test fun rotationSizeSwapsOnlyOnQuarterTurns() {
        assertEquals(1200 to 1800, Rotation.NONE.size(1200, 1800))
        assertEquals(1800 to 1200, Rotation.CLOCKWISE.size(1200, 1800))
        assertEquals(1200 to 1800, Rotation.HALF.size(1200, 1800))
        assertEquals(1800 to 1200, Rotation.COUNTER_CLOCKWISE.size(1200, 1800))
    }

    @Test fun horizontalCutBecomesVerticalAfterQuarterTurn() {
        val edit = Edit(rows = listOf(Cut("r1", .25f), Cut("r2", .75f)), cols = listOf(Cut("c1", .3f)))
        val rotated = RotationMath.edit(edit, Rotation.CLOCKWISE)
        assertEquals("横线应变为竖线", 1, rotated.rows.size)
        assertEquals(listOf("c1"), rotated.rows.map { it.id })
        assertEquals(setOf("r1", "r2"), rotated.cols.map { it.id }.toSet())
        // Clockwise maps the left edge to the top edge, so an old vertical 0.3 becomes a horizontal
        // 0.3, and an old horizontal 0.25 becomes a vertical 0.75.
        assertEquals(.3f, rotated.rows.single().position, .0001f)
        assertEquals(setOf(.75f, .25f), rotated.cols.map { it.position }.toSet())
    }

    @Test fun halfTurnKeepsAxesAndMirrorsPositions() {
        val edit = Edit(rows = listOf(Cut("r", .2f)), cols = listOf(Cut("c", .3f)))
        val rotated = RotationMath.edit(edit, Rotation.HALF)
        assertEquals(listOf("r"), rotated.rows.map { it.id })
        assertEquals(listOf("c"), rotated.cols.map { it.id })
        assertEquals(.8f, rotated.rows.single().position, .0001f)
        assertEquals(.7f, rotated.cols.single().position, .0001f)
    }

    @Test fun boxesAndCropRotateAsAreas() {
        val edit = Edit(crop = Bounds(.1f, .2f, .9f, .8f), boxes = listOf(Extraction(bounds = Bounds(.1f, .1f, .4f, .3f))))
        val rotated = RotationMath.edit(edit, Rotation.CLOCKWISE)
        val box = rotated.boxes.single().bounds
        // Old top-left area lands in the top-right region after a clockwise turn.
        assertTrue(box.left > .5f)
        assertTrue(rotated.crop.width > 0 && rotated.crop.height > 0)
        assertTrue(rotated.crop.valid())
    }

    @Test fun exclusionSurvivesRotation() {
        val base = Edit(rows = listOf(Cut("r", .5f)))
        val ignored = Geometry.regions(base).last().let { Geometry.toggle(base, it.id) }
        val rotated = RotationMath.edit(ignored, Rotation.CLOCKWISE)
        assertTrue("忽略区域应随旋转保留", rotated.excluded.isNotEmpty())
        assertEquals(2, Geometry.regions(rotated).size)
        assertTrue(Geometry.regions(rotated).any { it.excluded })
    }

    @Test fun fourQuarterTurnsRestoreOriginalGeometry() {
        var edit = Geometry.defaults(3).copy(boxes = listOf(Extraction(bounds = Bounds(.2f, .3f, .6f, .7f))))
        repeat(4) { edit = RotationMath.edit(edit, Rotation.CLOCKWISE) }
        val rows = edit.rows.map { it.position }
        val expected = Geometry.defaults(3).rows.map { it.position }
        assertEquals(expected.size, rows.size)
        expected.zip(rows).forEach { (a, b) -> assertEquals(a, b, .0001f) }
        assertEquals(Bounds(.2f, .3f, .6f, .7f).left, edit.boxes.single().bounds.left, .0001f)
    }

    @Test fun rotatePageSwapsDimensionsAndEditTogether() {
        val rotated = RotationMath.page(page(), Rotation.CLOCKWISE)
        assertEquals(1800, rotated.width)
        assertEquals(1200, rotated.height)
        Geometry.validate(rotated)
    }

    @Test fun rotatedCutsStayAscendingSoSavedEditsValidate() {
        val edit = Geometry.defaults(3).copy(cols = listOf(Cut("c1", .3f), Cut("c2", .6f)))
        Rotation.entries.filter { it != Rotation.NONE }.forEach { turn ->
            val rotated = RotationMath.page(page(edit), turn)
            assertEquals(rotated.edit.rows.sortedBy { it.position }, rotated.edit.rows)
            assertEquals(rotated.edit.cols.sortedBy { it.position }, rotated.edit.cols)
            Geometry.validate(rotated)
        }
    }

    @Test fun rotateActionsCycleAndAreReversible() {
        assertEquals(Rotation.CLOCKWISE, Rotation.NONE.clockwise())
        assertEquals(Rotation.COUNTER_CLOCKWISE, Rotation.NONE.counterClockwise())
        assertEquals(Rotation.NONE, Rotation.CLOCKWISE.counterClockwise())
        assertEquals(Rotation.NONE, Rotation.CLOCKWISE.clockwise().clockwise().clockwise())
    }

    @Test fun rotationNameRoundTripsThroughItsStringForm() {
        // org.json is not available on the JVM; the codec itself is covered on-device. Here we guard
        // the enum contract the codec relies on.
        Rotation.entries.forEach { rotation ->
            assertEquals(rotation, Rotation.ofName(rotation.name))
        }
        assertEquals(Rotation.NONE, Rotation.ofName(null))
        assertEquals(Rotation.NONE, Rotation.ofName("garbage"))
        assertEquals(Rotation.NONE, Rotation.of(4))
        assertEquals(Rotation.CLOCKWISE, Rotation.of(-3))
    }
}
