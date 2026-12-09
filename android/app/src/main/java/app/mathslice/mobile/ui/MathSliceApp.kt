package app.mathslice.mobile.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mathslice.mobile.feature.EditorViewModel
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
    /** Imports the picked files and then runs automatic row detection on the whole queue. */
    val smartImport: () -> Unit,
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
    var confirmHome by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(state.message) {
        state.message?.let { message ->
            scope.launch {
                snackbar.showSnackbar(
                    message = message,
                    duration = SnackbarDuration.Short,
                    withDismissAction = false
                )
            }
            model.clearMessage()
        }
    }
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors) {
        // Global back gesture: leave multi-select if active; otherwise ask before clearing the queue
        // and returning home. With an empty queue the gesture falls through to the system.
        BackHandler(enabled = state.selecting || state.active.isNotEmpty()) {
            when {
                state.selecting -> model.toggleSelecting()
                state.active.isNotEmpty() -> confirmHome = true
            }
        }
        Scaffold(
            topBar = {
                EditorTopBar(
                    model, state,
                    onHome = {
                        if (state.active.isEmpty()) model.clearQueue() else confirmHome = true
                    },
                    onOpenTrash = { sheet = Sheet.TRASH },
                    onOpenSettings = { sheet = Sheet.SETTINGS }
                )
            },
            bottomBar = { EditorBottomBar(model, state, host, session, openSheet = { sheet = it }) }
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                EditorContent(model, state, host, session, openSheet = { sheet = it }, modifier = Modifier.fillMaxSize())
                // Top-anchored message banner: clear of the bottom buttons, short-lived, swipe to dismiss.
                SnackbarHost(
                    snackbar,
                    modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = 12.dp, vertical = 8.dp)
                ) { data -> Snackbar(snackbarData = data) }
            }
        }
        state.intake.prompt?.let { DeleteSourceDialog(model, it) }
        if (confirmHome) {
            AlertDialog(
                onDismissRequest = { confirmHome = false },
                title = { Text("回到主页并清空队列？") },
                text = { Text("队列里的 ${state.active.size} 张图片只会从队列移除，不会删除相册原图，也不会进入回收站。当前未保存的操作会结束。") },
                confirmButton = {
                    TextButton(onClick = { confirmHome = false; model.clearQueue() }) { Text("清空并返回") }
                },
                dismissButton = { TextButton(onClick = { confirmHome = false }) { Text("取消") } }
            )
        }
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
