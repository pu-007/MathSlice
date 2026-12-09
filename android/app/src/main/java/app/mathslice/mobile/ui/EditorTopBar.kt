package app.mathslice.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mathslice.mobile.BuildConfig
import app.mathslice.mobile.feature.EditorUiState
import app.mathslice.mobile.feature.EditorViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorTopBar(model: EditorViewModel, state: EditorUiState, onHome: () -> Unit, onOpenTrash: () -> Unit, onOpenSettings: () -> Unit) {
    TopAppBar(
        title = {
            // One tap: back to the home screen with an empty queue. The system back gesture does the
            // same thing (see MathSliceApp).
            TextButton(onClick = onHome, enabled = state.enabled) {
                Text("主页", fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
            }
        },
        actions = {
            if (state.selecting) {
                val allSelected = state.active.isNotEmpty() && state.selection.containsAll(state.active.map { it.id })
                TextButton(onClick = model::toggleSelectAll, enabled = state.enabled) {
                    Text(if (allSelected) "取消全选" else "全选")
                }
                TextButton(onClick = { model.removeSelectedFromQueue() }, enabled = state.enabled && state.selection.isNotEmpty()) {
                    Text("移出 ${state.selection.size}")
                }
                TextButton(onClick = model::toggleSelecting, enabled = state.enabled) { Text("取消") }
            } else {
                if (state.page != null) {
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        TextButton(onClick = { expanded = true }, enabled = state.enabled && !state.dirty) { Text("操作") }
                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            DropdownMenuItem(text = { Text("导出本页") }, onClick = { expanded = false; model.export() })
                            DropdownMenuItem(text = { Text("导出全部队列") }, onClick = { expanded = false; model.exportQueue() })
                            DropdownMenuItem(text = { Text("识别本页横线") }, onClick = { expanded = false; model.detectRows() })
                            val page = state.page
                            if (page != null && page.exportRevision == page.revision && page.exports.any { it.error != null }) {
                                DropdownMenuItem(text = { Text("重试本页失败区域") }, onClick = { expanded = false; model.export(failedOnly = true) })
                            }
                        }
                    }
                }
                IconButton(
                    onClick = { model.toggleSelecting() },
                    enabled = state.enabled && state.active.isNotEmpty(),
                    modifier = Modifier.semantics { contentDescription = "多选" }
                ) { Icon(Icons.Outlined.CheckCircle, contentDescription = null) }
                IconButton(onClick = onOpenTrash, enabled = state.enabled, modifier = Modifier.semantics { contentDescription = "回收站" }) {
                    Icon(Icons.Outlined.Delete, contentDescription = null)
                }
                TextButton(onClick = onOpenSettings, enabled = state.enabled) { Text("设置") }
            }
        }
    )
}

@Composable
fun VersionLabel(modifier: Modifier = Modifier) {
    Text(
        "Kotlin · Compose  /  v${BuildConfig.VERSION_NAME}",
        modifier = modifier.padding(vertical = 20.dp),
        style = MaterialTheme.typography.labelSmall
    )
}
