package app.mathslice.mobile.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mathslice.mobile.core.model.Bounds
import app.mathslice.mobile.core.model.EditMode
import app.mathslice.mobile.core.model.Geometry
import app.mathslice.mobile.core.model.Preferences
import app.mathslice.mobile.core.model.Region
import app.mathslice.mobile.data.model.ModelSpec
import app.mathslice.mobile.data.model.ModelStatus
import app.mathslice.mobile.data.model.Models
import app.mathslice.mobile.feature.EditorUiState
import app.mathslice.mobile.feature.EditorViewModel

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun EditorSheet(
    sheet: Sheet,
    model: EditorViewModel,
    state: EditorUiState,
    host: EditorHost,
    session: EditorSession,
    close: () -> Unit,
    openSheet: (Sheet) -> Unit
) {
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp).verticalScroll(rememberScrollState())) {
            Text(sheet.title, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            when (sheet) {
                Sheet.REGIONS -> RegionsSheet(model, state, close)
                Sheet.TRASH -> TrashSheet(model, state, close)
                Sheet.MODELS -> ModelsSheet(model, state, close)
                Sheet.SETTINGS -> SettingsSheet(model, state, host, close, openSheet)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun RegionsSheet(model: EditorViewModel, state: EditorUiState, close: () -> Unit) {
    val page = state.page ?: return
    Text("可点按画布或在下方操作每个区域。", style = MaterialTheme.typography.bodySmall)
    Geometry.regions(page.edit).forEach { region: Region ->
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(region.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { model.toggle(region.id) }, enabled = state.enabled) { Text(if (region.excluded) "恢复" else "忽略") }
            TextButton(onClick = { model.export(region.id) }, enabled = state.enabled && !region.excluded && !state.dirty) { Text("导出") }
        }
    }
    if (page.exports.isNotEmpty()) {
        HorizontalDivider()
        Text("最近导出${if (page.exportRevision != page.revision) "（编辑前）" else ""}", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleSmall)
        page.exports.forEach { result ->
            Text(
                if (result.uri != null) "已保存 · ${result.name}" else "失败 · ${result.error}",
                Modifier.padding(vertical = 2.dp), style = MaterialTheme.typography.bodySmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
        if (page.exportRevision == page.revision && page.exports.any { it.error != null }) {
            Action("重试失败区域", state.enabled && !state.dirty) { close(); model.export(failedOnly = true) }
        }
    }
}

@Composable
private fun TrashSheet(model: EditorViewModel, state: EditorUiState, close: () -> Unit) {
    if (state.trash.isEmpty()) {
        Text("回收站是空的", Modifier.padding(vertical = 28.dp))
        return
    }
    Text("侧栏图标回收到这里的图片。可分开恢复编辑或相册原图。", style = MaterialTheme.typography.bodySmall)
    state.trash.sortedByDescending { it.trashedAt }.forEach { item ->
        Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp))
        Text(
            when {
                item.shared -> "分享导入的图片"
                item.sourceTrashed -> "相册原图已移入系统回收站"
                item.mediaUri != null -> "相册原图仍在"
                else -> "没有关联相册原图"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row {
            TextButton(onClick = { close(); model.restoreEdit(item) }, enabled = state.enabled) { Text("恢复编辑") }
            if (item.mediaUri != null) {
                TextButton(onClick = { model.restoreToAlbum(item) }, enabled = state.enabled && item.sourceTrashed) { Text("恢复相册原图") }
            }
            TextButton(onClick = { model.delete(item) }, enabled = state.enabled) { Text("彻底删除") }
        }
        HorizontalDivider()
    }
}

@Composable
private fun ModelsSheet(model: EditorViewModel, state: EditorUiState, close: () -> Unit) {
    Text("模型只在本机运行，不识别整页文字，也不上传题目。首次使用需要下载并校验 SHA-256。", style = MaterialTheme.typography.bodySmall)
    Spacer(Modifier.height(12.dp))
    Text("检测模型（按空白切分）", style = MaterialTheme.typography.titleSmall)
    Models.detectors.forEach { spec -> ModelRow(model, state, spec, selected = state.selectedModel.detectorKey == spec.key) { model.chooseModel(state.selectedModel.copy(detectorKey = spec.key)) } }
    Spacer(Modifier.height(16.dp))
    Text("序号识别模型（识别 1. / (x) / ①）", style = MaterialTheme.typography.titleSmall)
    Models.recognizers.forEach { spec -> ModelRow(model, state, spec, selected = state.selectedModel.recognizerKey == spec.key) { model.chooseModel(state.selectedModel.copy(recognizerKey = spec.key)) } }
    Spacer(Modifier.height(12.dp))
    Text(
        "tiny 最快、small 默认、medium 更准但更慢更热。下载地址来自 Hugging Face 官方 PaddlePaddle 仓库，版本与哈希随应用固定。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Action("刷新模型状态", state.enabled) { model.refreshModels() }
}

@Composable
private fun ModelRow(model: EditorViewModel, state: EditorUiState, spec: ModelSpec, selected: Boolean, onSelect: () -> Unit) {
    val modelState = state.models.firstOrNull { it.spec.key == spec.key }
    val status = modelState?.status ?: ModelStatus.MISSING
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onSelect)
        Column(Modifier.weight(1f)) {
            Text(spec.displayName, style = MaterialTheme.typography.bodyMedium)
            Text(
                "${spec.summary} · ${spec.sizeLabel}" + when (status) {
                    ModelStatus.READY -> " · 已就绪"
                    ModelStatus.PARTIAL -> " · 已下载 ${(modelState?.progress ?: 0f).let { (it * 100).toInt() }}%"
                    ModelStatus.MISSING -> " · 未下载"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        when {
            status == ModelStatus.READY -> TextButton(onClick = { model.deleteModel(spec) }, enabled = state.enabled) { Text("清理") }
            // The offline flavor carries this model inside the APK and restores it on first use.
            app.mathslice.mobile.BuildConfig.BUNDLED_MODELS && spec.tier == app.mathslice.mobile.data.model.ModelSpec.Tier.SMALL ->
                TextButton(onClick = { model.restoreBundledModel(spec) }, enabled = state.enabled) { Text("从安装包恢复") }
            else -> TextButton(onClick = { model.downloadModel(spec) }, enabled = state.enabled) { Text("下载") }
        }
    }
}

@Composable
private fun SettingsSheet(model: EditorViewModel, state: EditorUiState, host: EditorHost, close: () -> Unit, openSheet: (Sheet) -> Unit) {
    var defaultRows by remember(state.preferences.defaultRows) { mutableFloatStateOf(state.preferences.defaultRows.toFloat()) }
    Text("新图片默认横线：${defaultRows.toInt()} 条", style = MaterialTheme.typography.titleSmall)
    Slider(
        value = defaultRows, onValueChange = { defaultRows = it },
        onValueChangeFinished = { model.savePreferences(state.preferences.copy(defaultRows = defaultRows.toInt())) },
        valueRange = 0f..16f, steps = 15, modifier = Modifier.semantics { contentDescription = "默认横线数量" }
    )
    HorizontalDivider(Modifier.padding(vertical = 12.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("导入后删除相册原图")
            Text("只影响从相册选择的图片；分享导入的文件始终保留", style = MaterialTheme.typography.bodySmall)
        }
        Switch(
            checked = state.preferences.deleteSource,
            onCheckedChange = { model.savePreferences(state.preferences.copy(deleteSource = it, deleteSourceAsked = true)) }
        )
    }
    HorizontalDivider(Modifier.padding(vertical = 12.dp))
    Action("离线模型设置", state.enabled) { openSheet(Sheet.MODELS) }
    Action("导出全部项目备份", state.enabled) { host.exportBackup() }
    Action("恢复项目备份", state.enabled) { host.restoreBackup() }
    Text("备份包含原图、切线、框选和回收站。卸载会删除本机数据，请将备份保存到其他位置。", style = MaterialTheme.typography.bodySmall)
    VersionLabel()
}

@Composable
private fun Action(label: String, enabled: Boolean = true, action: () -> Unit) {
    TextButton(onClick = action, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(label, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
    }
}

