package app.mathslice.mobile.core.anchor

import app.mathslice.mobile.core.model.Bounds
import kotlin.math.max
import kotlin.math.min

/** One detected text line: pixel-normalized bounds plus optional recognized left-band text. */
data class LineCandidate(val bounds: Bounds, val text: String? = null, val confidence: Float = 0f)

enum class AnchorStrength { STRONG, WEAK, NONE }

data class Anchor(
    val bounds: Bounds,
    val number: QuestionNumber,
    val strength: AnchorStrength,
    /** Second-level label from `1.(a)` style compounds, if any. */
    val child: QuestionNumber? = null,
    /** Recognizer confidence for the band, kept for diagnostics rather than gating. */
    val confidence: Float = 0f
)

data class RowPlan(
    val rows: List<Float>,
    val anchors: List<Anchor>,
    val whitespaceRows: List<Float>,
    /** True when at least one anchor survived monotonicity and dedupe checks. */
    val usedAnchors: Boolean,
    val monotonic: Boolean,
    val notes: String? = null
)

/**
 * Builds row-cut suggestions from two independent signals:
 * 1. vertical whitespace between content bands, and
 * 2. question-number anchors at line starts (`1.`, `(a)`, `①`, `1.(1)`).
 *
 * Anchors win over whitespace when both propose nearly the same cut, because whitespace is easily
 * broken by figures and tables.
 */
object AnchorPlanner {
    /** Minimum spacing between two accepted cuts, as a fraction of page height. */
    const val MIN_ROW_GAP = .012f
    /** Anchors closer than this are treated as one (OCR duplicate of the same number). */
    private const val DUPLICATE_GAP = .02f
    private const val MAX_ROWS = 32

    fun classify(lines: List<LineCandidate>): List<Anchor> = lines.mapNotNull { line ->
        val text = line.text?.trim().orEmpty()
        if (text.isEmpty()) return@mapNotNull null
        val compound = QuestionNumberParser.parseCompound(text)
        val outer = compound?.first ?: QuestionNumberParser.parse(text) ?: QuestionNumberParser.parseRoman(text)
        if (outer == null) return@mapNotNull null
        // Question numbers start at 1; a stray `0.` is maths prose, not a question.
        if (outer.primary < 1) return@mapNotNull null
        // If either level needed repair, the whole label counts as repaired.
        val repaired = outer.approximate || compound?.second?.approximate == true
        // Structure is the real signal: a strict parse of digits/brackets/① is almost never noise,
        // so it cuts. A repaired prefix still cuts but is reported as weaker evidence.
        val strength = if (repaired) AnchorStrength.WEAK else AnchorStrength.STRONG
        Anchor(line.bounds, outer.copy(approximate = repaired), strength, compound?.second, line.confidence)
    }

    /**
     * @param lines detected lines with optional text, in page order
     * @param whitespaceRows cuts proposed by pure whitespace analysis
     * @param crop retained area; cuts outside it are dropped
     */
    fun plan(lines: List<LineCandidate>, whitespaceRows: List<Float>, crop: Bounds = Bounds()): RowPlan {
        val anchors = classify(lines.filter { it.bounds.intersect(crop).valid() }).sortedBy { it.bounds.top }
        // Confusion-repaired numbers are structurally verified (digits + brackets), so they may cut
        // even at low model confidence. Plain low-confidence text may not, because it can be noise.
        // Every balanced/recognisable label is a candidate: strict parses are reliable, and
        // repaired ones are structurally verified (digits + brackets) so they still cut.
        val compound = anchors.any { it.child != null }
        val candidates = anchors.filter { !compound || it.child != null || it.number.kind != QuestionNumber.Kind.CIRCLED }
        val monotonic = isMonotonic(candidates)
        val accepted = if (!monotonic) emptyList() else dedupe(candidates)
        val anchorCuts = accepted.map { anchor -> visibleCut(anchor) }
            .filter { it > crop.top + MIN_ROW_GAP && it < crop.bottom - MIN_ROW_GAP }
        val merged = merge(anchorCuts, whitespaceRows.filter { it > crop.top + MIN_ROW_GAP && it < crop.bottom - MIN_ROW_GAP })
        return RowPlan(
            rows = merged.take(MAX_ROWS),
            anchors = accepted,
            whitespaceRows = whitespaceRows,
            usedAnchors = anchorCuts.isNotEmpty(),
            monotonic = monotonic,
            notes = when {
                !monotonic -> "序号不连续，已退回空白建议"
                anchors.isNotEmpty() && anchorCuts.isEmpty() -> "识别到序号但无法定位切分点"
                else -> null
            }
        )
    }

    /**
     * Cuts a little above the number so the number stays with its question. The offset is capped
     * so a tall detected line does not push the cut into the previous question.
     */
    private fun visibleCut(anchor: Anchor): Float {
        val height = anchor.bounds.height
        return max(0f, anchor.bounds.top - min(height * .35f, .012f))
    }

    /** Anchors must be (almost) non-decreasing; one allowed step back tolerates OCR noise. */
    private fun isMonotonic(anchors: List<Anchor>): Boolean {
        val values = anchors.map { it.number.primary }
        if (values.size < 3) return true
        var regressions = 0
        for (i in 1 until values.size) if (values[i] < values[i - 1]) regressions++
        return regressions <= max(1, values.size / 6)
    }

    private fun dedupe(anchors: List<Anchor>): List<Anchor> {
        val result = mutableListOf<Anchor>()
        for (anchor in anchors) {
            val previous = result.lastOrNull()
            if (previous != null && anchor.bounds.top - previous.bounds.top < DUPLICATE_GAP) continue
            result += anchor
        }
        return result
    }

    /** Unions anchor and whitespace cuts, keeping anchors when the two nearly coincide. */
    private fun merge(anchorCuts: List<Float>, whitespaceRows: List<Float>): List<Float> {
        val all = mutableListOf<Float>()
        for (cut in anchorCuts) if (all.none { kotlin.math.abs(it - cut) < MIN_ROW_GAP / 2 }) all += cut
        for (cut in whitespaceRows) if (all.none { kotlin.math.abs(it - cut) < MIN_ROW_GAP }) all += cut
        return all.sorted()
    }

    /** Anchors that actually produced a cut, regardless of strict/repaired classification. */
    fun cutAnchors(anchors: List<Anchor>): List<Anchor> = anchors.distinctBy { it.bounds.top }

    /** Short human-readable samples of recognized numbers for the confirmation dialog. */
    fun samples(anchors: List<Anchor>, limit: Int = 4): List<String> =
        cutAnchors(anchors).map { it.number.display }.distinct().take(limit)
}
