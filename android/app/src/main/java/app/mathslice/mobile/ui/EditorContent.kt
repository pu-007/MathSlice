package app.mathslice.mobile.ui

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mathslice.mobile.core.model.Bounds
import app.mathslice.mobile.core.model.EditMode
import app.mathslice.mobile.core.model.Geometry
import app.mathslice.mobile.core.model.Page
import app.mathslice.mobile.feature.EditorUiState
import app.mathslice.mobile.feature.EditorViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun EditorContent(
    model: EditorViewModel,
    state: EditorUiState,
    host: EditorHost,
    session: EditorSession,
    openSheet: (Sheet) -> Unit,
    modifier: Modifier = Modifier
) {
    val page = state.page
    when {
        state.loading -> Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        page == null -> EmptyState(state, host, openSheet, modifier)
        else -> PageEditor(model, state, session, page, openSheet, modifier)
    }
}

@Composable
private fun EmptyState(state: EditorUiState, host: EditorHost, openSheet: (Sheet) -> Unit, modifier: Modifier) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.primaryContainer) {
            Column(Modifier.padding(horizontal = 38.dp, vertical = 30.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(3) { HorizontalDivider(Modifier.width(92.dp), thickness = 3.dp, color = MaterialTheme.colorScheme.primary.copy(alpha = .65f)) }
            }
        }
        Spacer(Modifier.height(28.dp))
        Text("一页作业，逐题收好", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        Text("导入扫描图片，调整切线或画框。\n原图留在本机，题目按原尺寸保存。", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(28.dp))
        Button(onClick = host.importImages, enabled = state.enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("导入图片") }
        TextButton(onClick = { openSheet(Sheet.SETTINGS) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("恢复项目备份") }
        VersionLabel()
    }
}

@Composable
private fun PageEditor(model: EditorViewModel, state: EditorUiState, session: EditorSession, page: Page, openSheet: (Sheet) -> Unit, modifier: Modifier) {
    Column(modifier.padding(horizontal = 12.dp)) {
        // One compact row: keep count on the left; recycle bin and delete on the right.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (state.dirty) "尚未保存 · 点此重试" else "${Geometry.regions(page.edit).count { !it.excluded }} 个保留",
                Modifier.weight(1f).clickable(enabled = state.dirty, onClick = model::retrySave).padding(vertical = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = if (state.dirty) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
            IconButton(
                onClick = { openSheet(Sheet.TRASH) },
                enabled = state.enabled,
                modifier = Modifier.testTag("trashPage").semantics { contentDescription = "回收站" }
            ) { Icon(Icons.Outlined.Delete, contentDescription = null) }
            TextButton(onClick = { model.deletePage() }, enabled = state.enabled && !state.dirty) { Text("删除") }
        }
        Box(
            Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            state.preview?.let { bitmap ->
                PageCanvas(
                    page = page, bitmap = bitmap, tool = session.tool, selected = session.selected, enabled = state.enabled,
                    cropDraft = session.cropDraft, onCropDraft = { session.cropDraft = it }, onEdit = model::edit,
                    onSelect = { session.selected = it },
                    onToggle = model::toggle, onExport = { model.export(it) },
                    onDeleteRow = { id -> model.deleteCut(id); session.selected = null },
                    onDrawn = { session.tool = CanvasTool.EDIT },
                    onCropped = {}, onSwipe = { model.navigate(it) }, modifier = Modifier.fillMaxSize().testTag("pageCanvas")
                )
            } ?: CircularProgressIndicator()
        }
        if (state.active.size > 1) LazyRow(Modifier.height(52.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(state.active, key = { it.id }) { item ->
                Thumbnail(model, item, item.id == page.id, state.enabled && !state.dirty)
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Thumbnail(model: EditorViewModel, page: Page, selected: Boolean, enabled: Boolean) {
    val bitmap by produceState<android.graphics.Bitmap?>(null, page.id) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(model.thumbnailPath(page)) }
    }
    Surface(
        // Tap switches page; long-press clears it from the queue (the album original is untouched).
        modifier = Modifier.size(48.dp)
            .combinedClickable(
                enabled = enabled,
                onClick = { model.select(page.id) },
                onLongClickLabel = "移出队列",
                onLongClick = { model.deletePage(page, removeSource = false) }
            )
            .semantics { contentDescription = "切换到 ${page.name}" },
        shape = RoundedCornerShape(8.dp),
        border = if (selected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null
    ) {
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().padding(3.dp), contentScale = ContentScale.Fit) }
    }
}
