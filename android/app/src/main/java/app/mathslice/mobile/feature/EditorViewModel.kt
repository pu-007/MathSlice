package app.mathslice.mobile.feature

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mathslice.mobile.core.model.*
import app.mathslice.mobile.data.ProjectStore
import app.mathslice.mobile.data.intake.SourceInfo
import app.mathslice.mobile.data.model.ModelRepository
import app.mathslice.mobile.data.model.ModelSelection
import app.mathslice.mobile.data.model.ModelSpec
import app.mathslice.mobile.media.NativeExporter
import app.mathslice.mobile.ocr.OcrEngine
import app.mathslice.mobile.ocr.RowSuggestion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Thin state machine over [EditorActions]. It owns no files, no bitmaps beyond the current preview,
 * and no Android storage logic: every side effect goes through the actions layer.
 */
class EditorViewModel(application: Application) : AndroidViewModel(application) {
    private val resolver = application.contentResolver
    private val store = ProjectStore(application)
    private val models = ModelRepository(application)
    private val actions = EditorActions(store, models, NativeExporter(application), OcrEngine(application, models))
    private val intake = IntakeActions.create(store)
    private val mutable = MutableStateFlow(EditorUiState(selectedModel = models.selection()))
    val state = mutable.asStateFlow()
    private val history = EditorHistory()
    private var previewJob: Job? = null
    private var taskJob: Job? = null
    /** In-flight manifest save for the current page, awaited before page switches. */
    private var saveJob: Job? = null

    init { reload() }

    fun reload() { viewModelScope.launch {
        mutable.update { it.copy(loading = true, error = null) }
        try {
            val (snapshot, preferences) = actions.load()
            val selected = snapshot.selectedId?.takeIf { id -> snapshot.active.any { it.id == id } } ?: snapshot.active.firstOrNull()?.id
            val models = actions.modelStates()
            mutable.update { it.copy(snapshot = snapshot.copy(selectedId = selected), preferences = preferences, loading = false, models = models, selectedModel = actions.selection()) }
            actions.recoverPending()
            showPreview(selected)
            drainPendingImports()
        } catch (error: Exception) {
            mutable.update { it.copy(loading = false, error = "无法读取项目：${error.message}。请保留应用数据。") }
        }
    } }

    /**
     * Switches pages. A pending edit is flushed first instead of silently refusing the tap: the
     * save is asynchronous, so "busy" is only true while the write is actually in flight.
     */
    fun select(id: String) {
        if (mutable.value.busy != null || mutable.value.snapshot.selectedId == id) return
        whenPageReady {
            if (mutable.value.snapshot.selectedId == id) return@whenPageReady
            actions.cancelDetection()
            mutable.update { it.copy(snapshot = it.snapshot.copy(selectedId = id)) }
            syncHistory()
            showPreview(id)
            viewModelScope.launch { runCatching { actions.select(id) }.onFailure { fail("当前位置保存失败：${it.message}") } }
        }
    }

    /**
     * Runs [block] once the current page has no pending write. If the save keeps failing the user
     * is told why, instead of the tap appearing to do nothing.
     */
    private fun whenPageReady(block: () -> Unit) {
        if (!mutable.value.dirty) { block(); return }
        taskJob = viewModelScope.launch {
            saveJob?.join()
            if (mutable.value.dirty) {
                fail("当前编辑尚未保存，请先重试保存")
                return@launch
            }
            block()
        }
    }

    fun navigate(delta: Int) {
        val state = mutable.value
        state.active.getOrNull(state.pageIndex + delta)?.let { select(it.id) }
    }

    private fun showPreview(id: String?) {
        previewJob?.cancel()
        mutable.update { it.copy(preview = null) }
        val page = mutable.value.snapshot.page(id) ?: return
        previewJob = viewModelScope.launch {
            val bitmap = actions.preview(page) ?: return@launch
            if (mutable.value.snapshot.selectedId == id) mutable.update { it.copy(preview = bitmap) } else bitmap.recycle()
        }
    }

    fun edit(edit: Edit, remember: Boolean = true) {
        val state = mutable.value
        val page = state.page ?: return
        if (state.busy != null || edit == page.edit) return
        val changed = page.copy(edit = edit, revision = page.revision + 1)
        try {
            Geometry.validate(changed)
        } catch (error: Exception) {
            fail(error.message ?: "编辑无效"); return
        }
        if (remember) history.of(page.id).push(page.edit, edit)
        replace(changed)
        mutable.update { it.copy(dirty = true) }
        syncHistory()
        persist(changed)
    }

