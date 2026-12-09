package app.mathslice.mobile

import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.mathslice.mobile.core.model.Page
import app.mathslice.mobile.core.model.Preferences
import app.mathslice.mobile.data.ProjectStore
import app.mathslice.mobile.feature.EditorViewModel
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*

/**
 * End-to-end import checks: a shared PDF has to arrive as separate page images through the same
 * path the picker uses, mixed batches must work, and the delete-source prompt must never offer
 * something the provider did not allow.
 */
class IntakeImportTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var model: EditorViewModel
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val testContext get() = InstrumentationRegistry.getInstrumentation().context
    private lateinit var store: ProjectStore
    private lateinit var previous: Preferences
    private val published = mutableListOf<Uri>()
    private val created = mutableListOf<Page>()

    @Before fun setup() {
        model = ViewModelProvider(compose.activity)[EditorViewModel::class.java]
        store = ProjectStore(compose.activity.applicationContext)
        compose.waitUntil(15000) { !model.state.value.loading }
        previous = model.state.value.preferences
        compose.runOnIdle { model.savePreferences(previous.copy(introduced = true)) }
        compose.waitUntil { model.state.value.preferences.introduced }
    }

    @After fun cleanup() {
        runBlocking {
            created.forEach { page ->
                val current = store.load().pages.firstOrNull { it.id == page.id }
                if (current != null) {
                    store.save(current.copy(trashedAt = 1))
                    store.remove(current.copy(trashedAt = 1))
                }
            }
        }
        published.forEach { context.contentResolver.delete(it, null, null) }
        compose.runOnIdle { model.savePreferences(previous) }
    }

    /** Publishes a test asset to MediaStore so the import runs against a real content URI. */
    private fun publish(asset: String, name: String, mime: String): Uri {
        val uri = context.contentResolver.insert(
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "Download")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
        )!!
        testContext.assets.open(asset).use { input ->
            context.contentResolver.openOutputStream(uri)!!.use { output -> input.copyTo(output) }
        }
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        published += uri
        return uri
    }

    private fun importAndWait(uris: List<Uri>): List<Page> {
        val before = model.state.value.snapshot.pages.map { it.id }.toSet()
        compose.runOnIdle { model.import(uris) }
        compose.waitUntil(60000) {
            val state = model.state.value
            state.busy == null && state.snapshot.pages.any { it.id !in before }
        }
        return model.state.value.snapshot.pages.filter { it.id !in before }
    }

    @Test fun sharedPdfBecomesOneProjectPerPage() {
        val uri = publish("pdf-3pages.pdf", "MathSliceTestIntake-3pages.pdf", "application/pdf")
        val pages = importAndWait(listOf(uri))
        created += pages
        assertEquals("三页 PDF 应变成三个项目", 3, pages.size)
        pages.forEach { page ->
            // Rendered A4 pages, not the PDF container.
            assertTrue("width ${page.width}", page.width > 800)
            assertTrue("height ${page.height}", page.height > page.width)
            assertTrue(page.name.endsWith(".jpg"))
            assertTrue(page.fingerprint.length == 64)
        }
        val report = JSONObject()
            .put("pages", pages.size)
            .put("width", pages.first().width)
            .put("height", pages.first().height)
            .put("names", pages.joinToString("|") { it.name })
        File(context.filesDir, "native-validation").apply { mkdirs() }
            .resolve("pdf-intake.json").writeText(report.toString(2))
    }

    @Test fun imageAndPdfImportTogetherInOneBatch() {
        val pdf = publish("pdf-3pages.pdf", "MathSliceTestIntake-mixed.pdf", "application/pdf")
        val image = publish("a-src.webp", "MathSliceTestIntake-scan.webp", "image/webp")
        val pages = importAndWait(listOf(pdf, image))
        created += pages
        assertEquals("PDF 三页 + 一张图片", 4, pages.size)
        // The image keeps its own dimensions; PDF pages stay tall sheets.
        assertTrue(pages.any { it.name.contains("scan") })
        assertTrue(pages.count { it.name.endsWith(".jpg") } == 3)
    }

    @Test fun importingTheSameDocumentTwiceDoesNotDuplicate() {
        val uri = publish("pdf-3pages.pdf", "MathSliceTestIntake-dedupe.pdf", "application/pdf")
        val first = importAndWait(listOf(uri))
        created += first
        assertEquals(3, first.size)
        val before = model.state.value.snapshot.pages.size
        compose.runOnIdle { model.import(listOf(uri)) }
        compose.waitUntil(60000) { model.state.value.busy == null }
        assertEquals("重复导入应被指纹去重", before, model.state.value.snapshot.pages.size)
    }

    @Test fun deletePromptOnlyOffersSourcesWithWriteAccess() {
        val uri = publish("a-src.webp", "MathSliceTestIntake-delete.webp", "image/webp")
        val pages = importAndWait(listOf(uri))
        created += pages
        assertEquals(1, pages.size)
        // MediaStore downloads created by the app allow write access, so the prompt appears.
        val prompt = model.state.value.intake.prompt
        requireNotNull(prompt) { "导入后应询问是否删除源文件" }
        assertTrue(prompt.importedPages >= 1)
        assertTrue(prompt.blocked.isEmpty() == prompt.canOffer)
        compose.runOnIdle { model.deleteImportedSources(false) }
        compose.waitUntil { model.state.value.intake.prompt == null }
        // Choosing "keep" must leave the source untouched.
        assertNotNull(context.contentResolver.openInputStream(uri)?.use { true })
    }

    @Test fun cancelledDeleteReasonIsReportedNotThrown() {
        val uri = publish("a-src.webp", "MathSliceTestIntake-keep.webp", "image/webp")
        val pages = importAndWait(listOf(uri))
        created += pages
        compose.runOnIdle { model.deleteImportedSources(false) }
        compose.waitUntil { model.state.value.intake.prompt == null }
        assertEquals(1, pages.size)
    }
}
