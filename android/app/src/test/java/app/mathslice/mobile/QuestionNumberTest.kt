package app.mathslice.mobile

import app.mathslice.mobile.core.anchor.AnchorPlanner
import app.mathslice.mobile.core.anchor.AnchorStrength
import app.mathslice.mobile.core.anchor.LineCandidate
import app.mathslice.mobile.core.anchor.QuestionNumber
import app.mathslice.mobile.core.anchor.QuestionNumberParser
import app.mathslice.mobile.core.model.Bounds
import org.junit.Assert.*
import org.junit.Test

class QuestionNumberTest {
    @Test fun incompleteClosingBracketDoesNotCrash() {
        assertNull(QuestionNumberParser.parse(")"))
        assertNull(QuestionNumberParser.parse("( )"))
    }
    @Test fun missingOpeningBracketRetainsCompoundNumber() {
        val label = QuestionNumberParser.parseCompound("8.11)答案")
        assertEquals(8, label?.first?.primary)
        assertEquals(11, label?.second?.primary)
    }



    @Test fun decimalParenLetterBracketAndCircledFormsParse() {
        val cases = mapOf(
            "1." to 1, "12." to 12, "3、" to 3, "4．" to 4,
            "（1）" to 1, "(2)" to 2, "(a)" to 1, "（b）" to 2,
            "【3】" to 3, "[4]" to 4, "①" to 1, "⑩" to 10, "⑳" to 20
        )
        cases.forEach { (text, expected) ->
            val number = QuestionNumberParser.parse(text)
            assertNotNull("未解析：$text", number)
            assertEquals("序号值错误：$text", expected, number!!.primary)
            assertEquals(0, number.depth)
        }
    }

    @Test fun chineseAndRomanNumeralsParse() {
        assertEquals(3, QuestionNumberParser.parse("第三题")!!.primary)
        assertEquals(10, QuestionNumberParser.parse("第十题")!!.primary)
        assertEquals(12, QuestionNumberParser.parse("第十二题")!!.primary)
        assertEquals(4, QuestionNumberParser.parseRoman("iv)")!!.primary)
        assertEquals(2, QuestionNumberParser.parseRoman("(II)")!!.primary)
        assertNull(QuestionNumberParser.parseRoman("iiv"))
        assertNull(QuestionNumberParser.parseRoman("xyz"))
    }

    @Test fun compoundLabelsExposeChildNumberAtDepthOne() {
        val nested = QuestionNumberParser.parseCompound("1.(x)")
        assertNotNull("nested", nested)
        assertNotNull(nested)
        assertEquals(1, nested!!.first.primary)
        assertEquals(QuestionNumber.Kind.PAREN_LETTER, nested.second.kind)
        assertEquals(1, nested.second.depth)
        val doubleNested = QuestionNumberParser.parseCompound("(2)①")
        assertNotNull(doubleNested)
        assertEquals(2, doubleNested!!.first.primary)
        assertEquals(1, doubleNested.second.primary)
    }

    @Test fun sampledOcrPrefixesAreReadAsIntended() {
        // Smoke output from examples/1-5.webp on the emulator.
        val cases = mapOf(
            "S.C1)" to 5, "5.C1)" to 5, "9c4)" to 9, "9.(2" to 9, "9.(11)" to 9,
            "12.(1)" to 12, "g(12)" to 9, "5.03" to 5, "5.C1)" to 5
        )
        cases.forEach { (text, expected) ->
            val parsed = QuestionNumberParser.parse(text)
            assertNotNull("未解析：$text", parsed)
            assertEquals("序号错误：$text", expected, parsed!!.primary)
        }
    }

