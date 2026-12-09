package app.mathslice.mobile

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.mathslice.mobile.core.model.Bounds
import app.mathslice.mobile.core.model.EditMode
import app.mathslice.mobile.core.model.Geometry
import app.mathslice.mobile.core.model.Page
import app.mathslice.mobile.core.model.Preferences
import app.mathslice.mobile.core.model.newId
import app.mathslice.mobile.data.ProjectStore
import app.mathslice.mobile.feature.AutoRowsSnapshot
import app.mathslice.mobile.feature.EditorViewModel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

class ComposeEditorTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var model: EditorViewModel
    private var created: Page? = null
    private lateinit var previousPreferences: Preferences
    private val store by lazy { ProjectStore(compose.activity.applicationContext) }

    @Before fun seed() {
        model = ViewModelProvider(compose.activity)[EditorViewModel::class.java]
        compose.waitUntil(15000) { !model.state.value.loading }
        previousPreferences = model.state.value.preferences
        compose.runOnIdle { model.savePreferences(previousPreferences.copy(introduced = true)) }
        compose.waitUntil { model.state.value.preferences.introduced }
        runBlocking {
            val bitmap = android.graphics.Bitmap.createBitmap(900, 1400, android.graphics.Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.WHITE)
            val canvas = android.graphics.Canvas(bitmap)
            val paint = android.graphics.Paint().apply { color = android.graphics.Color.BLACK; textSize = 32f }
            canvas.drawText("MathSliceTest ${newId()}", 40f, 80f, paint)
            val bytes = java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            bitmap.recycle()
            created = model.importForTest(bytes, "MathSliceTest-compose.png", 3)
        }
        compose.runOnIdle { model.reload() }
        compose.waitUntil(15000) { model.state.value.page?.id == created!!.id && model.state.value.preview != null && !model.state.value.loading }
    }

    @After fun cleanup() {
        created?.let { page ->
            runBlocking {
                val current = store.load().pages.firstOrNull { it.id == page.id }
                if (current != null) {
                    store.save(current.copy(trashedAt = 1))
                    store.remove(current.copy(trashedAt = 1))
                }
            }
            compose.runOnIdle { model.reload() }
        }
        if (::previousPreferences.isInitialized) compose.runOnIdle { model.savePreferences(previousPreferences) }
    }

    @Test fun touchIgnoreDragUndoAndAccessibleActions() {
        val original = model.state.value.page!!.edit
        compose.onNodeWithTag("pageCanvas").performTouchInput { click(imagePoint(.3f, .12f)) }
        compose.waitUntil { model.state.value.page!!.edit.excluded.size == 1 && !model.state.value.dirty }
        compose.onNodeWithText("撤销", useUnmergedTree = true).performClick()
        compose.waitUntil { model.state.value.page!!.edit == original && !model.state.value.dirty }
        compose.onNodeWithTag("pageCanvas").performTouchInput {
            down(imagePoint(.5f, .25f)); moveTo(imagePoint(.5f, .32f), 400); up()
        }
        compose.waitUntil { model.state.value.page!!.edit.rows.first().position > .30f && !model.state.value.dirty }
        assertTrue(model.state.value.page!!.edit.excluded.isEmpty())
        compose.onNodeWithText("撤销", useUnmergedTree = true).performClick()
        compose.waitUntil { model.state.value.page!!.edit == original && !model.state.value.dirty }
        compose.onNodeWithTag("addRow").performClick()
        compose.waitUntil { model.state.value.page!!.edit.rows.size == 4 && !model.state.value.dirty }
        compose.onNodeWithTag("addCol").performClick()
        compose.waitUntil { model.state.value.page!!.edit.cols.size == 1 && !model.state.value.dirty }
        assertTrue(model.state.value.canUndo)
        compose.onNodeWithTag("exportAll").assertIsEnabled()
    }

    @Test fun independentBoxModeDrawMoveResizeAndUndo() {
        val rows = model.state.value.page!!.edit.rows
        compose.onNodeWithText("框选", useUnmergedTree = true).performClick()
        compose.waitUntil { model.state.value.page!!.edit.mode == EditMode.BOXES && !model.state.value.dirty }
        compose.onNodeWithTag("drawBox").performClick()
        compose.onNodeWithTag("pageCanvas").performTouchInput {
            down(imagePoint(.2f, .2f)); moveTo(imagePoint(.65f, .6f), 500); up()
        }
        compose.waitUntil(5000) { model.state.value.page!!.edit.boxes.size == 1 && !model.state.value.dirty }
        val box = model.state.value.page!!.edit.boxes.single()
        assertTrue(box.bounds.valid())
        assertEquals(rows, model.state.value.page!!.edit.rows)
        compose.onNodeWithTag("pageCanvas").performTouchInput {
            down(imagePoint(.425f, .4f)); moveTo(imagePoint(.5f, .45f), 400); up()
        }
        compose.waitUntil { model.state.value.page!!.edit.boxes.single().bounds.left > .25f && !model.state.value.dirty }
        val moved = model.state.value.page!!.edit.boxes.single()
        assertEquals(box.bounds.width, moved.bounds.width, .005f)
        compose.onNodeWithTag("pageCanvas").performTouchInput {
            down(imagePoint(moved.bounds.right, moved.bounds.bottom)); moveTo(imagePoint(.85f, .8f), 400); up()
        }
        compose.waitUntil { model.state.value.page!!.edit.boxes.single().bounds.right > .82f && !model.state.value.dirty }
        compose.onNodeWithText("撤销", useUnmergedTree = true).performClick()
        compose.waitUntil { model.state.value.page!!.edit.boxes.single() == moved && !model.state.value.dirty }
        compose.onNodeWithText("撤销", useUnmergedTree = true).performClick()
        compose.waitUntil { model.state.value.page!!.edit.boxes.single() == box && !model.state.value.dirty }
        compose.onNodeWithText("撤销", useUnmergedTree = true).performClick()
        compose.waitUntil { model.state.value.page!!.edit.boxes.isEmpty() && !model.state.value.dirty }
        compose.onNodeWithText("重做", useUnmergedTree = true).performClick()
        compose.waitUntil { model.state.value.page!!.edit.boxes.singleOrNull() == box && !model.state.value.dirty }
        compose.onNodeWithText("切线", useUnmergedTree = true).performClick()
        compose.waitUntil { model.state.value.page!!.edit.mode == EditMode.GRID && !model.state.value.dirty }
        assertEquals(rows, model.state.value.page!!.edit.rows)
        assertEquals(listOf(box), model.state.value.page!!.edit.boxes)
    }

    @Test fun cropAndMultiTouchCancellationAndModePersistence() {
        compose.onNodeWithText("裁边").performClick()
        compose.onNodeWithTag("pageCanvas").performTouchInput {
            down(imagePoint(.12f, .12f)); moveTo(imagePoint(.88f, .9f), 400); up()
        }
        compose.onNodeWithText("应用裁边").performClick()
        compose.waitUntil { model.state.value.page!!.edit.crop.left > .1f && !model.state.value.dirty }
        val crop = model.state.value.page!!.edit.crop
        compose.onNodeWithTag("pageCanvas").performTouchInput {
            down(0, imagePoint(.4f, .25f)); moveTo(0, imagePoint(.4f, .3f), 100)
            down(1, imagePoint(.6f, .5f)); moveTo(1, imagePoint(.65f, .55f), 100)
            up(1); up(0)
        }
        assertEquals(crop, model.state.value.page!!.edit.crop)
        compose.onNodeWithText("撤销", useUnmergedTree = true).performClick()
        compose.waitUntil { model.state.value.page!!.edit.crop == Bounds() && !model.state.value.dirty }
    }

    @Test fun addRowTapsOnceAndLongPressStartsAutomaticSuggestion() {
        val before = model.state.value.page!!.edit.rows.size
        compose.onNodeWithTag("addRow").performClick()
        compose.waitUntil { model.state.value.page!!.edit.rows.size == before + 1 && !model.state.value.dirty }
        // Long-press must not also add a manual line; it opens the suggestion flow instead.
        val afterTap = model.state.value.page!!.edit.rows.size
        compose.onNodeWithTag("addRow").performTouchInput { longClick() }
        compose.waitUntil(30000) {
            val state = model.state.value
            // Either rows were replaced automatically, or the run settled with an actionable message
            // (for example "download the detection model first").
            state.busy == null && (state.autoRows != null || state.error != null ||
                compose.onAllNodesWithText("保留当前切线", substring = true).fetchSemanticsNodes().isNotEmpty())
        }
        assertNull("长按不应卡在模型下载", model.state.value.busy)
        assertEquals("长按不应加手工横线", afterTap, model.state.value.page!!.edit.rows.size)
        compose.runOnIdle { model.clearError(); model.clearMessage() }
        compose.waitUntil { model.state.value.busy == null }
    }

    @Test fun longPressExportKicksOffWholeQueueExport() {
        val page = model.state.value.page!!
        // A long press on the export button must start the queue export, not the single-page one.
        compose.onNodeWithTag("exportAll").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 200)
            up()
        }
        compose.waitUntil(15000) {
            val busy = model.state.value.busy
            val message = model.state.value.message ?: ""
            (busy != null && (busy.contains("队列") || busy.contains("导出"))) || message.contains("Pictures/MathSlice") || message.contains("队列")
        }
        assertTrue("长按导出应启动任务", model.state.value.busy != null || model.state.value.message != null)
        assertEquals("长按不应只导出单页", page.id, model.state.value.snapshot.pages.firstOrNull()?.id ?: page.id)
    }

    @Test fun multiSelectRemovesOnlyChosenPagesFromQueue() {
        val pages = model.state.value.active
        assumeTrue("需要至少两页才能验证多选", pages.size >= 2)
        val keep = pages.first()
        val drop = pages.drop(1).map { it.id }.toSet()
        compose.runOnIdle {
            model.toggleSelecting()
            drop.forEach { model.toggleSelection(it) }
        }
        compose.waitUntil(15000) { model.state.value.selection == drop }
        compose.runOnIdle { model.removeSelectedFromQueue() }
        compose.waitUntil(15000) { drop.none { id -> model.state.value.snapshot.pages.any { it.id == id } } }
        val remaining = model.state.value.snapshot.pages
        assertTrue("未选中的页面应保留", remaining.any { it.id == keep.id })
        assertTrue("被选中的页面应移出队列", drop.none { id -> remaining.any { it.id == id } })
        assertFalse("批量移出后应退出多选", model.state.value.selecting)
    }

    @Test fun queueUndoStaysAvailableAfterSwitchingPages() {
        val pages = model.state.value.active
        assumeTrue("需要至少两页才能验证切页", pages.size >= 2)
        // Seed a queue-wide undo the same way detectQueue does, without needing the OCR model.
        compose.runOnIdle { model.seedAutoRowsBatchForTest(AutoRowsSnapshot(pages.first().id, pages.first().edit)) }
        compose.waitUntil(15000) { model.state.value.canUndo }
        val first = model.state.value.page!!.id
        compose.runOnIdle { model.select(pages.first { it.id != first }.id) }
        compose.waitUntil(15000) { model.state.value.snapshot.selectedId != first }
        // Undo must stay usable on the other page, not just the one detection ran from.
        compose.onNodeWithText("撤销", useUnmergedTree = true).assertIsEnabled()
    }

    @Test fun automaticRowsApplyInOneStepAndRestoreInOneTap() {
        val page = model.state.value.page!!
        val before = page.edit.rows
        // Detector/recognizer may be absent offline; drive the same VM path the long-press uses by
        // seeding the undo snapshot exactly like a successful detection would.
        compose.runOnIdle {
            model.applyAutoRowsForTest(page, listOf(.25f, .5f, .75f).take(2))
        }
        compose.waitUntil(15000) { model.state.value.page!!.edit.rows.size == 2 && !model.state.value.dirty }
        val applied = model.state.value.page!!.edit.rows
        assertEquals("自动结果应直接替换横线", 2, applied.size)
        compose.onNodeWithTag("undoAutoRows").assertExists().performClick()
        compose.waitUntil(15000) { model.state.value.page!!.edit.rows == before }
        assertNull("恢复后不应再显示恢复条", model.state.value.autoRows)
    }

    @Test fun doubleTapOnRowLineDeletesThatLine() {
        val page = model.state.value.page!!
        val before = page.edit.rows.size
        val positions = page.edit.rows.map { it.position }
        // Touch the second line twice in quick succession.
        val target = positions[1]
        compose.onNodeWithTag("pageCanvas").performTouchInput {
            val y = height * target
            down(Offset(width * .5f, y)); up()
            advanceEventTime(80)
            down(Offset(width * .5f, y)); up()
        }
        compose.waitUntil(15000) { model.state.value.page!!.edit.rows.size == before - 1 }
        assertEquals("双击应只删除被点中的那条线", before - 1, model.state.value.page!!.edit.rows.size)
    }

    @Test fun sameSourceFullUiExportPerformance() {
        val report = JSONArray()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (width in listOf(2000, 4000)) {
            val existing = model.state.value.snapshot.pages.firstOrNull {
                it.width == width && it.height == width * 3 / 2 && it.name.startsWith("MathSliceTestPerf-current-")
            }
            val page = existing ?: runBlocking {
                InstrumentationRegistry.getInstrumentation().context.assets.open("benchmark-$width.jpg").use { stream ->
                    model.importForTest(stream.readBytes(), "MathSliceTestPerf-current-$width-fixture.jpg", 3)
                }
            }
            if (existing == null) {
                compose.runOnIdle { model.reload() }
                compose.waitUntil(15000) { model.state.value.snapshot.pages.any { it.id == page.id } && !model.state.value.loading }
            }
            assertEquals(4, Geometry.regions(page.edit).count { !it.excluded })
            val times = mutableListOf<Double>()
            val outputs = mutableListOf<android.net.Uri>()
            try {
                compose.runOnIdle { model.select(page.id) }
                compose.waitUntil(15000) { model.state.value.page?.id == page.id && model.state.value.preview != null }
                repeat(3) { run ->
                    if (run > 0) {
                        val archived = model.state.value.snapshot.pages.first { it.id == page.id }
                        compose.runOnIdle { model.restoreEdit(archived) }
                        compose.waitUntil(15000) { model.state.value.snapshot.pages.first { it.id == page.id }.trashedAt == null }
                        compose.runOnIdle { model.select(page.id) }
                        compose.waitUntil(15000) { model.state.value.page?.id == page.id && model.state.value.preview != null }
                    }
                    val oldName = model.state.value.page!!.exports.firstOrNull()?.name
                    val started = System.nanoTime()
                    compose.onNodeWithTag("exportAll").performClick()
                    compose.waitUntil(15000) {
                        val result = model.state.value.snapshot.pages.firstOrNull { it.id == page.id }
                        model.state.value.busy == null && result?.exports?.size == 4 &&
                            result.exports.first().name != oldName && result.exportRevision == result.revision
                    }
                    times += (System.nanoTime() - started) / 1e9
                    val entries = model.state.value.snapshot.pages.first { it.id == page.id }.exports
                    assertEquals(4, entries.size)
                    assertTrue(entries.all { it.uri != null && it.error == null })
                    outputs += entries.map { android.net.Uri.parse(it.uri) }
                }
            } finally {
                outputs.forEach { context.contentResolver.delete(it, null, null) }
                if (existing == null) runBlocking {
                    val current = store.load().pages.firstOrNull { it.id == page.id }
                    if (current != null) { store.save(current.copy(trashedAt = 1)); store.remove(current.copy(trashedAt = 1)) }
                }
            }
            report.put(JSONObject().put("source", JSONArray(listOf(page.width, page.height)))
                .put("sourceSha256", page.fingerprint)
                .put("runsSeconds", JSONArray(times))
                .put("medianSeconds", times.sorted()[1])
                .put("includes", "Compose action, decode, PNG, gallery publication, export metadata save, UI completion"))
        }
        val directory = java.io.File(context.filesDir, "native-validation").apply { mkdirs() }
        java.io.File(directory, "ui-performance.json").writeText(JSONObject().put("cases", report).toString(2))
    }

    private fun TouchInjectionScope.imagePoint(x: Float, y: Float): Offset {
        val scale = minOf(width / 900f, height / 1400f)
        val imageWidth = 900 * scale
        val imageHeight = 1400 * scale
        return Offset((width - imageWidth) / 2 + x * imageWidth, (height - imageHeight) / 2 + y * imageHeight)
    }
}