    private fun persist(page: Page) {
        saveJob = viewModelScope.launch {
            try {
                actions.save(page)
                mutable.update { state ->
                    val current = state.page
                    if (current?.id == page.id && current.revision == page.revision) state.copy(dirty = false) else state
                }
            } catch (error: Exception) {
                fail("尚未保存：${error.message}。请重试保存。")
            }
        }
    }

    fun retrySave() { mutable.value.page?.let(::persist) }

    fun undo() { jumpHistory(undo = true) }
    fun redo() { jumpHistory(undo = false) }

    private fun jumpHistory(undo: Boolean) {
        if (mutable.value.busy != null) return
        val page = mutable.value.page ?: return
        val history = history.peek(page.id) ?: return
        val edit = if (undo) history.undo(page.edit) else history.redo(page.edit)
        edit?.let { edit(it, remember = false) }
    }

    fun addCut(horizontal: Boolean) {
        val page = mutable.value.page ?: return
        edit(Geometry.addCut(page.edit, horizontal, if (horizontal) page.height else page.width))
    }

    fun toggle(id: String) { mutable.value.page?.let { edit(Geometry.toggle(it.edit, id)) } }

    fun moveCut(id: String, horizontal: Boolean, pixels: Int) {
        val page = mutable.value.page ?: return
        edit(Geometry.nudgeCut(page.edit, id, horizontal, pixels, if (horizontal) page.height else page.width))
    }

    fun deleteCut(id: String) { mutable.value.page?.let { edit(Geometry.deleteCut(it.edit, id)) } }

    fun addBox(bounds: Bounds) { mutable.value.page?.let { edit(Geometry.addBox(it.edit, bounds)) } }

    fun updateBox(id: String, bounds: Bounds) { mutable.value.page?.let { edit(Geometry.updateBox(it.edit, id, bounds)) } }

    fun deleteBox(id: String) { mutable.value.page?.let { edit(Geometry.deleteBox(it.edit, id)) } }

    fun setMode(mode: EditMode) { mutable.value.page?.let { edit(it.edit.copy(mode = mode)) } }

    /**
     * Rotates the current page by one quarter turn. The stored original is untouched: the turn is
     * saved in the edit, cuts and boxes are remapped onto the new axis, and export applies it.
     */
    fun rotate(clockwise: Boolean) {
        val state = mutable.value
        val page = state.page ?: return
        if (state.busy != null) return
        val turn = if (clockwise) Rotation.CLOCKWISE else Rotation.COUNTER_CLOCKWISE
        val rotated = RotationMath.page(page, turn).copy(revision = page.revision + 1)
        history.of(page.id).push(page.edit, rotated.edit)
        replace(rotated)
        mutable.update { it.copy(dirty = true, preview = null) }
        syncHistory()
        persist(rotated)
        showPreview(rotated.id)
    }

    fun applyCrop(crop: Bounds) {
        val page = mutable.value.page ?: return
        edit(Geometry.crop(page.edit, crop, page.width, page.height))
    }

    /** A share that arrives while the app is busy is queued, never dropped on the floor. */
    private val pendingImports = java.util.concurrent.ConcurrentLinkedQueue<Pair<Uri, Boolean>>()

    /**
     * Imports images and PDFs from any entry point. PDFs are rasterized page by page and then take
     * the same path as images, so one import can produce a mixed multi-page queue.
     *
     * The system can deliver a share while a previous import or save is still running. Those URIs
     * are buffered and picked up by [startImport] instead of being silently ignored, which used to
     * look like "the shared image did nothing".
     */
    fun import(uris: List<Uri>, fromPicker: Boolean = true) {
        if (uris.isEmpty()) return
        if (mutable.value.loading) { pendingImports.addAll(uris.map { it to fromPicker }); return }
        if (mutable.value.busy != null) {
            pendingImports.addAll(uris.map { it to fromPicker })
            tell("上一个任务结束后导入 ${uris.size} 张")
            return
        }
        startImport(uris, fromPicker)
    }

