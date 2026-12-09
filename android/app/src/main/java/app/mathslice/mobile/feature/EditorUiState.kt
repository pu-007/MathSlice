package app.mathslice.mobile.feature

import android.graphics.Bitmap
import app.mathslice.mobile.core.model.Edit
import app.mathslice.mobile.core.model.EditHistory
import app.mathslice.mobile.core.model.Page
import app.mathslice.mobile.core.model.Preferences
import app.mathslice.mobile.core.model.ProjectSnapshot
import app.mathslice.mobile.data.model.ModelState
import app.mathslice.mobile.ocr.RowSuggestion

/**
 * Snapshot of a page's rows from just before an automatic detection, keyed by page id. Keeping the
 * rows themselves (instead of relying on the undo stack) means later manual tweaks never turn the
 * "restore" button into an unrelated undo.
 */
data class AutoRowsUndo(val pageId: String, val edit: Edit)

/** One page whose rows were replaced by an automatic detection, kept for a queue-wide undo. */
data class AutoRowsSnapshot(val pageId: String, val edit: Edit, val applied: Edit = edit)

/** A suggestion is bound to one page revision; a stale one must never modify the edit. */
data class PendingSuggestion(val pageId: String, val revision: Long, val result: RowSuggestion)

data class EditorUiState(
    val loading: Boolean = true,
    val snapshot: ProjectSnapshot = ProjectSnapshot(),
    val preferences: Preferences = Preferences(),
    val preview: Bitmap? = null,
    val previewFailed: Boolean = false,
    val busy: String? = null,
    val message: String? = null,
    val error: String? = null,
    val dirty: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val suggestion: PendingSuggestion? = null,
    /** Rows replaced by the last automatic detection, kept so one tap can restore them. */
    val autoRows: AutoRowsUndo? = null,
    /** Edits from before a queue-wide automatic detection, restored by one undo. */
    val autoRowsBatch: List<AutoRowsSnapshot> = emptyList(),
    /** True while the queue is in multi-select mode for bulk removal. */
    val selecting: Boolean = false,
    val selection: Set<String> = emptySet(),
    val intake: IntakeUiState = IntakeUiState(),
    val models: List<ModelState> = emptyList(),
    val selectedModel: app.mathslice.mobile.data.model.ModelSelection = app.mathslice.mobile.data.model.ModelSelection()
) {
    val active get() = snapshot.active
    val trash get() = snapshot.trash
    val page: Page? get() = snapshot.page(snapshot.selectedId)
    val pageIndex get() = active.indexOfFirst { it.id == page?.id }
    val enabled get() = busy == null && !loading
    val recognizerReady get() = models.any { it.spec.key == selectedModel.recognizerKey && it.available }
}

/** History lives outside the immutable state because it is mutable and never rendered. */
class EditorHistory {
    private val map = mutableMapOf<String, EditHistory>()
    fun of(pageId: String) = map.getOrPut(pageId) { EditHistory() }
    fun peek(pageId: String?) = pageId?.let { map[it] }
    fun drop(pageId: String) { map.remove(pageId) }
}