    @Test fun repairedDisplayIsBalancedAndReadable() {
        // Regression: the child label must render as exactly one bracket pair.
        val cases = mapOf(
            "5.C1)" to "5.(1)",
            "9c4)" to "9(4)",
            "9.(2" to "9.(2)",
            "C3D" to "(3)",
            "S.C1)" to "5.(1)"
        )
        cases.forEach { (text, expected) ->
            val parsed = QuestionNumberParser.parse(text) ?: return@forEach
            assertEquals("显示格式错误：$text", expected, parsed.display)
        }
        // No display value may contain doubled brackets.
        listOf("5.C1)", "9c4)", "9.(2", "C3D", "S.C1)", "g(12)", "5.03").forEach { text ->
            val parsed = QuestionNumberParser.parse(text) ?: return@forEach
            assertFalse("出现双括号：$text -> ${parsed.display}", parsed.display.contains("((") || parsed.display.contains("))"))
        }
    }

    @Test fun proseAndLongNumbersAreNotNumbers() {
        listOf("2024.", "3.5", "解：x=1", "Therefore", "1000", "").forEach { text ->
            assertNull("误判为序号：$text", QuestionNumberParser.parse(text))
        }
        assertNull(QuestionNumberParser.parse("1." + "长".repeat(60)))
    }

    @Test fun parserToleratesOCRNoiseAroundPrefix() {
        assertEquals(1, QuestionNumberParser.parse("* 1.")!!.primary)
        assertEquals(2, QuestionNumberParser.parse("·（2）")!!.primary)
        assertEquals(5, QuestionNumberParser.parse("5、 求极限")!!.primary)
    }

    @Test fun confusableBracketsAreRepairedApproximately() {
        // Real OCR output from the sample page: `5.C1)` is the compound label `5.(1)`.
        val compound = QuestionNumberParser.parseCompound("5.C1)")
        assertNotNull(compound)
        assertEquals(5, compound!!.first.primary)
        assertEquals(1, compound.second.primary)

        // A prefix that is itself garbled is repaired and flagged as approximate.
        assertEquals(1, QuestionNumberParser.parse("C1)")!!.primary)
        assertTrue(QuestionNumberParser.parse("C1)")!!.approximate)
        assertEquals(3, QuestionNumberParser.parse("C3D")!!.primary)
        assertEquals(1, QuestionNumberParser.parse("(l)")!!.primary)
        assertEquals(7, QuestionNumberParser.parse("(7J")!!.primary)
    }

    @Test fun cleanLabelsAreNeverRewritten() {
        listOf("1.", "(1)", "(a)", "①", "【2】", "3、").forEach { text ->
            val parsed = QuestionNumberParser.parse(text)
            assertNotNull(text, parsed)
            assertFalse("干净标号不应标记为近似：$text", parsed!!.approximate)
            assertEquals("干净标号应原样显示：$text", text, parsed.display)
        }
        // Repair is confined to bracket/digit positions and never touches ordinary prose.
        assertEquals("Cash", QuestionNumberParser.repairConfusables("Cash"))
        assertEquals("Theorem 3", QuestionNumberParser.repairConfusables("Theorem 3"))
    }

    @Test fun repairedAnchorProducesRowEvenAtLowerConfidence() {
        val lines = listOf(
            LineCandidate(Bounds(.08f, .10f, .9f, .13f), "1.", .95f),
            LineCandidate(Bounds(.08f, .30f, .9f, .33f), "5.C1)", .2f),
            LineCandidate(Bounds(.08f, .50f, .9f, .53f), "6.", .95f)
        )
        val plan = AnchorPlanner.plan(lines, whitespaceRows = emptyList())
        assertEquals(3, plan.rows.size)
        assertTrue(plan.usedAnchors)
        assertTrue(plan.anchors.any { it.number.approximate })
    }
}

class AnchorPlannerTest {

    private fun line(top: Float, bottom: Float, text: String?, confidence: Float = .9f) =
        LineCandidate(Bounds(.08f, top, .9f, bottom), text, confidence)

