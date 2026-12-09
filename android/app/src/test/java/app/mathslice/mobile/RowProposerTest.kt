package app.mathslice.mobile

import app.mathslice.mobile.core.anchor.RowProposer
import app.mathslice.mobile.core.model.Bounds
import org.junit.Assert.*
import org.junit.Test

/**
 * Behaviour of the automatic row proposal. The product assumption is explicit: a homework page
 * holds about 1–6 questions (usually 3–4), the result is a rough starting point, and a cut must
 * never run through text.
 */
class RowProposerTest {
    @Test fun narrowCropWithoutRoomForACut() {
        val crop = Bounds(0f, .49f, 1f, .51f)
        assertTrue(RowProposer.propose(emptyList(), listOf(.50f), crop).rows.isEmpty())
    }

    @Test fun moreThanSevenQuestionsCanBeSeparated() {
        val boxes = page(questions = 9, linesPerQuestion = 2, lineHeight = .012f, gap = .025f)
        val proposal = RowProposer.propose(boxes, emptyList(), Bounds())
        assertEquals(8, proposal.rows.size)
    }


    /** A page with [questions] evenly spaced four-line blocks starting at [start]. */
    private fun page(
        questions: Int,
        linesPerQuestion: Int = 4,
        lineHeight: Float = .022f,
        start: Float = .05f,
        gap: Float = .06f
    ): List<Bounds> = buildList {
        var y = start
        repeat(questions) {
            repeat(linesPerQuestion) {
                add(Bounds(.08f, y, .9f, y + lineHeight))
                y += lineHeight + .006f
            }
            y += gap
        }
    }

    @Test fun fourQuestionsWithOneRecognizedNumberStillProduceThreeCuts() {
        // The reported bug: four questions, dozens of detected boxes, one number, one line.
        val boxes = page(questions = 4)
        // Only the first number was recognized, so anchors alone would give a single cut.
        val anchors = listOf(.048f)
        val proposal = RowProposer.propose(boxes, anchors, Bounds())
        assertEquals(3, proposal.rows.size)
        assertEquals(4, proposal.questions)
    }

    @Test fun cutsLandAboveTextAndNeverInsideAGlyph() {
        val boxes = page(questions = 4)
        val proposal = RowProposer.propose(boxes, emptyList(), Bounds())
        assertTrue(proposal.rows.isNotEmpty())
        for (cut in proposal.rows) {
            for (box in boxes) {
                assertFalse("切点 $cut 落在文字框 $box 内部", cut > box.top + .0005f && cut < box.bottom - .0005f)
            }
        }
    }

    @Test fun tightSpacingAndLooseSpacingBothResolveToFourQuestions() {
        val tight = RowProposer.propose(page(questions = 4, gap = .018f, lineHeight = .02f), emptyList(), Bounds())
        val loose = RowProposer.propose(page(questions = 4, gap = .16f, lineHeight = .026f), emptyList(), Bounds())
        assertEquals(3, tight.rows.size)
        assertEquals(3, loose.rows.size)
    }

    @Test fun threeQuestionsArePreferredOverOverSplitting() {
        val proposal = RowProposer.propose(page(questions = 3, linesPerQuestion = 5), emptyList(), Bounds())
        assertEquals(2, proposal.rows.size)
        assertEquals(3, proposal.questions)
    }

    @Test fun singleQuestionPageProducesNoCuts() {
        val derivation = List(10) { i -> Bounds(.1f, .1f + i * .045f, .9f, .125f + i * .045f) }
        assertTrue(RowProposer.propose(derivation, emptyList(), Bounds()).rows.isEmpty())
        val proposal = RowProposer.propose(page(questions = 1, linesPerQuestion = 8), emptyList(), Bounds())
        assertTrue("均匀的一整题不应被切", proposal.rows.isEmpty())
        assertEquals(1, proposal.questions)
    }

    @Test fun sixQuestionsStayWithinTheReviewLimit() {
        val proposal = RowProposer.propose(page(questions = 6, linesPerQuestion = 3, gap = .03f), emptyList(), Bounds())
        assertTrue(proposal.rows.isNotEmpty())
        assertTrue("横线数量必须可人工复核", proposal.rows.size <= RowProposer.MAX_CUTS)
        assertEquals(proposal.rows.size + 1, proposal.questions)
    }

    @Test fun dozensOfFragmentedBoxesDoNotBecomeDozensOfLines() {
        // Simulate a detector that fragmented each visual line into several boxes.
        val fragmented = page(questions = 4).flatMap { box ->
            listOf(
                box.copy(left = .08f, right = .4f),
                box.copy(left = .42f, right = .7f),
                box.copy(left = .72f, right = .9f)
            )
        }
        val proposal = RowProposer.propose(fragmented, emptyList(), Bounds())
        assertEquals(3, proposal.rows.size)
        assertTrue("检测框 ${fragmented.size} 个却只应给出少量横线", proposal.rows.size <= RowProposer.MAX_CUTS)
    }

    @Test fun twoOrderedNumbersBackUpTheBlockCuts() {
        val boxes = page(questions = 4)
        val anchors = listOf(boxes[4].top - .002f, boxes[8].top - .002f)
        val proposal = RowProposer.propose(boxes, anchors, Bounds())
        assertEquals(3, proposal.rows.size)
        assertTrue(proposal.anchorCuts.isNotEmpty())
        assertTrue("识别到序号时置信度应更高", proposal.confidence > .3f)
    }

    @Test fun cutsStayInsideTheCrop() {
        val crop = Bounds(0f, .2f, 1f, .8f)
        val proposal = RowProposer.propose(page(questions = 5), emptyList(), crop)
        assertTrue(proposal.rows.all { it > crop.top && it < crop.bottom })
    }

    @Test fun tinyContentReturnsNoCutsAndSaysSo() {
        val proposal = RowProposer.propose(listOf(Bounds(.1f, .1f, .9f, .12f)), emptyList(), Bounds())
        assertTrue(proposal.rows.isEmpty())
        assertNotNull(proposal.note)
    }

    @Test fun proposalsAreSortedAndSeparated() {
        val proposal = RowProposer.propose(page(questions = 5), emptyList(), Bounds())
        assertEquals(proposal.rows.sorted(), proposal.rows)
        proposal.rows.zipWithNext().forEach { (a, b) -> assertTrue(b - a > .01f) }
    }
}
