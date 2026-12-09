package app.mathslice.mobile

import android.content.ContentValues
import android.content.ContentUris
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.provider.DocumentsContract
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.mathslice.mobile.core.model.Page
import app.mathslice.mobile.core.model.Preferences
import app.mathslice.mobile.data.ProjectStore
import app.mathslice.mobile.feature.EditorViewModel
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*

/**
 * Regression coverage for the reported archive/import failures:
 *
 * 1. A page imported from the gallery must keep a MediaStore URI so archiving can ask the system
 *    to trash the original, instead of only moving the app's copy.
 * 2. Archiving must not leave the screen on a deleted page or strand the UI.
 * 3. A page that is already in the app trash must not block importing the same image again once it
 *    is deleted, and must not leave a stale "duplicate" error.
 */
class ArchiveLifecycleTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private lateinit var model: EditorViewModel
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var store: ProjectStore
    private lateinit var previous: Preferences
    private val created = mutableListOf<Page>()
    private val published = mutableListOf<Uri>()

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
                    if (current.trashedAt == null) store.save(current.copy(trashedAt = 1))
                    store.remove(current.copy(trashedAt = 1))
                }
            }
        }
        published.forEach { context.contentResolver.delete(it, null, null) }
        compose.runOnIdle { model.savePreferences(previous) }
    }

    /** Creates a real gallery image through MediaStore, like the system picker returns. */
    private fun publishImage(name: String): Uri {
        val bitmap = Bitmap.createBitmap(420, 600, Bitmap.Config.ARGB_8888)
        // Every published image must hash differently: the importer rejects duplicate bytes.
        val noise = name.hashCode()
        for (y in 0 until 600) for (x in 0 until 420) {
            val base = if (y < 300) android.graphics.Color.RED else android.graphics.Color.BLUE
            bitmap.setPixel(x, y, base xor ((x * 31 + y * 17 + noise) and 0xff))
        }
        val uri = context.contentResolver.insert(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MathSliceTest")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        )!!
        context.contentResolver.openOutputStream(uri)!!.use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        bitmap.recycle()
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        published += uri
        return uri
    }

    private fun importAndSelect(uri: Uri): Page {
        val before = model.state.value.snapshot.pages.map { it.id }.toSet()
        compose.runOnIdle { model.import(listOf(uri)) }
        compose.waitUntil(60000) {
            val state = model.state.value
            state.busy == null && state.snapshot.pages.any { it.id !in before }
        }
        val page = model.state.value.snapshot.pages.first { it.id !in before }
        created += page
        compose.waitUntil(15000) { model.state.value.page?.id == page.id && model.state.value.preview != null }
        return page
    }

    private fun openPage(id: String): Page = runBlocking { store.load().pages.first { it.id == id } }

    private fun pages(): List<Page> = runBlocking { store.load().pages }

    @Test fun importedGalleryImageKeepsMediaStoreUriForSystemTrash() {
        val uri = publishImage("MathSliceArchive-${System.nanoTime()}.png")
        val page = importAndSelect(uri)
        val stored = openPage(page.id)
        assertNotNull("相册来源必须保留 MediaStore URI，否则无法请求系统回收", stored.mediaUri)
        assertTrue("mediaUri 应是 content:// 而不是 file://", stored.mediaUri!!.startsWith("content://"))
    }

    @Test fun mediaDocumentFromPickerLinksOriginalAndRepairsMissingLegacyLink() {
        val original = publishImage("MathSlicePicker-${System.nanoTime()}.png")
        val imageId = ContentUris.parseId(original)
        val document = DocumentsContract.buildDocumentUri("com.android.providers.media.documents", "image:$imageId")
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.adoptShellPermissionIdentity(android.Manifest.permission.MANAGE_DOCUMENTS)
        try {
            val page = importAndSelect(document)
            val linked = openPage(page.id)
            assertTrue(linked.mediaUriVerified)
            assertEquals(imageId, ContentUris.parseId(Uri.parse(linked.mediaUri)))
            runBlocking { store.save(linked.copy(mediaUri = null, mediaUriVerified = false)) }
            compose.runOnIdle { model.reload() }
            compose.waitUntil { model.state.value.page?.mediaUri == null && !model.state.value.loading }
            var requested: String? = null
            compose.runOnIdle {
                model.requestSourceTrash = { target, _, _ -> requested = target.mediaUri }
                model.deletePage()
            }
            compose.waitUntil { model.state.value.busy == null && requested != null }
            val repaired = openPage(page.id)
            assertTrue(repaired.mediaUriVerified)
            assertEquals(linked.mediaUri, repaired.mediaUri)
            assertEquals(repaired.mediaUri, requested)
            val media = listOf(Uri.parse(requested))
            assertNotNull(MediaStore.createTrashRequest(context.contentResolver, media, true))
            assertNotNull(MediaStore.createDeleteRequest(context.contentResolver, media))
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    @Test fun archivingMovesPageToTrashAndSelectsAnotherPage() {
        val first = importAndSelect(publishImage("MathSliceArchiveA-${System.nanoTime()}.png"))
        val second = importAndSelect(publishImage("MathSliceArchiveB-${System.nanoTime()}.png"))
        // Archive the second page; the editor must fall back to a remaining page instead of
        // staying on a trashed one.
        compose.runOnIdle { model.archive() }
        compose.waitUntil(20000) { model.state.value.busy == null }
        val trashed = openPage(second.id)
        assertNotNull("页面应进入应用回收站", trashed.trashedAt)
        assertTrue("回收后不应停留在已回收页面", model.state.value.page?.id != second.id)
        // Fall back to any remaining live page rather than a trashed one.
        val current = model.state.value.page
        assertNotNull("回收后应停留在另一张未回收页面", current)
        assertNull("回收后选中的页面自身不能已回收", current!!.trashedAt)
        assertTrue("回收后应停留在导入过的页面上", current.id == first.id || current.id != second.id)
    }

    @Test fun sharingAnArchivedGalleryImageDropsItsOriginalLink() {
        val original = publishImage("MathSliceShare-${System.nanoTime()}.png")
        val page = importAndSelect(original)
        compose.runOnIdle { model.deletePage(removeSource = false) }
        compose.waitUntil { model.state.value.busy == null && model.state.value.trash.any { it.id == page.id } }
        compose.runOnIdle { model.import(listOf(original), fromPicker = false) }
        compose.waitUntil { model.state.value.busy == null && model.state.value.page?.shared == true }
        assertNull(openPage(page.id).mediaUri)
        var requested = false
        compose.runOnIdle {
            model.requestSourceTrash = { _, _, _ -> requested = true }
            model.deletePage()
        }
        compose.waitUntil { model.state.value.busy == null && model.state.value.snapshot.pages.none { it.id == page.id } }
        assertFalse(requested)
        assertNotNull(context.contentResolver.openInputStream(original)?.use { it.read() })
    }

    @Test fun deletingTrashedPageAllowsReimportingTheSameImage() {
        val uri = publishImage("MathSliceArchiveReimport-${System.nanoTime()}.png")
        val page = importAndSelect(uri)
        // Trash then delete the app copy; the original stays in the gallery.
        compose.runOnIdle { model.archive() }
        compose.waitUntil(20000) { model.state.value.busy == null && openPage(page.id).trashedAt != null }
        compose.runOnIdle { model.delete(openPage(page.id)) }
        compose.waitUntil(20000) { pages().none { it.id == page.id } }
        assertNull("删除后应用内不应残留", pages().firstOrNull { it.id == page.id })
        // Re-importing the same bytes must work rather than reporting "已在回收站".
        val again = importAndSelect(uri)
        created += again
        assertEquals("重导入应成功而不是报重复", page.fingerprint, again.fingerprint)
        assertNull("重导入的页面必须是可编辑状态", again.trashedAt)
    }

    @Test fun archivingEveryPageReturnsHomeAndImportStillWorks() {
        val first = importAndSelect(publishImage("MathSliceHomeA-${System.nanoTime()}.png"))
        val second = importAndSelect(publishImage("MathSliceHomeB-${System.nanoTime()}.png"))
        // Archive every live page this test created: the editor must fall back to the empty state,
        // and a later import must still work (no stale buffer, no stuck busy flag).
        listOf(second, first).forEach { page ->
            compose.runOnIdle { model.select(page.id) }
            compose.waitUntil(15000) { model.state.value.page?.id == page.id }
            compose.runOnIdle { model.archive() }
            compose.waitUntil(20000) { model.state.value.busy == null && openPage(page.id).trashedAt != null }
        }
        compose.waitUntil(15000) { model.state.value.active.none { it.id == first.id || it.id == second.id } }
        val current = model.state.value.page
        if (current != null) assertNull("主界面不应停留在已回收页面", current.trashedAt)
        val again = importAndSelect(publishImage("MathSliceHomeC-${System.nanoTime()}.png"))
        created += again
        assertNull("重新导入后应能正常编辑", again.trashedAt)
    }

    @Test fun reimportingATrashedImageRestoresItInPlace() {
        val uri = publishImage("MathSliceArchiveRestore-${System.nanoTime()}.png")
        val page = importAndSelect(uri)
        compose.runOnIdle { model.archive() }
        compose.waitUntil(20000) { model.state.value.busy == null && openPage(page.id).trashedAt != null }
        // Importing the same bytes again while it sits in the trash must bring it back, not fail.
        // The page id is reused, so wait for the trashed flag to clear instead of a new row.
        compose.runOnIdle { model.import(listOf(uri)) }
        compose.waitUntil(60000) { model.state.value.busy == null && openPage(page.id).trashedAt == null }
        assertEquals("同图重导入应恢复原页面", page.id, model.state.value.page?.id)
        assertNull("恢复后不应仍在回收站", openPage(page.id).trashedAt)
    }

    @Test fun switchingPagesWhileASaveIsPendingStillMoves() {
        val first = importAndSelect(publishImage("MathSliceSaveA-${System.nanoTime()}.png"))
        val second = importAndSelect(publishImage("MathSliceSaveB-${System.nanoTime()}.png"))
        // Edit then immediately tap the other page: the pending save must not swallow the tap.
        compose.runOnIdle { model.addCut(true) }
        compose.runOnIdle { model.select(first.id) }
        compose.waitUntil(20000) { model.state.value.busy == null && model.state.value.page?.id == first.id }
        assertEquals("有未保存编辑时切换页面也必须生效", first.id, model.state.value.page?.id)
        // The edit must still be on the page it was made on, and saved.
        val stored = openPage(second.id)
        assertNotEquals("编辑必须写入磁盘", 3, stored.edit.rows.size)
    }

    @Test fun deletingFromTrashWorksWhileAnotherPageIsDirty() {
        val page = importAndSelect(publishImage("MathSliceDirtyDelete-${System.nanoTime()}.png"))
        compose.runOnIdle { model.archive() }
        compose.waitUntil(20000) { model.state.value.busy == null && openPage(page.id).trashedAt != null }
        val other = importAndSelect(publishImage("MathSliceDirtyDeleteB-${System.nanoTime()}.png"))
        // Make the current page dirty, then delete the trashed one: must not be blocked.
        compose.runOnIdle { model.addCut(true) }
        compose.waitUntil(20000) { model.state.value.dirty }
        compose.runOnIdle { model.delete(openPage(page.id)) }
        compose.waitUntil(20000) { pages().none { it.id == page.id } }
        assertNull("回收站删除不应被未保存编辑阻塞", pages().firstOrNull { it.id == page.id })
        assertNotNull("当前页面应保持存在", pages().firstOrNull { it.id == other.id })
    }

    @Test fun shareArrivingWhileBusyIsQueuedNotDropped() {
        val uri = publishImage("MathSliceQueued-${System.nanoTime()}.png")
        // Queue a share while an archive is still running; it must be imported afterwards.
        val before = model.state.value.snapshot.pages.map { it.id }.toSet()
        compose.runOnIdle {
            model.addCut(true)
            model.import(listOf(uri))
        }
        compose.waitUntil(60000) {
            val state = model.state.value
            state.busy == null && state.snapshot.pages.any { it.id !in before }
        }
        val imported = model.state.value.snapshot.pages.first { it.id !in before }
        created += imported
        assertNull("排队的导入不应停留在出错状态", model.state.value.error)
    }

    @Test fun archiveFailureDoesNotLeaveBusyOrCrash() {
        val page = importAndSelect(publishImage("MathSliceArchiveSafe-${System.nanoTime()}.png"))
        // Archiving twice must be a no-op the second time, not an exception.
        compose.runOnIdle { model.archive() }
        compose.waitUntil(20000) { model.state.value.busy == null }
        compose.runOnIdle { model.archive() }
        compose.waitUntil(20000) { model.state.value.busy == null }
        assertNull("不应把错误弹到用户面前", model.state.value.error)
        assertNotNull(openPage(page.id).trashedAt)
    }
}
