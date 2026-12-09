package app.mathslice.mobile.ocr

import app.mathslice.mobile.core.anchor.AnchorBand
import app.mathslice.mobile.core.anchor.AnchorPlanner
import app.mathslice.mobile.core.anchor.DetectionGeometry
import app.mathslice.mobile.core.anchor.LineCandidate
import app.mathslice.mobile.core.anchor.RowProposer
import app.mathslice.mobile.core.model.Bounds

/** Reviewable row suggestion produced by [OcrEngine.analyze]. */
data class RowSuggestion(
    val rows: List<Float>,
    val whitespaceRows: List<Float> = emptyList(),
    val detectedBoxes: Int = 0,
    val anchorCount: Int = 0,
    val anchorSamples: List<String> = emptyList(),
    /** First recognized line texts, truncated; for auditing accuracy on real pages. */
    val recognisedSamples: List<String> = emptyList(),
    val usedAnchors: Boolean = false,
    val recognised: Boolean = false,
    val detectorTier: String? = null,
    val recognizerTier: String? = null,
    val elapsedMs: Long = 0,
    /** Expected question count for this page (rows + 1). */
    val questions: Int = 0,
    /** 0..1; low values mean the result is only a rough starting point. */
    val confidence: Float = 0f,
    val blockCount: Int = 0,
    /** Detected text-line boxes (page-normalized); cuts must never fall inside one. */
    val lineBoxes: List<Bounds> = emptyList(),
    val note: String? = null
)

private fun detectedLines(boxes: List<Bounds>, crop: Bounds): List<Bounds> {
    val inside = boxes.map { it.intersect(crop) }.filter { it.valid() && it.height > .001f }
    return DetectionGeometry.groupLines(inside)
        .map { group -> AnchorBand.union(group) }
        .sortedBy { it.top }
}

object SuggestionBuilder {
    fun build(
        boxes: List<Bounds>,
        anchors: List<LineCandidate>,
        crop: Bounds,
        elapsedMs: Long,
        recognised: Boolean,
        detectorTier: String? = null,
        recognizerTier: String? = null,
        recognisedSamples: List<String> = emptyList()
    ): RowSuggestion {
        val whitespace = DetectionGeometry.suggestRows(boxes, crop)
        val classified = AnchorPlanner.classify(anchors).sortedBy { it.bounds.top }
        val compoundPage = classified.any { it.child != null }
        val usable = classified.filter { anchor ->
            !compoundPage || anchor.child != null || anchor.number.kind != app.mathslice.mobile.core.anchor.QuestionNumber.Kind.CIRCLED
        }
        val anchorCuts = usable.drop(1)
            .map { it.bounds.top - .002f }
            .filter { it > crop.top && it < crop.bottom }
        val plan = AnchorPlanner.plan(anchors, whitespace, crop)
        val proposal = RowProposer.propose(boxes, anchorCuts, crop)
        return RowSuggestion(
            rows = proposal.rows,
            whitespaceRows = whitespace,
            detectedBoxes = boxes.size,
            anchorCount = AnchorPlanner.cutAnchors(plan.anchors).size,
            anchorSamples = AnchorPlanner.samples(plan.anchors),
            recognisedSamples = recognisedSamples,
            usedAnchors = proposal.anchorCuts.isNotEmpty(),
            recognised = recognised,
            detectorTier = detectorTier,
            recognizerTier = recognizerTier,
            elapsedMs = elapsedMs,
            questions = proposal.questions,
            confidence = proposal.confidence,
            blockCount = proposal.blockCount,
            lineBoxes = detectedLines(boxes, crop),
            note = proposal.note ?: plan.notes
        )
    }
}
