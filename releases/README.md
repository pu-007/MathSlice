# 本地测试交付

| 安装包 | 内容 |
| --- | --- |
| [MathSlice-v0.5.1-download-release.apk](MathSlice-v0.5.1-download-release.apk) | **推荐**。模型按需下载，装包约 8.5 MiB |
| [MathSlice-v0.5.1-bundled-release.apk](MathSlice-v0.5.1-bundled-release.apk) | 离线版，内含 small 检测 + small 识别模型，装包约 33.4 MiB |
| [MathSlice-v0.5.0-debug.apk](MathSlice-v0.5.0-debug.apk) | 上一版本，保留用于回溯 |
| [MathSlice-v0.4.0-debug.apk](MathSlice-v0.4.0-debug.apk) | 序号锚点与双档模型版本 |
| [MathSlice-v0.3.0-debug.apk](MathSlice-v0.3.0-debug.apk) | 首个纯原生 Kotlin/Compose 版本 |
| [MathSlice-v0.1.0-debug.apk](MathSlice-v0.1.0-debug.apk) | 历史 WebView 基础版，用于升级前迁移 |

两个 v0.5.1 包都是 R8 优化的 release 构建，用 Android 开发签名，仅供侧载测试；可覆盖同签名的旧版。

## v0.5.1 修了什么

- **release 包原本完全不可用**：`onnxruntime-mobile:1.18.0` 读不了 `.onnx` 模型，R8 又把
  `ai.onnxruntime` 改名导致首次推理 `SIGABRT`。两处都已修复，并在签名 release 包上实测自动横线可用。
- **自动横线重写**：题块分割 + 序号投票 + 题数先验 + 框边吸附，真实样例给出 2–7 题、4–6 条线，
  不再出现「4 题只给 1 条线」或切进文字。
- **一键恢复 + 双击删线**：识别结果直接替换横线，底栏可一键还原；画布上双击横线即删除。
- **导入/回收修复**：相册导入保留 MediaStore URI；删除按 id 重读清单；页面原图缺失不再导致整个项目读不出来；
  回收站里的同图重导入直接恢复原页面；回收最后一页会回到主界面并可继续导入。

## 体积说明

默认 `download` 包从 v0.5.0 的 3.8 MiB 增至 8.5 MiB，原因是改用完整 ONNX Runtime
（`onnxruntime-android:1.20.0`，arm64 `.so` 约 17.5 MB，压缩后约 7 MB）。这是让功能可用的必要代价，
取舍见 [APK 体积](../docs/apk-size.md)。

最低 Android 12，覆盖 arm64-v8a 与 x86_64。

**升级前先备份旧版数据**，详见 [迁移说明](../docs/migration.md)。原生版保留旧 WebView 目录但不直接读取
IndexedDB，需通过标准备份恢复。

校验：`cd releases && sha256sum -c SHA256SUMS`。

[构建方法](../docs/android-build.md) · [实际测试](../docs/test-report.md) · [导入与 PDF](../docs/import.md) ·
[已知限制](../docs/known-issues.md) · [机器证据](../docs/evidence/README.md)。