    private fun startImport(uris: List<Uri>, fromPicker: Boolean) {
        val state = mutable.value
        if (state.dirty) { fail("编辑尚未保存，请先重试保存"); return }
        mutable.update { it.copy(busy = "准备导入…") }
        taskJob = viewModelScope.launch {
            try {
                val result = intake.import(uris, mutable.value.preferences.defaultRows, linkSource = fromPicker, shared = !fromPicker) { done, total ->
                    mutable.update { it.copy(busy = "导入 $done/$total…") }
                }
                if (result.pages.isNotEmpty()) {
                    mutable.update { it.copy(snapshot = it.snapshot.copy(pages = it.snapshot.pages + result.pages, selectedId = result.pages.last().id)) }
                    showPreview(result.pages.last().id)
                    syncHistory()
                }
                summariseImport(result, offerDelete = fromPicker)
            } catch (error: CancellationException) {
                tell("导入已取消，已完成的页面保留")
            } catch (error: OutOfMemoryError) {
                fail("可用内存不足，请使用更小或更少页的文件后重试")
            } catch (error: Exception) {
                fail(error.message ?: "导入失败，请重试")
            } finally {
                mutable.update { it.copy(busy = null, models = actions.modelStates()) }
                drainPendingImports()
            }
        }
    }

    /** Picks up shares that arrived during the previous import/save, so nothing is dropped. */
    private fun drainPendingImports() {
        if (pendingImports.isEmpty() || mutable.value.busy != null || mutable.value.loading) return
        val queued = mutableListOf<Pair<Uri, Boolean>>()
        while (true) queued += pendingImports.poll() ?: break
        // Picker and share batches stay apart: only picker imports may offer to delete the original.
        queued.groupBy({ it.second }, { it.first }).forEach { (fromPicker, group) -> import(group, fromPicker) }
    }

    private fun summariseImport(result: app.mathslice.mobile.feature.IntakeResult, offerDelete: Boolean) {
        val parts = mutableListOf("已导入 ${result.importedCount} 张")
        if (result.failures.isNotEmpty()) parts += result.failures.joinToString("；")
        tell(parts.joinToString("；"))
        // Shared files are never deleted and never prompt. Gallery picks follow the saved setting,
        // and the user is only asked the very first time.
        if (!offerDelete || result.importedCount == 0) return
        val preferences = mutable.value.preferences
        if (!preferences.deleteSourceAsked) {
            val prompt = app.mathslice.mobile.feature.DeletePrompt(
                deletable = result.sources.filter { it.deletable },
                blocked = result.sources.filterNot { it.deletable },
                importedPages = result.importedCount
            )
            if (prompt.total > 0) mutable.update { it.copy(intake = IntakeUiState(prompt = prompt)) }
            return
        }
        if (preferences.deleteSource) deleteSources(result.sources.filter { it.deletable && it.mediaUri != null })
    }

    /**
     * Removes the gallery originals through the system confirmation dialog. The answer is stored
     * for next time, so the toast or the settings switch decides future imports.
     */
    private fun deleteSources(sources: List<SourceInfo>) {
        val media = sources.mapNotNull { it.mediaUri }.distinct().map { it.toString() }
        if (media.isEmpty() || requestSourceDelete == null) return
        mutable.update { it.copy(busy = "删除源文件…") }
        requestSourceDelete?.invoke(media, { deleted ->
            viewModelScope.launch {
                runCatching { mutable.value.preferences.copy(deleteSourceAsked = true, deleteSource = deleted).let { actions.savePreferences(it); mutable.update { s -> s.copy(preferences = it) } } }
                mutable.update { it.copy(busy = null) }
                tell(if (deleted) "已删除源文件" else "已保留源文件，可在设置中更改")
            }
        })
    }

    /** Set by the Activity: asks the system to delete [media] and reports whether it happened. */
    var requestSourceDelete: ((List<String>, (Boolean) -> Unit) -> Unit)? = null

    /** Answer to the first-run prompt; the choice is remembered in preferences. */
    fun answerDeletePrompt(remove: Boolean, mediaDeleted: Boolean = false) {
        viewModelScope.launch {
            val updated = mutable.value.preferences.copy(deleteSourceAsked = true, deleteSource = remove)
            runCatching { actions.savePreferences(updated); mutable.update { it.copy(preferences = updated) } }
        }
        deleteImportedSources(remove, mediaDeleted)
    }

