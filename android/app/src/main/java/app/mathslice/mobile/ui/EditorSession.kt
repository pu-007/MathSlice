package app.mathslice.mobile.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.mathslice.mobile.core.model.Bounds

/**
 * Per-page canvas state shared by the toolbar, the sheets and the canvas itself.
 *
 * It lives above both surfaces on purpose: when the same flag was kept inside each composable,
 * "快速裁边" and "画新框" opened a mode that only one of them could see.
 */
@Stable
class EditorSession(pageId: String?, initialCrop: Bounds) {
    var tool by mutableStateOf(CanvasTool.EDIT)
    var selected by mutableStateOf<String?>(null)
    var cropDraft by mutableStateOf(initialCrop)
    /** Crop value when the crop tool was entered, restored on cancel. */
    var cropBefore by mutableStateOf(initialCrop)
    private var boundPage: String? = pageId

    /** Resets transient tool state when the page changes, keeping edits per page. */
    fun bind(pageId: String?, crop: Bounds) {
        if (pageId == boundPage) return
        boundPage = pageId
        tool = CanvasTool.EDIT
        selected = null
        cropDraft = crop
    }

    fun startCrop(crop: Bounds) {
        cropBefore = crop
        cropDraft = crop
        tool = CanvasTool.CROP
    }

    fun toggleDrawBox() {
        tool = if (tool == CanvasTool.DRAW_BOX) CanvasTool.EDIT else CanvasTool.DRAW_BOX
    }
}

@Composable
fun rememberEditorSession(pageId: String?, crop: Bounds): EditorSession =
    remember(pageId) { EditorSession(pageId, crop) }
