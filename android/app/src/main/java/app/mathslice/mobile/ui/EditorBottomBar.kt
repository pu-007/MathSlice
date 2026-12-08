package app.mathslice.mobile.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.mathslice.mobile.core.model.EditMode
import app.mathslice.mobile.core.model.Geometry
import app.mathslice.mobile.core.model.Page
import app.mathslice.mobile.feature.EditorUiState
import app.mathslice.mobile.feature.EditorViewModel

/**
 * Bottom action bar: three always-visible rows.
 *
 * There is intentionally no "tools" menu. Only settings and content lists (regions, trash, models,
 * backup) live in sheets; every editing action is one tap away:
 *
 * row 1 – mode, rotate, crop
 * row 2 – add row / draw box, add column, copy previous, export
 * row 3 – undo, redo, previous, page x/y, next, regions, import
 *
 * "加横线" keeps its long-press shortcut: tap adds one manual line, long-press runs automatic
 * detection (content blocks + question numbers). Detection replaces the rows directly and shows a
 * one-tap "恢复原横线" bar; double-tapping a row on the canvas deletes it.
 */
@Composable
fun EditorBottomBar(
    model: EditorViewModel,
    state: EditorUiState,
    host: EditorHost,
    session: EditorSession,
    openSheet: (Sheet) -> Unit
) {
    val page = state.page
    if (page == null) {
        if (!state.loading) {
            Surface(tonalElevation = 3.dp) {
                Row(Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Button(
                        onClick = host.importImages,
                        enabled = state.enabled,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    ) { Text("导入图片或 PDF") }
                }
            }
        }
        return
    }
    Surface(tonalElevation = 3.dp) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 10.dp, vertical = 6.dp)) {
            if (session.tool == CanvasTool.CROP) {
                CropBar(model, session)
                return@Column
            }
            EditRow(model, state, page, session)
            Spacer(Modifier.height(4.dp))
            ActionRow(model, state, page, session)
            state.autoRows?.takeIf { it.pageId == page.id }?.let { saved ->
                Spacer(Modifier.height(2.dp))
                AutoRowsBar(model, saved.edit.rows.size, state.enabled)
            }
            Spacer(Modifier.height(2.dp))
            NavigationRow(model, state, host, openSheet)
        }
    }
}

/**
 * Shown right after automatic detection. Restoring is a single tap and stays available while the
 * page is open, so manual tweaks never force the user back through the undo stack.
 */
@Composable
private fun AutoRowsBar(model: EditorViewModel, previousCount: Int, enabled: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "自动横线已应用（原 $previousCount 条）",
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.weight(1f)
        )
        TextButton(
            onClick = model::undoAutoRows,
            enabled = enabled,
            modifier = Modifier.heightIn(min = 44.dp).testTag("undoAutoRows")
        ) { Text("恢复原横线") }
    }
}

@Composable
private fun CropBar(model: EditorViewModel, session: EditorSession) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = { session.cropDraft = session.cropBefore; session.tool = CanvasTool.EDIT },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
        ) { Text("取消裁边") }
        Button(
            onClick = { model.applyCrop(session.cropDraft); session.tool = CanvasTool.EDIT },
            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            enabled = session.cropDraft.valid()
        ) { Text("应用裁边") }
    }
}

@Composable
private fun EditRow(model: EditorViewModel, state: EditorUiState, page: Page, session: EditorSession) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        ModeChip(state, session, EditMode.GRID, "切线", model)
        Spacer(Modifier.width(4.dp))
        ModeChip(state, session, EditMode.BOXES, "框选", model)
        Spacer(Modifier.width(6.dp))
        RotateButton("⟲", "左转 90°", "rotateLeft", state.enabled) { model.rotate(clockwise = false) }
        Spacer(Modifier.width(4.dp))
        RotateButton("⟳", "右转 90°", "rotateRight", state.enabled) { model.rotate(clockwise = true) }
        Spacer(Modifier.weight(1f))
        TextButton(
            onClick = { session.startCrop(page.edit.crop) },
            enabled = state.enabled && session.tool != CanvasTool.CROP,
            modifier = Modifier.heightIn(min = 44.dp).semantics { contentDescription = "裁边" }
        ) { Text("裁边") }
    }
}