    fun deleteImportedSources(remove: Boolean, mediaDeleted: Boolean = false) {
        val prompt = mutable.value.intake.prompt ?: return
        if (!remove) { mutable.update { it.copy(intake = IntakeUiState()) }; return }
        viewModelScope.launch {
            val errors = mutableListOf<String>()
            prompt.deletable.forEach { info ->
                if (info.mediaUri == null) {
                    intake.deleteSource(info)?.let { reason -> errors += "${info.displayName}：$reason" }
                } else if (!mediaDeleted) {
                    errors += "${info.displayName}：未获得系统删除授权"
                }
            }
            mutable.update { it.copy(intake = IntakeUiState(deleteError = errors.joinToString("；").ifEmpty { null })) }
            tell(if (errors.isEmpty()) "已删除 ${prompt.deletable.size} 个源文件" else "部分源文件保留：${errors.joinToString("；")}")
        }
    }

    /** Shares arrive as a single intent; the Activity forwards every URI here. */
    fun importShared(uris: List<Uri>) = import(uris, fromPicker = false)

    fun dismissIntake() { mutable.update { it.copy(intake = IntakeUiState()) } }

    fun export(single: String? = null, failedOnly: Boolean = false) {
        val snapshot = mutable.value.page ?: return
        if (mutable.value.dirty) { fail("编辑尚未保存，请重试保存后再导出"); return }
        val regions = Geometry.regions(snapshot.edit).filter {
            !it.excluded && (single == null || it.id == single) && (!failedOnly || snapshot.exports.any { e -> e.id == it.id && e.error != null })
        }
        if (regions.isEmpty()) { tell("没有可导出的保留区域"); return }
        exportPage(snapshot, regions, failedOnly)
    }

    /**
     * Exports every page in the queue at once. Each page keeps its own keep/ignore choices and its
     * own rotation, so this is the "export the whole batch" shortcut behind a long-press.
     */
    fun exportQueue() {
        val pages = mutable.value.active
        if (pages.isEmpty()) { tell("队列是空的"); return }
        if (mutable.value.dirty) { fail("编辑尚未保存，请重试保存后再导出"); return }
        task("导出全部队列…") {
            var saved = 0
            var failed = 0
            pages.forEachIndexed { index, item ->
                mutable.update { it.copy(busy = "导出 ${index + 1}/${pages.size}…") }
                val regions = Geometry.regions(item.edit).filterNot { it.excluded }
                if (regions.isEmpty()) return@forEachIndexed
                val outcome = actions.export(item, regions, onResult = { }) { _, _ -> }
                val entries = if (item.exportRevision == item.revision) item.exports.map { old -> outcome.entries.firstOrNull { it.id == old.id } ?: old } else outcome.entries
                val changed = item.copy(exports = entries, exportRevision = item.revision)
                runCatching { actions.save(changed); replace(changed) }
                saved += outcome.saved
                failed += outcome.failed
            }
            tell("已导出 $saved 张到 Pictures/MathSlice" + if (failed > 0) "；$failed 张失败" else "")
        }
    }

    private fun exportPage(snapshot: Page, regions: List<Region>, failedOnly: Boolean) {
        task("保存到相册…") {
            val partial = mutableListOf<ExportEntry>()
            val outcome = try {
                actions.export(snapshot, regions, onResult = { partial += it }) { done, total ->
                    mutable.update { it.copy(busy = "已处理 $done/$total…") }
                }
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { recordCancelled(snapshot, regions, partial, failedOnly) }
                throw cancelled
            }
            val all = when {
                failedOnly && snapshot.exportRevision == snapshot.revision -> snapshot.exports.map { old -> outcome.entries.firstOrNull { it.id == old.id } ?: old }
                else -> outcome.entries
            }
            val page = snapshot.copy(exports = all, exportRevision = snapshot.revision)
            actions.save(page); replace(page)
            tell("已保存 ${outcome.saved} 张到 Pictures/MathSlice" + if (outcome.failed > 0) "；${outcome.failed} 张失败，可在导出记录重试" else "")
            maybeArchive(page)
        }
    }

    /** A cancelled batch keeps what really reached the gallery and marks the rest retryable. */
    private suspend fun recordCancelled(page: Page, regions: List<Region>, partial: List<ExportEntry>, failedOnly: Boolean) {
        val entries = partial + regions.filter { region -> partial.none { it.id == region.id } }
            .map { ExportEntry(it.id, it.label, error = "已取消，可重试") }
        val all = if (failedOnly && page.exportRevision == page.revision) page.exports.map { old -> entries.firstOrNull { it.id == old.id } ?: old } else entries
        val changed = page.copy(exports = all, exportRevision = page.revision)
        runCatching { actions.save(changed); replace(changed) }
    }

