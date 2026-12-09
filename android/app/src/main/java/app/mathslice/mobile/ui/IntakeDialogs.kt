package app.mathslice.mobile.ui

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

/**
 * First-run choice for what happens to gallery originals.
 *
 * This dialog only records the preference. It must never delete anything: deletion happens later,
 * once a page's slices have all been exported. The old version launched a system delete request
 * from this button, which removed the original the moment the user answered.
 */
@Composable
fun DeleteSourceDialog(model: EditorViewModel, prompt: DeletePrompt) {
    AlertDialog(
        onDismissRequest = { model.answerDeletePrompt(false) },
        title = { Text("导出后如何处理相册原图？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("已导入 ${prompt.importedPages} 页。这里只是设置偏好，不会现在删除任何文件。")
                Text("选择「全部导出后删除」后，当这一页的所有切片都成功导出，应用会请求系统把这次从相册选择的原图移入回收站。分享进来的文件不受影响。")
                Text("之后可在设置中随时修改。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (prompt.deletable.isNotEmpty()) {
                    Text("可删除的相册原图：", style = MaterialTheme.typography.titleSmall)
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
                    Text("只能保留（无法删除）：", style = MaterialTheme.typography.titleSmall)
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
            }
        },
        confirmButton = {
            TextButton(onClick = { model.answerDeletePrompt(true) }, enabled = prompt.canOffer) { Text("全部导出后删除") }
        },
        dismissButton = {
            TextButton(onClick = { model.answerDeletePrompt(false) }) { Text("始终保留") }
        }
    )
}
