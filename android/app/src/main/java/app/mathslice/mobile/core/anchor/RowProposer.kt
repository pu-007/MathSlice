package app.mathslice.mobile.core.anchor

import app.mathslice.mobile.core.model.Bounds
import kotlin.math.abs
import kotlin.math.max

/** One accepted cut plus the evidence that produced it. */
private data class ScoredCut(val position: Float, val score: Float)

/** Result of [RowProposer.propose], shaped for the confirmation dialog. */
data class RowProposal(
    val rows: List<Float>,
    /** Rows + 1: how many question blocks the proposal expects on this page. */
    val questions: Int,
    val blockCuts: List<Float>,
    val anchorCuts: List<Float>,
    val blockCount: Int,
    /** 0..1; low values mean "rough position, please adjust". */
    val confidence: Float,
    val note: String? = null
)

/**
 * Proposes horizontal question cuts from three independent signals:
 *
 * 1. **content blocks** — detected boxes are merged into lines, then lines into blocks whose
 *    separation is judged against the page's own line rhythm. This is what turns "dozens of
 *    boxes" into a handful of questions and adapts to both tight and loose spacing.
 * 2. **question numbers** — recognized line-start numbers are strong evidence, but only when at
 *    least two appear in order. A single number is a hint, never a plan: the reported failure was
 *    exactly "one number, one line, four questions".
 * 3. **count prior** — a homework page holds roughly 1–6 questions (most often 3–4), so
 *    implausible clusterings are down-ranked rather than trusted blindly.
 *
 * Accepted cuts are snapped to just above the following text line, so no cut runs through glyphs
 * and the whitespace stays with the previous question ("留出思考的空白").
 */
object RowProposer {
    /** The user corrects these by hand; keep the result small and reviewable. */
    const val MAX_CUTS = 6
    private const val MIN_GAP = .012f
    private const val SNAP_PAD = .0018f
    private const val MAX_QUESTIONS = 7
    /** Anchor cuts are matched to block cuts within this distance. */
    private const val ANCHOR_MATCH = .035f

    private data class Grouping(
        val ranges: List<IntRange>,
        val separation: Float,
        val anchorAgreement: Float,
        val score: Float
    )

    fun propose(boxes: List<Bounds>, anchorCuts: List<Float>, crop: Bounds): RowProposal {
        val inside = boxes.map { it.intersect(crop) }.filter { it.valid() && it.height > .001f }
        val lines = DetectionGeometry.groupLines(inside)
            .map { group -> AnchorBand.union(group) }
            .sortedBy { it.top }
            .filter { it.bottom > crop.top && it.top < crop.bottom }

        if (lines.size < 2) {
            val snapped = snapAll(anchorCuts.map { ScoredCut(it, 2.5f) }, lines, crop)
            return RowProposal(
                rows = snapped,
                questions = snapped.size + 1,
                blockCuts = emptyList(),
                anchorCuts = snapped.take(if (anchorCuts.size >= 2) anchorCuts.size else 0),
                blockCount = lines.size,
                confidence = if (snapped.isEmpty()) .1f else .3f,
                note = if (snapped.isEmpty()) "内容太少，未找到切分点，保留当前切线" else null
            )
        }

        val gaps = lines.zipWithNext().map { (a, b) -> b.top - a.bottom }
        // Cuts that a block boundary would produce, so anchors can be matched by position.
        val boundaryCuts = lines.drop(1).map { it.top - SNAP_PAD }
        val grouping = bestGrouping(lines.size, gaps, lines.map { it.height }, boundaryCuts, anchorCuts)
        // Snug against the next block's top edge: the whitespace stays with the previous question
        // ("留出思考的空白") and the cut visibly sits on the text-box border.
        val blockCuts = grouping.ranges.dropLast(1).map { it.last }.map { index ->
            lines[index + 1].top - SNAP_PAD
        }

        // Two or more ordered numbers are reliable enough to lead the result.
        val trustedAnchors = if (anchorCuts.size >= 2) anchorCuts else emptyList()
        val merged = mutableListOf<ScoredCut>()
        for (cut in trustedAnchors) {
            if (merged.none { abs(it.position - cut) < MIN_GAP }) merged += ScoredCut(cut, 2.5f)
        }
        val blockScore = grouping.separation.coerceIn(.3f, 2f)
        for (cut in blockCuts) {
            if (merged.none { abs(it.position - cut) < MIN_GAP }) merged += ScoredCut(cut, blockScore)
        }

        val kept = merged.sortedByDescending { it.score }.take(MAX_CUTS)
        val snapped = snapAll(kept, lines, crop)
        val confidence = (
            grouping.separation.coerceIn(0f, 2.2f) / 2.2f * .65f +
                grouping.anchorAgreement.coerceIn(0f, 1f) * .35f
            ).coerceIn(0f, 1f)

        return RowProposal(
            rows = snapped,
            questions = snapped.size + 1,
            blockCuts = blockCuts.distinct(),
            anchorCuts = trustedAnchors,
            blockCount = grouping.ranges.size,
            confidence = confidence,
            note = noteFor(snapped, lines.size, anchorCuts, trustedAnchors, grouping)
        )
    }

