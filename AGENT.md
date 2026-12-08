# MathSlice 工程约定

- 主应用 `android/`：纯 Kotlin + Compose，Android 12+。`legacy/v0.1/` 不参与构建、不被引用。
- 分层固定 `core → data → feature → ui`。`core` 是纯 Kotlin（可 JVM 单测），UI 不得直接访问存储或导出器。
- 版本顺序只在 `docs/roadmap.md`；实际验证只写 `docs/test-report.md`，不把规划写成完成。
- 一件事：把已扫描的一页作业切成题目图片。不做扫描、透视矫正、解题、整页 OCR 或图片上传。
- 默认 3 条横线、0 条竖线；切线与框选独立保存；点按忽略、长按单题导出、批量保留区域。
- 坐标归一化到方向校正后的原图，像素边界统一 round。导出一次解码原图、逐行编码，不分配区域位图。
- 只有 MediaStore 发布成功才算已保存。失败清理 pending；回收/恢复保留完整编辑；自动回收默认关闭。
- OCR 同时用题间空白与序号锚点；识别只读行首窄带，修复 `(`↔`C` 等混淆，不保存识别文本、不上传。
- 模型默认 small，tiny 供低端机，medium 由用户显式下载；revision 与 SHA-256 固定，续传不跳过校验。
- 改动后跑几何/解析单测、Lint、构建与原生设备测试。模拟器结果不代表真机，不声称未测量的倍数。
- 用 Gradle Wrapper 与 JDK 21；不改全局 JDK/镜像配置；未经要求不启动子 agent、不推送远程。
