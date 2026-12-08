package app.mathslice.mobile.ocr

import app.mathslice.mobile.core.anchor.AnchorPlanner
import app.mathslice.mobile.core.anchor.AnchorStrength
import app.mathslice.mobile.core.anchor.DetectionGeometry
import app.mathslice.mobile.core.anchor.LineCandidate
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
    val note: String? = null
)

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
        val plan = AnchorPlanner.plan(anchors, whitespace, crop)
        return RowSuggestion(
            rows = plan.rows,
            whitespaceRows = whitespace,
            detectedBoxes = boxes.size,
            anchorCount = AnchorPlanner.cutAnchors(plan.anchors).size,
            anchorSamples = AnchorPlanner.samples(plan.anchors),
            recognisedSamples = recognisedSamples,
            usedAnchors = plan.usedAnchors,
            recognised = recognised,
            detectorTier = detectorTier,
            recognizerTier = recognizerTier,
            elapsedMs = elapsedMs,
            note = plan.notes
        )
    }
}
