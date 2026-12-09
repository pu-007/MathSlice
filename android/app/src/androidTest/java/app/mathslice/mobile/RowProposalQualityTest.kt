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

/** Measures proposed cuts against manually annotated question gaps. */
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
        assertTrue("Small detector model is required", models.available(Models.DetectorSmall))
        assertTrue("Small recognizer model is required", models.available(Models.RecognizerSmall))
        val engine = OcrEngine(context, models)
        val report = JSONArray()
        val annotations = testContext.assets.open("example-boundaries.json").bufferedReader().use { JSONObject(it.readText()) }
        try {
            for (name in listOf("a-src.webp", "b-src.webp", "c-src.webp", "d-src.webp")) {
                val page = testContext.assets.open(name).use { store.importStream(it, "MathSliceRow-$name", 3) }
                val bitmap = store.preview(page)
                val result = try { engine.analyze(bitmap, Bounds()) { } } finally { bitmap.recycle() }
                val rows = result.rows
                assertTrue("$name 切线过多：${rows.size}", rows.size <= 32)
                assertEquals("$name 切线必须有序", rows.sorted(), rows)
                assertTrue("$name 切线必须在页面内", rows.all { it > 0f && it < 1f })
                val expected = annotations.getJSONArray(name)
                assertEquals("$name 题间边界数量不符，实际 $rows", expected.length(), rows.size)
                rows.forEachIndexed { index, row ->
                    val interval = expected.getJSONArray(index)
                    assertTrue("$name 第 ${index + 1} 条横线 $row 不在标注区间 $interval", row >= interval.getDouble(0) && row <= interval.getDouble(1))
                }
                report.put(JSONObject().put("name", name)
                    .put("boxes", result.detectedBoxes)
                    .put("rows", JSONArray(rows))
                    .put("questions", result.questions)
                    .put("anchors", result.anchorCount)
                    .put("samples", JSONArray(result.anchorSamples))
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
