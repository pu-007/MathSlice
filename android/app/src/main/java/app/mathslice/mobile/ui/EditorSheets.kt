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
                Sheet.TOOLS -> ToolsSheet(model, state, session, close, openSheet)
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
private fun ToolsSheet(model: EditorViewModel, state: EditorUiState, session: EditorSession, close: () -> Unit, openSheet: (Sheet) -> Unit) {
    val page = state.page ?: return
    var selectedCut by remember { mutableStateOf<String?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        FilterChip(selected = page.edit.mode == EditMode.GRID, onClick = { session.tool = CanvasTool.EDIT; model.setMode(EditMode.GRID) }, enabled = state.enabled, label = { Text("切线模式") })
        FilterChip(selected = page.edit.mode == EditMode.BOXES, onClick = { session.tool = CanvasTool.EDIT; model.setMode(EditMode.BOXES) }, enabled = state.enabled, label = { Text("框选模式") })
    }
    Text("旋转整页", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = { model.rotate(clockwise = false) },
            enabled = state.enabled,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("rotateLeft")
        ) { Text("左转 90°") }
        OutlinedButton(
            onClick = { model.rotate(clockwise = true) },
            enabled = state.enabled,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("rotateRight")
        ) { Text("右转 90°") }
    }
    Text(
        "旋转可撤销，导出时按旋转后的方向裁切；原图文件不变。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    if (page.edit.mode == EditMode.GRID) {
        Action("手动加列", state.enabled) { model.addCut(false) }
        Action("自动横线建议", state.enabled) { close(); model.detectRows() }
        Action("快速裁边", state.enabled) { session.startCrop(page.edit.crop); close() }
        Action("恢复整页边界", state.enabled) { model.applyCrop(Bounds()) }
        Action("复制上一张切线", state.enabled && state.pageIndex > 0) { model.copyPrevious() }
        val cuts = page.edit.rows.map { it to true } + page.edit.cols.map { it to false }
        if (cuts.isNotEmpty()) {
            Text("微调切线（按原图像素）", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 16.dp))
            cuts.forEach { (cut, horizontal) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = selectedCut == cut.id, onClick = { selectedCut = cut.id })
                    Text(
                        "${if (horizontal) "横" else "竖"}线 ${(cut.position * 1000).toInt() / 10f}%",
                        Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium
                    )
                    TextButton(onClick = { model.moveCut(cut.id, horizontal, -1) }, enabled = state.enabled) { Text("−1") }
                    TextButton(onClick = { model.moveCut(cut.id, horizontal, 1) }, enabled = state.enabled) { Text("+1") }
                    TextButton(onClick = { model.deleteCut(cut.id); selectedCut = null }, enabled = state.enabled) { Text("删") }
                }
            }
        }
    } else {
        Action("画新框", state.enabled && page.edit.boxes.size < Geometry.MAX_BOXES) { session.tool = CanvasTool.DRAW_BOX; close() }
        Text("最多 ${Geometry.MAX_BOXES} 个框，可重叠，分别导出。", style = MaterialTheme.typography.bodySmall)
        page.edit.boxes.forEachIndexed { index, box ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("框 ${index + 1}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { model.deleteBox(box.id) }, enabled = state.enabled) { Text("删除") }
            }
        }
    }
    Action("区域与导出记录", state.enabled) { openSheet(Sheet.REGIONS) }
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
    state.trash.sortedByDescending { it.trashedAt }.forEach { item ->
        Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp))
        Text(if (item.sourceTrashed) "来源已进入系统回收站" else "系统来源保留或未关联", style = MaterialTheme.typography.bodySmall)
        Row {
            TextButton(onClick = { close(); model.restore(item) }, enabled = state.enabled) { Text("恢复") }
            TextButton(onClick = { model.delete(item) }, enabled = state.enabled) { Text("删除应用副本") }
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
        when (status) {
            ModelStatus.READY -> TextButton(onClick = { model.deleteModel(spec) }, enabled = state.enabled) { Text("清理") }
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
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("全部保存后回收来源")
            Text("本页所有保留区域成功才触发", style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = state.preferences.autoTrash, onCheckedChange = { model.savePreferences(state.preferences.copy(autoTrash = it)) })
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("导入后询问删除源文件")
            Text("分享或 PDF 导入完成后单独确认；默认关闭", style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = state.preferences.askDeleteSource, onCheckedChange = { model.savePreferences(state.preferences.copy(askDeleteSource = it)) })
    }
    Action("照片与媒体管理授权", state.enabled) { host.manageMedia() }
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