@Composable
private fun ActionRow(model: EditorViewModel, state: EditorUiState, page: Page, session: EditorSession) {
    val compact = isCompactHeight(LocalConfiguration.current)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (page.edit.mode == EditMode.GRID) {
            AddRowButton(
                label = if (compact) "横线" else "加横线",
                enabled = state.enabled,
                onClick = { model.addCut(true) },
                onLongClick = { model.detectRows() }
            )
            OutlinedButton(
                onClick = { model.addCut(false) },
                enabled = state.enabled,
                modifier = Modifier.heightIn(min = 48.dp).testTag("addCol")
            ) { Text("加列") }
            OutlinedButton(
                onClick = model::copyPrevious,
                enabled = state.enabled && state.pageIndex > 0,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text("复制") }
        } else {
            OutlinedButton(
                onClick = session::toggleDrawBox,
                enabled = state.enabled,
                modifier = Modifier.heightIn(min = 48.dp).weight(1f).testTag("drawBox")
            ) { Text(if (session.tool == CanvasTool.DRAW_BOX) "完成画框" else "画新框") }
        }
        Spacer(Modifier.weight(1f))
        Button(
            onClick = { model.export() },
            enabled = state.enabled && !state.dirty && Geometry.regions(page.edit).any { !it.excluded },
            modifier = Modifier.heightIn(min = 48.dp).testTag("exportAll")
        ) { Text("导出") }
    }
}

@Composable
private fun ModeChip(state: EditorUiState, session: EditorSession, mode: EditMode, label: String, model: EditorViewModel) {
    FilterChip(
        selected = state.page?.edit?.mode == mode,
        onClick = { session.tool = CanvasTool.EDIT; model.setMode(mode) },
        enabled = state.enabled,
        label = { Text(label) },
        modifier = Modifier.semantics { contentDescription = "$label 模式" }
    )
}

@Composable
private fun RotateButton(glyph: String, description: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.size(44.dp).testTag(tag).semantics { contentDescription = description }
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(glyph, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        }
    }
}

/**
 * Tap = one manual line, long-press = automatic suggestion.
 *
 * The clickable area is the Surface itself (not nested inside a Button), so a long-press does not
 * also fire a click.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AddRowButton(label: String, enabled: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag("addRow")
            .combinedClickable(
                enabled = enabled,
                onLongClickLabel = "自动横线建议",
                onLongClick = onLongClick,
                onClickLabel = "加一条横线",
                onClick = onClick
            )
    ) {
        Box(Modifier.padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun NavigationRow(model: EditorViewModel, state: EditorUiState, host: EditorHost, openSheet: (Sheet) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = model::undo, enabled = state.enabled && state.canUndo, modifier = Modifier.heightIn(min = 44.dp)) { Text("撤销") }
        TextButton(onClick = model::redo, enabled = state.enabled && state.canRedo, modifier = Modifier.heightIn(min = 44.dp)) { Text("重做") }
        TextButton(
            onClick = { model.navigate(-1) },
            enabled = state.enabled && !state.dirty && state.pageIndex > 0,
            modifier = Modifier.heightIn(min = 44.dp).semantics { contentDescription = "上一张" }
        ) { Text("‹") }
        Text("${state.pageIndex + 1}/${state.active.size}", style = MaterialTheme.typography.labelMedium)
        TextButton(
            onClick = { model.navigate(1) },
            enabled = state.enabled && !state.dirty && state.pageIndex < state.active.lastIndex,
            modifier = Modifier.heightIn(min = 44.dp).semantics { contentDescription = "下一张" }
        ) { Text("›") }
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { openSheet(Sheet.REGIONS) }, enabled = state.enabled, modifier = Modifier.heightIn(min = 44.dp)) { Text("区域") }
        TextButton(onClick = host.importImages, enabled = state.enabled, modifier = Modifier.heightIn(min = 44.dp)) { Text("导入") }
    }
}
