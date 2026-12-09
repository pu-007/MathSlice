# MathSlice 项目审查与执行报告

审查基线为 `c7ea7bd`。重点是单栏手写作业从导入、自动分题、人工修正到相册和备份的完整路径。以下定位使用基线方法名，便于核对提交前后的差异。

| 优先级 | 用户能观察到的问题 | 代码依据 | 验收条件 |
|---|---|---|---|
| P0 | 队列中一页有切片写入失败，仍可能弹出删除该页原图的系统请求。失败页也被移入回收站 | `EditorViewModel.exportQueue` 将保存过记录的页都放入 `done`，随后用识别前的页面对象归档整个队列，覆盖导出记录 | 仅同版本全部保留区域发布成功且记录落盘的页可申请删除。失败页可重试 |
| P0 | 从文档提供方选择的图片可能关联到另一张同名同大小的相册照片 | `IntakeInspector.findInMediaStore` 以文件名和字节数推断身份，结果用于系统回收和删除 | 只有系统能证明来源的 URI 才可参与删除，包括已有项目 |
| P1 | 非方图旋转后撤销，预览和页面尺寸不一致，导出尺寸校验失败。旋转 90° 的项目备份在新安装上恢复失败 | `jumpHistory` 只替换 `Edit`。`ProjectStore.writePreview` 用未旋转尺寸校验旋转后的页面 | 对矩形页完成旋转、撤销、重做、备份恢复，检查实际导出像素 |
| P1 | 已忽略的区域在自动分题后重新被导出，批量识别取消或后续撤销可能丢失人工修改 | `applyAutoRows` 和 `detectQueue` 丢掉 `withSuggestedRows` 重算的忽略集合。批次结束时才发布整份旧 `Edit` 快照 | 继承完全覆盖的忽略区域，撤销遵循实际修改次序，取消保留已完成页的撤销入口 |
| P1 | 取消处理后可能一直显示忙碌，也可能收不到处理期间分享的图片 | `task` 和 `startImport` 的 `finally` 在已取消协程中调用可挂起的 `modelStates`。只有正常导入才排空等候队列 | 取消后可继续编辑，等待中的分享均处理一次 |
| P1 | 从回收站重新导入同一页后，界面内同一 ID 同时存在两份，后续恢复可能出现重复缩略图 | Store 原位更新，`startImport` 总是追加 `result.pages` | 内存和重启后的清单都只有一个 ID |
| P1 | 局部彩色批注或旧项目可能导出为灰色 | `detectGrayscale` 只检查缩小预览的抽样行，`PngEncoder.formatFor(null, false)` 选择灰度 | PNG 与解码原图逐像素一致，包含透明度、局部彩色笔迹及无灰度字段的旧项目 |
| P1 | 大批图片堆积于内存，图片临时文件留在缓存 | `IntakeStager` 保留全部 `ByteArray`，页数限制在全部暂存之后才检查 | 流式读写并限制页数、字节数，取消和失败清理临时文件 |
| P2 | 用户难以发现全队列导出和自动识别，提示中提到的失败重试入口不存在 | `EditorBottomBar.ExportButton` 手写指针处理，`EditorSheets` 没有导出记录面板 | 显式区分页和队列，读屏可操作，失败可从编辑页重试 |

## 分阶段执行

1. **先保护数据。** 统一单页和批量的导出记录、归档及删除条件，取消模糊来源匹配。测试混合成功/失败、全忽略、重复导出和重新加载。
2. **恢复编辑一致性。** 对齐旋转、撤销和恢复坐标，修复忽略区域、重复 ID 与取消状态。针对每个问题提交回归检查。
3. **优化导入与分题。** 将暂存移至磁盘，减少重复工作。让题号候选在同一条管线完成裁边过滤、顺序判断和去重，在题间安全区内优化切点。密集题页保留 32 线能力。
4. **验证交互和发布。** 用同一份标注检查四页的全部 11 个边界。增加单题长推导、图形跨行、浅色铅笔、窄裁边等验证集，分别统计漏切、误切、穿字与人工调整次数。配对测量导入、识别和导出，记录设备、模型、分辨率、预热和样本数。检查窄屏、大字体与读屏操作。

四页回归适合发现已知样例退化，无法估计真实学生作业的总体准确率。`docs/evidence/native-row-proposal.json` 中的 `1.webp` 等属于旧样本，不能用作当前四页的结果。

## 实现示例

导入先把来源流复制到有大小上限的临时文件；处理中断或解析失败时清理暂存文件，提交阶段无论成功与否都会删除每页临时图：

```kotlin
val staged = stager.stage(source, cacheDir, remainingPages)
try {
    stager.commit(staged, defaultRows, progress = ::showProgress)
} finally {
    staged.pages.forEach { it.file.delete() }
}
```

自动分行以裁边后的检测框和有序题号生成建议；应用后沿用建议的 `Edit`，使继承的忽略区域和切线属于同一份状态：

```kotlin
val proposal = RowProposer.propose(boxes, orderedAnchors, crop)
val edit = Geometry.withSuggestedRows(current.edit, proposal.rows, merge = false,
    current.width, current.height)
if (edit.rows.isNotEmpty()) save(current.copy(edit = edit))
```

单页和队列导出共用完整性条件：只在每个保留区域都有成功的、已持久化的导出记录时归档。系统原图操作仍走 MediaStore 授权回调。

## 变更与实测

以 `c7ea7bd` 为基线，按仓库内 Kotlin/Java 行数统计（包含测试）：

| 指标 | 基线 | 当前 | 变化 |
| --- | ---: | ---: | ---: |
| 生产代码行 | 5,555 | 5,526 | −29（−0.5%） |
| JVM 与设备测试行 | 1,852 | 1,884 | +32（+1.7%） |
| Markdown 文档行 | 605 | 676 | +71（+11.7%） |

这些数字是纯行数统计，不代表复杂度或维护成本；生产代码净减少主要来自移除重复导入路径，测试增加用于保护数据完整性和交互回归。文档新增了本报告和必要的操作说明，没有宣称文档体积下降。

设备性能对比使用同一 API 37 x86_64 模拟器、相同输入 JPEG、每种尺寸各 3 次取中位数，完成条件为 4 张 PNG 成功发布：

| 输入 | `c7ea7bd` 导出耗时 | 当前导出耗时 | 变化 |
| --- | ---: | ---: | ---: |
| 2000×3000 | 0.373 s | 0.308 s | −17.4% |
| 4000×6000 | 0.847 s | 0.808 s | −4.6% |

以上是 native 导出计时。完整 UI 计时还覆盖 Compose 点击和界面完成，2000×3000 为 0.919 s，4000×6000 为 1.424 s（各三次中位数），见 `docs/evidence/native-ui-performance.json`。native 数值见 `docs/evidence/native-performance.json`。导入暂存/预览编码另以相同夹具进行了三次测量，中位数为 2000 宽 1.197 s、4000 宽 1.049 s，见 `docs/evidence/import-performance.json`；由于未取得旧版本同口径导入基线，不据此声称导入提速。

本轮设备完整回归在独立的 `emulator-5584`（API 37 x86_64）上 **42 项通过、0 失败**，含四页标注边界验证。JVM 单测、debug APK / instrumentation APK 构建和 Android lint 均通过；lint 为 0 error、18 warnings。尚未进行实体手机、TalkBack 完整验收；行建议准确率仍只由四张人工标注页面验证。代码及文档提交已在本地 `main`，尚未推送。
