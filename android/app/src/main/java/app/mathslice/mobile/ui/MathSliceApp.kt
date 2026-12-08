package app.mathslice.mobile.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mathslice.mobile.feature.EditorViewModel
import app.mathslice.mobile.feature.PendingSuggestion
import kotlinx.coroutines.launch

private val LightColors = lightColorScheme(
    primary = Color(0xFF096C60), onPrimary = Color.White,
    primaryContainer = Color(0xFFC5EDE2), secondary = Color(0xFF80543A),
    secondaryContainer = Color(0xFFD2E8DE), onSecondaryContainer = Color(0xFF153B30),
    background = Color(0xFFF6F7F2), surface = Color(0xFFF6F7F2), surfaceVariant = Color(0xFFE5EAE2)
)
private val DarkColors = darkColorScheme(
    primary = Color(0xFF81D6C1), onPrimary = Color(0xFF00382E), primaryContainer = Color(0xFF175044),
    secondaryContainer = Color(0xFF2E5147), onSecondaryContainer = Color(0xFFB8E8D9),
    background = Color(0xFF111714), surface = Color(0xFF111714), surfaceVariant = Color(0xFF29352E)
)

/** Host callbacks the Activity owns because they need system pickers or permissions. */
data class EditorHost(
    val importImages: () -> Unit,
    val manageMedia: () -> Unit,
    val exportBackup: () -> Unit,
    val restoreBackup: () -> Unit
)

@Composable
fun MathSliceApp(model: EditorViewModel, host: EditorHost) {
    val state by model.state.collectAsStateWithLifecycle()
    val session = rememberEditorSession(state.snapshot.selectedId, state.page?.edit?.crop ?: app.mathslice.mobile.core.model.Bounds())
    session.bind(state.snapshot.selectedId, state.page?.edit?.crop ?: app.mathslice.mobile.core.model.Bounds())
    val snackbar = remember { SnackbarHostState() }
    var sheet by rememberSaveable { mutableStateOf<Sheet?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(state.message) {
        state.message?.let { message ->
            scope.launch { snackbar.showSnackbar(message) }
            model.clearMessage()
        }
    }
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                EditorTopBar(state, onOpenTrash = { sheet = Sheet.TRASH }, onOpenSettings = { sheet = Sheet.SETTINGS })
            },
            bottomBar = { EditorBottomBar(model, state, host, session, openSheet = { sheet = it }) }
        ) { padding ->
            EditorContent(model, state, host, session, openSheet = { sheet = it }, modifier = Modifier.fillMaxSize().padding(padding))
        }
        state.suggestion?.let { SuggestionDialog(model, it) }
        state.intake.prompt?.let { DeleteSourceDialog(model, it) }
        state.intake.deleteError?.let { SourceDeleteErrorDialog(model, it) }
        state.error?.let { error ->
            AlertDialog(
                onDismissRequest = model::clearError,
                title = { Text("操作未完成") },
                text = { Text(error) },
                confirmButton = { TextButton(onClick = model::clearError) { Text("知道了") } }
            )
        }
        state.busy?.let { busy ->
            AlertDialog(
                onDismissRequest = {},
                title = { Text("正在处理") },
                text = { Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(busy) } },
                confirmButton = { TextButton(onClick = model::cancelTask) { Text("取消") } }
            )
        }
        if (!state.preferences.introduced && !state.loading) IntroDialog(model, host)
        sheet?.let { current ->
            EditorSheet(current, model, state, host, session, close = { sheet = null }, openSheet = { sheet = it })
        }
    }
}

@Composable
private fun IntroDialog(model: EditorViewModel, host: EditorHost) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("开始前，了解照片权限") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("导入只访问你选中的图片；导出到相册不需要读取整个图库。裁切与识别都在本机完成。")
                Text("可选的媒体管理授权用于回收系统来源照片。拒绝授权仍可使用应用回收站。")
                Text("从旧版升级请先保留备份，再在设置中恢复。旧数据不会被清理。")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                model.savePreferences(model.state.value.preferences.copy(introduced = true))
                host.manageMedia()
            }) { Text("了解并授权") }
        },
        dismissButton = {
            TextButton(onClick = { model.savePreferences(model.state.value.preferences.copy(introduced = true)) }) { Text("先选图片使用") }
        }
    )
}

@Composable
private fun SuggestionDialog(model: EditorViewModel, suggestion: PendingSuggestion) {
    val result = suggestion.result
    val extraAnchorRows = result.usedAnchors && result.rows.size > result.whitespaceRows.size
    AlertDialog(
        onDismissRequest = model::dismissSuggestion,
        title = { Text("建议 ${result.rows.size} 条横线") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("检测到 ${result.detectedBoxes} 个内容框，用时 ${result.elapsedMs} ms。")
                if (result.recognised) {
                    Text("识别到 ${result.anchorCount} 个题号：${result.anchorSamples.joinToString(" ")}")
                } else {
                    Text("未识别题号，仅按题间空白建议。下载序号识别模型可提高多段题准确度。")
                }
                result.note?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("应用后可撤销，竖线与框选保留。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { model.applySuggestion(merge = false) }) { Text("替换横线") } },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = model::dismissSuggestion) { Text("取消") }
                TextButton(onClick = { model.applySuggestion(merge = true) }) { Text("合并") }
                if (extraAnchorRows) TextButton(onClick = { model.applySuggestion(merge = false, useAnchorsOnly = true) }) { Text("仅序号") }
            }
        }
    )
}