    private suspend fun maybeArchive(page: Page) {
        val kept = Geometry.regions(page.edit).filterNot { it.excluded }
        if (kept.isEmpty() || !kept.all { region -> page.exports.any { it.id == region.id && it.uri != null && it.error == null } }) return
        // Fully exported: the page leaves the queue on its own. The original is never touched here.
        leaveQueue(page)
        tell("已全部导出到 Pictures/MathSlice，已移出队列")
    }

    /** Moves a page to the app trash and, if it was selected, selects its neighbour instead. */
    private suspend fun leaveQueue(page: Page): Page {
        val index = mutable.value.active.indexOfFirst { it.id == page.id }
        val changed = actions.archive(page, automatic = false)
        replace(changed)
        history.drop(page.id)
        if (mutable.value.snapshot.selectedId == page.id) {
            val remaining = mutable.value.active
            val next = remaining.getOrNull(index)?.id ?: remaining.lastOrNull()?.id
            mutable.update { it.copy(snapshot = it.snapshot.copy(selectedId = next)) }
            showPreview(next); syncHistory()
            runCatching { actions.select(next) }
        }
        return changed
    }

    /** Set by the Activity: it owns the MediaStore consent dialog. */
    var requestSourceTrash: ((Page, Boolean, Boolean) -> Unit)? = null

    /**
     * The ✕ button. A page shared from another app is removed outright: it was never a gallery
     * item of ours, so it does not belong in the app recycle bin. A gallery pick goes to the app
     * recycle bin and, if [removeSource] is set, the system is asked to trash the album original
     * as well. Long-pressing a thumbnail passes [removeSource] = false and only clears the queue.
     */
    fun deletePage(target: Page? = null, removeSource: Boolean = true) {
        val page = target ?: mutable.value.page ?: return
        if (mutable.value.busy != null) return
        whenPageReady {
            val current = mutable.value.snapshot.pages.firstOrNull { it.id == page.id && it.trashedAt == null }
                ?: return@whenPageReady
            if (current.shared) {
                task("删除图片…", allowDirty = true) {
                    actions.delete(current.id)
                    history.drop(current.id)
                    removeFromUi(setOf(current.id))
                    tell("已删除分享导入的图片")
                }
                return@whenPageReady
            }
            task(if (removeSource) "删除图片…" else "移出队列…") {
                val changed = leaveQueue(current)
                if (removeSource && changed.mediaUri != null) requestSourceTrash?.invoke(changed, true, true)
                tell(if (removeSource) "已移入回收站" else "已移出队列")
            }
        }
    }

    /** Home button: empties the queue. Shared pages are removed, gallery picks go to the recycle bin. */
    fun clearQueue() {
        if (mutable.value.active.isEmpty() || mutable.value.busy != null) return
        whenPageReady {
            task("清空队列…") {
                val pages = mutable.value.active
                val shared = pages.filter { it.shared }
                val gallery = pages.filterNot { it.shared }
                shared.forEach { actions.delete(it.id); history.drop(it.id) }
                gallery.forEach { actions.archive(it, automatic = false) }
                removeFromUi(pages.map { it.id }.toSet())
                tell("已清空队列")
            }
        }
    }

    /** Compatibility alias: instrumented tests and older callers use archive() for the ✕ action. */
    fun archive() = deletePage()

    /** Drops [ids] from the visible queue and selects the next live page. */
    private fun removeFromUi(ids: Set<String>) {
        val remaining = mutable.value.snapshot.pages.filterNot { it.id in ids }
        val nextId = mutable.value.snapshot.selectedId?.takeIf { id -> remaining.any { it.id == id && it.trashedAt == null } }
            ?: remaining.firstOrNull { it.trashedAt == null }?.id
        mutable.update { it.copy(snapshot = it.snapshot.copy(pages = remaining, selectedId = nextId), preview = null) }
        showPreview(nextId)
        syncHistory()
        viewModelScope.launch { runCatching { actions.select(nextId) } }
    }