    private fun noteFor(
        rows: List<Float>,
        lineCount: Int,
        anchors: List<Float>,
        trusted: List<Float>,
        grouping: Grouping
    ): String? = when {
        rows.isEmpty() -> "未找到可靠的题间空白，保留当前切线"
        rows.size == 1 && lineCount >= 10 -> "只找到 1 条横线，可能漏检，请手动补一两条"
        anchors.isEmpty() && lineCount >= 6 -> "未识别到题号，按题块空白建议，位置仅供参考"
        anchors.isNotEmpty() && trusted.isEmpty() -> "只识别到 1 个题号，已按题块空白补充"
        grouping.separation < 1f -> "题间距较紧，切线可能不准，请核对"
        else -> null
    }

    /**
     * Picks the split whose boundaries stand out most against the page's own line gaps.
     *
     * The score is dominated by the ratio "smallest boundary gap / largest intra-block gap": a real
     * question boundary is several times a line gap, while an even page never produces one. The
     * question-count prior only breaks ties and discourages implausible counts, so a six-question
     * page is not trimmed to four just because four is the common case.
     */
    private fun bestGrouping(
        lineCount: Int,
        gaps: List<Float>,
        heights: List<Float>,
        boundaryCuts: List<Float>,
        anchorCuts: List<Float>
    ): Grouping {
        val medianHeight = heights.sorted().let { it[it.size / 2] }.coerceAtLeast(.001f)
        val positive = gaps.filter { it > 0f }
        // A boundary must be visibly wider than any normal line gap, otherwise the page is uniform.
        val floorGap = max(medianHeight * .45f, (positive.maxOrNull() ?: 0f) * .35f)
        val thresholds = buildSet {
            positive.forEach { add(it) }
            listOf(.5f, .75f, 1f, 1.35f, 1.8f, 2.4f, 3.2f).forEach { add(medianHeight * it) }
        }
        var best: Grouping? = null
        for (threshold in thresholds) {
            if (!threshold.isFinite() || threshold <= 0f || threshold < floorGap) continue
            val ranges = mutableListOf<IntRange>()
            var start = 0
            for (i in 0 until lineCount - 1) {
                if (gaps[i] >= threshold) { ranges += start..i; start = i + 1 }
            }
            ranges += start until lineCount
            val questions = ranges.size
            if (questions < 2 || questions > MAX_QUESTIONS) continue
            val boundaries = ranges.dropLast(1).map { it.last }
            val boundaryGaps = boundaries.map { max(gaps[it], .0001f) }
            val intra = gaps.filterIndexed { i, _ -> i !in boundaries }.ifEmpty { listOf(0f) }
            val intraMax = intra.maxOrNull() ?: 0f
            // Ratio form: how much a boundary stands out from the widest line gap it competes with.
            val separation = boundaryGaps.min() / max(intraMax, medianHeight * .15f)
            if (separation < 1.6f) continue
            val countPenalty = if (questions in 2..6) 1f else .55f
            val agreement = if (anchorCuts.isEmpty()) 0f else {
                boundaries.count { i ->
                    val cut = boundaryCuts[i]
                    anchorCuts.any { abs(it - cut) < ANCHOR_MATCH }
                }.toFloat() / boundaries.size
            }
            val score = separation.coerceIn(0f, 6f) * (1f + agreement * 1.5f) * countPenalty
            if (best == null || score > best.score) {
                best = Grouping(ranges, separation, agreement, score)
            }
        }
        return best ?: Grouping(listOf(0 until lineCount), 0f, 0f, 0f)
    }

    /**
     * Moves cuts that landed inside text to just above that line, clips them to the crop and drops
     * duplicates. Highest-scoring cuts win when two collapse onto the same place.
     */
    private fun snapAll(cuts: List<ScoredCut>, lines: List<Bounds>, crop: Bounds): List<Float> {
        val accepted = mutableListOf<Float>()
        for (cut in cuts) {
            var position = cut.position
            val hit = lines.firstOrNull { position > it.top + .0005f && position < it.bottom - .0005f }
            if (hit != null) position = hit.top - SNAP_PAD
            position = position.coerceIn(crop.top + MIN_GAP, crop.bottom - MIN_GAP)
            if (accepted.any { abs(it - position) < MIN_GAP }) continue
            accepted += position
        }
        return accepted.sorted()
    }
}
