package app.mathslice.mobile.feature

import android.graphics.Bitmap
import android.net.Uri
import app.mathslice.mobile.core.model.*
import app.mathslice.mobile.data.ProjectStore
import app.mathslice.mobile.data.model.ModelRepository
import app.mathslice.mobile.data.model.ModelState
import app.mathslice.mobile.data.model.ModelSpec
import app.mathslice.mobile.media.ExportOutcome
import app.mathslice.mobile.media.NativeExporter
import app.mathslice.mobile.ocr.OcrEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Use cases behind the editor. This layer owns files, models and export; the ViewModel only maps
 * results into UI state, and Compose never talks to storage directly.
 */
class EditorActions(
    val store: ProjectStore,
    val models: ModelRepository,
    val exporter: NativeExporter,
    val ocr: OcrEngine
) {
    private val persistence = Mutex()

    suspend fun load(): Pair<ProjectSnapshot, Preferences> = store.load() to store.preferences()
    suspend fun select(id: String?) = persistence.withLock { store.select(id) }
    suspend fun save(page: Page) = persistence.withLock { store.save(page) }

    suspend fun import(uris: List<Uri>, defaultRows: Int, onProgress: (Int, Int) -> Unit): ImportResult {
        val imported = mutableListOf<Page>()
        val failures = mutableListOf<String>()
        uris.distinct().forEachIndexed { index, uri ->
            onProgress(index + 1, uris.size)
            try {
                imported += store.import(uri, defaultRows)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failures += error.message ?: "图片导入失败"
            }
        }
        return ImportResult(imported, failures)
    }

    suspend fun preview(page: Page): Bitmap? = runCatching { store.preview(page) }.getOrNull()
    fun original(page: Page): File = store.original(page)
    fun thumbnail(page: Page): File = store.thumbnailFile(page)

    suspend fun export(
        page: Page,
        regions: List<Region>,
        onResult: (ExportEntry) -> Unit,
        onProgress: (Int, Int) -> Unit
    ): ExportOutcome {
        val entries = exporter.export(page, store.original(page), regions, onResult) { onProgress(it.completed, it.total) }
        return ExportOutcome(entries)
    }

    suspend fun archive(page: Page, automatic: Boolean): Page {
        val changed = page.copy(trashedAt = System.currentTimeMillis())
        persistence.withLock { store.save(changed) }
        return changed
    }

    suspend fun restore(page: Page): Page {
        val changed = page.copy(trashedAt = null)
        persistence.withLock { store.save(changed) }
        return changed
    }

    /** Delete is keyed by id so a stale in-memory copy can never resurrect a removed row. */
    suspend fun delete(pageId: String) = persistence.withLock {
        val current = store.load().pages.firstOrNull { it.id == pageId } ?: return@withLock
        if (current.trashedAt == null) store.save(current.copy(trashedAt = System.currentTimeMillis()))
        store.remove(current.copy(trashedAt = current.trashedAt ?: System.currentTimeMillis()))
    }
    suspend fun savePreferences(preferences: Preferences) = withContext(kotlinx.coroutines.Dispatchers.IO) { store.savePreferences(preferences) }

    suspend fun backup(uri: Uri, resolver: android.content.ContentResolver) {
        requireNotNull(resolver.openOutputStream(uri, "w")) { "无法写入备份文件" }.use { store.backup(it) }
    }

    suspend fun restoreBackup(uri: Uri, resolver: android.content.ContentResolver): Int {
        val count = requireNotNull(resolver.openInputStream(uri)) { "无法读取备份文件" }.use { store.restore(it) }
        return count
    }

    suspend fun modelStates(): List<ModelState> = withContext(kotlinx.coroutines.Dispatchers.IO) { models.states() }
    fun selection() = models.selection()
    suspend fun chooseModels(selection: app.mathslice.mobile.data.model.ModelSelection) = withContext(kotlinx.coroutines.Dispatchers.IO) { models.saveSelection(selection) }
    suspend fun download(spec: ModelSpec, progress: (Long, Long) -> Unit) = models.ensure(spec, progress)
    suspend fun deleteModel(spec: ModelSpec) = models.delete(spec)
    suspend fun restoreBundledModel(spec: ModelSpec) = models.restoreBundled(spec)
    suspend fun ensureRecognizer(progress: (Long, Long) -> Unit) = models.ensure(models.selection().recognizer, progress)

    suspend fun recoverPending() = exporter.recoverPending()
    fun cancelDetection() = ocr.cancel()
}

data class ImportResult(val pages: List<Page>, val failures: List<String>)