    /** Brings a trashed page back into the queue with its edits. */
    fun restoreEdit(page: Page) = task("恢复编辑…") {
        val changed = actions.restore(page)
        replace(changed)
        mutable.update { it.copy(snapshot = it.snapshot.copy(selectedId = changed.id)) }
        showPreview(changed.id); syncHistory()
        tell("已恢复编辑到队列")
    }

    /** Restores the album original from the system recycle bin, keeping the page in the app trash. */
    fun restoreToAlbum(page: Page) {
        val changed = page.mediaUri
        if (changed == null) { tell("这张图片没有关联相册原图"); return }
        if (!page.sourceTrashed) { tell("相册原图没有移动过"); return }
        requestSourceTrash?.invoke(page, false, true)
    }

    fun sourceTrashResult(pageId: String, trashed: Boolean, changed: Boolean, message: String) {
        viewModelScope.launch {
            if (changed) mutable.value.snapshot.pages.firstOrNull { it.id == pageId }?.let { page ->
                val updated = page.copy(sourceTrashed = trashed)
                runCatching { actions.save(updated); replace(updated) }.onFailure { fail("来源状态保存失败：${it.message}") }
            }
            tell(message)
        }
    }

    /**
     * Deleting from the trash must work even while another page holds an unsaved edit; unlike page
     * switching this never needs the current page to be saved first.
     */
    fun delete(page: Page) = task("删除应用副本…", allowDirty = true) {
        // Keyed by id and re-read inside the actions layer, so a stale copy (for example one that
        // was archived a moment earlier) can never resurrect a removed row.
        if (mutable.value.snapshot.pages.none { it.id == page.id }) {
            tell("该项目已不存在")
            return@task
        }
        actions.delete(page.id)
        history.drop(page.id)
        val remaining = mutable.value.snapshot.pages.filterNot { p -> p.id == page.id }
        val nextId = mutable.value.snapshot.selectedId?.takeIf { id -> remaining.any { it.id == id && it.trashedAt == null } }
            ?: remaining.firstOrNull { it.trashedAt == null }?.id
        mutable.update { it.copy(snapshot = it.snapshot.copy(pages = remaining, selectedId = nextId), intake = IntakeUiState()) }
        showPreview(nextId)
        syncHistory()
        tell("已彻底删除")
    }

    fun savePreferences(preferences: Preferences) {
        viewModelScope.launch {
            runCatching { actions.savePreferences(preferences); mutable.update { it.copy(preferences = preferences) } }
                .onFailure { fail("设置保存失败：${it.message}") }
        }
    }

    /**
     * Automatic row detection: replaces the page's rows in one step and remembers the previous
     * rows so a single tap can restore them. Detection is a starting point for manual tuning, not
     * a final answer, so it must never require a confirmation dialog to undo.
     */
    fun detectRows() {
        val page = mutable.value.page ?: return
        val bitmap = mutable.value.preview ?: return
        // Automatic rows must never block the editor behind a model download: tell the user what is
        // missing and let them fetch it from the models sheet when they want it.
        val detectorReady = mutable.value.models.any { it.spec.key == mutable.value.selectedModel.detectorKey && it.available }
        if (!detectorReady) {
            fail("自动横线需要先下载检测模型：打开「模型」下载后可离线使用")
            return
        }
        task("准备检测模型…") {
            val result = actions.ocr.analyze(bitmap, page.edit.crop) { text -> mutable.update { it.copy(busy = text) } }
            val current = mutable.value.page
            if (current?.id != page.id || current.revision != page.revision) return@task
            if (result.rows.isEmpty()) {
                tell(result.note ?: "检测到 ${result.detectedBoxes} 个内容框，未找到可靠切分点，保留当前切线")
                return@task
            }
            applyAutoRows(page, result)
        }
    }

    private fun applyAutoRows(page: Page, result: RowSuggestion) {
        val rows = Geometry.withSuggestedRows(page.edit, result.rows, merge = false, page.width, page.height).rows
        if (rows.isEmpty()) { tell("未找到可靠的切分点，保留当前切线"); return }
        mutable.update { it.copy(autoRows = AutoRowsUndo(page.id, page.edit)) }
        edit(page.edit.copy(rows = rows))
        tell("自动生成 ${rows.size} 条横线，请检查并调整，可一键恢复")
    }

    /** Test seam: applies a known proposal through the production detection path. */
    internal fun applyAutoRowsForTest(page: Page, rows: List<Float>) {
        val result = RowSuggestion(rows = rows, questions = rows.size + 1, confidence = .7f, detectedBoxes = rows.size + 1)
        applyAutoRows(page, result)
    }

