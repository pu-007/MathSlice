package app.mathslice.mobile.ui

import android.app.Activity
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mathslice.mobile.feature.DeletePrompt
import app.mathslice.mobile.feature.EditorViewModel

/** Asks the user before removing successfully imported source files. */
@Composable
fun DeleteSourceDialog(model: EditorViewModel, prompt: DeletePrompt) {
    val context = LocalContext.current
    val deleteMedia = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) model.deleteImportedSources(true, true)
        else model.deleteImportedSources(false)
    }
    AlertDialog(
        onDismissRequest = model::dismissIntake,
        title = { Text("删除源文件？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("已导入 ${prompt.importedPages} 页。导入的是应用内副本，删除源文件不会影响这些页面。")
                if (prompt.deletable.isNotEmpty()) {
                    Text("可请求删除：", style = MaterialTheme.typography.titleSmall)
                    prompt.deletable.forEach { info ->
                        Text(
                            "${info.displayName} · ${info.sizeLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (prompt.blocked.isNotEmpty()) {
                    Text("无法删除：", style = MaterialTheme.typography.titleSmall)
                    prompt.blocked.forEach { info ->
                        Text(
                            "${info.displayName} · ${info.deleteBlockedReason ?: "来源不允许删除"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (!prompt.canOffer) {
                    Text("没有可删除的来源文件，原文件保持不变。", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val media = prompt.deletable.mapNotNull { it.mediaUri }.distinct()
                if (media.isEmpty()) model.deleteImportedSources(true)
                else {
                    val request = runCatching { MediaStore.createDeleteRequest(context.contentResolver, media) }.getOrNull()
                    if (request == null) model.deleteImportedSources(true)
                    else deleteMedia.launch(IntentSenderRequest.Builder(request.intentSender).build())
                }
            }, enabled = prompt.canOffer) { Text("删除源文件") }
        },
        dismissButton = { TextButton(onClick = { model.deleteImportedSources(false) }) { Text("保留源文件") } }
    )
}

/** Failure notice for sources that could not be deleted; the imported pages are unaffected. */
@Composable
fun SourceDeleteErrorDialog(model: EditorViewModel, message: String) {
    AlertDialog(
        onDismissRequest = model::dismissIntake,
        title = { Text("源文件未全部删除") },
        text = { Text("$message\n\n已导入的页面不受影响。") },
        confirmButton = { TextButton(onClick = model::dismissIntake) { Text("知道了") } }
    )
}
