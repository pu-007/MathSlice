package app.mathslice.mobile

import app.mathslice.mobile.core.model.Bounds
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mathslice.mobile.core.model.newId
import app.mathslice.mobile.data.ProjectStore
import app.mathslice.mobile.data.model.ModelRepository
import app.mathslice.mobile.data.model.Models
import app.mathslice.mobile.ocr.OcrEngine
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

/**
 * End-to-end quality check of the automatic row proposal on the real example pages.
 *
 * Asserts the product constraints rather than exact numbers: 0–6 lines, sorted, never inside a
 * detected text line, and a plausible question count for a homework page.
 */
@RunWith(AndroidJUnit4::class)
class RowProposalQualityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val testContext = instrumentation.context
    private lateinit var root: File
    private lateinit var store: ProjectStore

    @Before fun setup() {
        root = File(context.cacheDir, "MathSliceRow-${newId()}")
        store = ProjectStore(context, root)
    }

    @After fun cleanup() { root.deleteRecursively() }

    @Test fun realPagesGetReviewableRowCountsThatNeverCutThroughText() = runBlocking {
        val models = ModelRepository(context)
        Assume.assumeTrue("Seed small models to run this check", models.available(Models.DetectorSmall) && models.available(Models.RecognizerSmall))
        val engine = OcrEngine(context, models)
        val report = JSONArray()
        try {
            for (i in 1..5) {
                val page = testContext.assets.open("$i.webp").use { store.importStream(it, "MathSliceRow-$i.webp", 3) }
                val bitmap = store.preview(page)
                val result = try { engine.analyze(bitmap, Bounds()) { } } finally { bitmap.recycle() }
                val rows = result.rows
                assertTrue("$i.webp 切线过多：${rows.size}", rows.size <= 6)
                assertEquals("$i.webp 切线必须有序", rows.sorted(), rows)
                assertTrue("$i.webp 切线必须在页面内", rows.all { it > 0f && it < 1f })
                // The real assertion that matters: no cut may run through a detected text box.
                val boxes = result.lineBoxes
                for (cut in rows) {
                    for (box in boxes) {
                        assertFalse(
                            "$i.webp 切点 $cut 穿过文字框 $box",
                            cut > box.top + .0005f && cut < box.bottom - .0005f
                        )
                    }
                }
                assertTrue("$i.webp 结果需说明题数", result.questions in 1..7)
                report.put(JSONObject().put("name", "$i.webp")
                    .put("boxes", result.detectedBoxes)
                    .put("rows", JSONArray(rows))
                    .put("questions", result.questions)
                    .put("anchors", result.anchorCount)
                    .put("confidence", result.confidence.toDouble())
                    .put("note", result.note))
            }
        } finally {
            engine.close()
        }
        val out = File(context.filesDir, "native-validation").apply { mkdirs() }
        File(out, "row-proposal.json").writeText(report.toString(2))
        println("ROWPROPOSAL " + report)
    }
}