    /** Restores the exact rows that were in place before the last automatic detection. */
    fun undoAutoRows() {
        val page = mutable.value.page ?: return
        val saved = mutable.value.autoRows ?: return
        if (saved.pageId != page.id) return
        mutable.update { it.copy(autoRows = null) }
        edit(saved.edit)
        tell("已恢复自动识别前的横线")
    }

    fun downloadModel(spec: ModelSpec) = task("下载 ${spec.displayName}…") {
        actions.download(spec) { bytes, total -> mutable.update { it.copy(busy = "下载 ${spec.displayName} ${bytes * 100 / total.coerceAtLeast(1)}%") } }
        mutable.update { it.copy(models = actions.modelStates()) }
        tell("${spec.displayName}已就绪，可离线使用")
    }

    fun deleteModel(spec: ModelSpec) = task("清理 ${spec.displayName}…") {
        actions.deleteModel(spec)
        mutable.update { it.copy(models = actions.modelStates()) }
        tell("已清理 ${spec.displayName}")
    }

    fun restoreBundledModel(spec: ModelSpec) = task("恢复 ${spec.displayName}…") {
        actions.restoreBundledModel(spec)
        mutable.update { it.copy(models = actions.modelStates()) }
        tell("已从安装包恢复 ${spec.displayName}")
    }

    fun chooseModel(selection: ModelSelection) {
        viewModelScope.launch {
            runCatching { actions.chooseModels(selection); mutable.update { it.copy(selectedModel = selection) } }
                .onFailure { fail("模型选择保存失败：${it.message}") }
        }
    }

    fun thumbnailPath(page: Page): String = actions.thumbnail(page).absolutePath

    /** Test seam: imports raw bytes through the same storage path the picker uses. */
    internal suspend fun importForTest(bytes: ByteArray, name: String, rows: Int): Page =
        actions.store.importStream(java.io.ByteArrayInputStream(bytes), name, rows)

    fun refreshModels() { viewModelScope.launch { mutable.update { it.copy(models = actions.modelStates()) } } }

    fun backup(uri: Uri) = task("导出项目备份…") {
        actions.backup(uri, resolver)
        tell("项目备份已保存")
    }

    fun restoreBackup(uri: Uri) = task("恢复项目备份…") {
        val count = actions.restoreBackup(uri, resolver)
        val (snapshot, _) = actions.load()
        val selected = snapshot.active.firstOrNull()?.id
        mutable.update { it.copy(snapshot = snapshot.copy(selectedId = selected)) }
        showPreview(selected)
        tell("已恢复 $count 个项目，重复原图已跳过")
    }

    fun cancelTask() { actions.cancelDetection(); taskJob?.cancel() }

    private fun task(label: String, allowDirty: Boolean = false, action: suspend () -> Unit) {
        val state = mutable.value
        if (state.busy != null || state.loading) return
        if (state.dirty && !allowDirty) { fail("编辑尚未保存，请先重试保存"); return }
        mutable.update { it.copy(busy = label) }
        taskJob = viewModelScope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                tell("任务已取消，已完成的保存保留")
            } catch (error: OutOfMemoryError) {
                fail("可用内存不足，请使用更小图片后重试")
            } catch (error: Exception) {
                fail(error.message ?: "操作失败，请重试")
            } finally {
                mutable.update { it.copy(busy = null, models = actions.modelStates()) }
            }
        }
    }

    private fun replace(page: Page) {
        mutable.update { state -> state.copy(snapshot = state.snapshot.copy(pages = state.snapshot.pages.map { if (it.id == page.id) page else it })) }
    }

    private fun syncHistory() {
        val history = history.peek(mutable.value.snapshot.selectedId)
        mutable.update { it.copy(canUndo = history?.canUndo == true, canRedo = history?.canRedo == true) }
    }

    fun tell(text: String) { mutable.update { it.copy(message = text) } }
    fun fail(text: String) { mutable.update { it.copy(error = text) } }
    fun clearMessage() { mutable.update { it.copy(message = null) } }
    fun clearError() { mutable.update { it.copy(error = null) } }

    override fun onCleared() {
        actions.cancelDetection()
        actions.ocr.close()
        super.onCleared()
    }
}
