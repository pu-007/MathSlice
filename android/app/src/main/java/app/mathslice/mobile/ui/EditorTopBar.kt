package app.mathslice.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.mathslice.mobile.BuildConfig
import app.mathslice.mobile.feature.EditorUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorTopBar(state: EditorUiState, onHome: () -> Unit, onOpenTrash: () -> Unit, onOpenSettings: () -> Unit) {
    TopAppBar(
        title = {
            // One tap: back to the home screen with an empty queue.
            TextButton(onClick = onHome, enabled = state.enabled) {
                Text("主页", fontWeight = FontWeight.SemiBold, fontSize = 22.sp)
            }
        },
        actions = {
            TextButton(onClick = onOpenTrash, enabled = state.enabled) {
                Text(if (state.trash.isEmpty()) "回收站" else "回收站 ${state.trash.size}")
            }
            TextButton(onClick = onOpenSettings, enabled = state.enabled) { Text("设置") }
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