    @Test fun strongAnchorsCreateCutsAboveEachQuestionNumber() {
        val lines = listOf(line(.10f, .13f, "1."), line(.30f, .33f, "2."), line(.50f, .53f, "3."))
        val plan = AnchorPlanner.plan(lines, whitespaceRows = emptyList())
        assertTrue(plan.usedAnchors)
        assertEquals(3, plan.rows.size)
        // Cuts sit slightly above the number so the number stays with its question.
        assertTrue(plan.rows[0] <= .10f)
        assertEquals(plan.rows.sorted(), plan.rows)
    }

    @Test fun anchorsOverrideNearbyWhitespaceInsteadOfDuplicating() {
        val lines = listOf(line(.10f, .13f, "1."), line(.30f, .33f, "2."), line(.50f, .53f, "3."))
        val plan = AnchorPlanner.plan(lines, whitespaceRows = listOf(.099f, .301f))
        assertEquals(3, plan.rows.size)
        assertTrue(plan.usedAnchors)
    }

    @Test fun anchorsAddCutsWhereWhitespaceIsBrokenByFigures() {
        val lines = listOf(line(.10f, .13f, "1."), line(.20f, .23f, "2."), line(.30f, .33f, "3."))
        val plan = AnchorPlanner.plan(lines, whitespaceRows = listOf(.26f))
        assertEquals(4, plan.rows.size)
        assertTrue(plan.rows.any { kotlin.math.abs(it - .26f) < .001f })
    }

    @Test fun nonMonotonicNumbersFallBackToWhitespaceOnly() {
        val lines = listOf(line(.10f, .13f, "3."), line(.30f, .33f, "1."), line(.50f, .53f, "7."), line(.70f, .73f, "2."))
        val plan = AnchorPlanner.plan(lines, whitespaceRows = listOf(.5f))
        assertFalse(plan.monotonic)
        assertFalse(plan.usedAnchors)
        assertEquals(listOf(.5f), plan.rows)
        assertNotNull(plan.notes)
    }

    @Test fun cleanLabelsCutEvenWhenModelConfidenceIsLow() {
        // A strict parse of "1." / "2." is reliable; confidence only downgrades repaired labels.
        val lines = listOf(line(.10f, .13f, "1.", .2f), line(.30f, .33f, "2.", .25f))
        val plan = AnchorPlanner.plan(lines, whitespaceRows = listOf(.2f))
        assertTrue(plan.usedAnchors)
        assertEquals(3, plan.rows.size)
        assertTrue(plan.anchors.all { it.strength == AnchorStrength.STRONG })
    }

    @Test fun proseLinesWithoutNumbersNeverBecomeAnchors() {
        val lines = listOf(line(.1f, .13f, "求极限", .99f), line(.3f, .33f, "Therefore", .99f), line(.5f, .53f, "解：", .99f))
        val plan = AnchorPlanner.plan(lines, whitespaceRows = listOf(.2f))
        assertTrue(plan.anchors.isEmpty())
        assertEquals(listOf(.2f), plan.rows)
    }

    @Test fun duplicateRecognitionsOfOneNumberCollapse() {
        val lines = listOf(line(.10f, .13f, "1."), line(.105f, .135f, "1."), line(.30f, .33f, "2."))
        val plan = AnchorPlanner.plan(lines, whitespaceRows = emptyList())
        assertEquals(2, plan.rows.size)
    }

    @Test fun cropBoundsClipAnchorsOutsideRetainedArea() {
        val lines = listOf(line(.05f, .08f, "1."), line(.30f, .33f, "2."), line(.95f, .98f, "3."))
        val plan = AnchorPlanner.plan(lines, whitespaceRows = emptyList(), crop = Bounds(.0f, .2f, 1f, .9f))
        assertEquals(1, plan.rows.size)
    }

    @Test fun samplesAreShortUniqueAndLimited() {
        val lines = listOf(line(.1f, .13f, "1."), line(.2f, .23f, "1."), line(.3f, .33f, "2."), line(.4f, .43f, "3."))
        val samples = AnchorPlanner.samples(AnchorPlanner.classify(lines))
        assertEquals(listOf("1.", "2.", "3."), samples)
    }
}
