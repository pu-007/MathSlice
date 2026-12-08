# MathSlice

**v0.4.0 · 原生 Kotlin + Jetpack Compose · Android 12+**

把扫描好的数学作业逐题保存到相册。图片、编辑记录和 OCR 推理都留在本机，无账号、无上传。

## 使用

1. 导入 JPEG、PNG 或静态 WebP，可多选。默认 3 条横线、0 条竖线。
2. **切线模式**：拖线调整，工具中手动加列、快速裁边、复制上一张，或使用自动横线建议。
3. **框选模式**：点“画新框”拖出矩形，拖框移动，拖角调整。两模式分别保存，支持撤销与重做。
4. 点按区域忽略/恢复，长按约 550ms 后松开导出单题；“导出本页”保存全部保留区域。
5. PNG 使用原图像素，保存到 `Pictures/MathSlice`。失败区域可从“区域与导出记录”重试。

常用动作在底部，触控目标至少 48dp；支持双指缩放/平移、逐像素调线、深色模式与低高度横屏单排工具栏。

**自动横线**同时看题间空白与行首序号：`1.`、`(1)`、`①`、`【2】`、`第三题`、`1.(1)` 等，也修复 `5.C1)` 这类把 `(` 读成 `C` 的 OCR 混淆。默认下载 **PP-OCRv6 small** 检测 + 识别模型（约 30 MiB），设置里可换 tiny（更快）或 medium（更准、更热），也提供官方仓库链接。只建议横线，不识别整页文字、不上传、不解题。

## 数据与升级

原图复制到应用私有目录；编辑记录原子写入，预览与缩略图单独存放。回收站保留全部编辑，删除应用副本不删除已导出图片。系统来源回收需要单独授权，自动回收默认关闭。

设置中可导出/恢复 `.mathslice` 备份，包含原图、模式、导出记录与回收站。卸载会清除私有数据，请另存备份。从旧 WebView 版升级前请读 [迁移说明](docs/migration.md)。

## 构建与验证

需要 JDK 21、Android SDK 37，使用仓库内 Gradle Wrapper；不需要 Node.js 或 Capacitor。

```sh
cd android
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ANDROID_HOME=/opt/android-sdk \
  ./gradlew --init-script mirrors.init.gradle assembleDebug testDebugUnitTest lintDebug --no-daemon --console=plain
```

```text
android/app/src/main/java/app/mathslice/mobile/
  core/    纯 Kotlin 几何、序号解析、锚点规划
  data/    原子清单、原图存储、备份、模型仓库
  feature/ 用例与 ViewModel
  media/   逐行 PNG 与 MediaStore 发布
  ocr/     检测 + 窄带识别
  ui/      Compose 界面与会话状态
tests/     基准输入与旧数据迁移工具
docs/      设计、测试、限制与路线图
```

## 文档

- [版本规划](docs/roadmap.md) · [版本变化](docs/changelog.md)
- [实际测试与性能](docs/test-report.md) · [已知限制](docs/known-issues.md)
- [架构](docs/architecture.md) · [交互](docs/ux-spec.md) · [OCR](docs/ocr.md)
- [升级迁移](docs/migration.md) · [构建](docs/android-build.md) · [工程约定](AGENT.md)

200 倍是优化目标，是否达到以相同输入与设备的完整任务测量为准。测试报告区分模拟器、真机与未验证范围。
