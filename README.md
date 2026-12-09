# MathSlice

MathSlice 是一个 Android 本地作业切题工具。导入扫描图片或 PDF 后，可以调整切线或手动画框，将题目导出为相册中的 PNG 图片。图片和识别过程保留在设备上，无需账号。

## 适用场景

项目优先面向单栏手写数学作业，以独立解答的小题为切分单位。自动切分仍在改进中，手写题号、公式、纸张横线和页眉页脚可能造成漏切或误切。请在导出前检查并调整切线。多栏或复杂排版可使用手动框选。

## 导入与原文件

- 在应用内多选 JPEG、PNG、WebP、HEIC 或 PDF，或通过其他应用的分享、打开方式导入。
- PDF 使用 Android `PdfRenderer` 渲染，每页进入同一图片队列。单份最多 40 页，一次最多 60 页。
- 原图复制到应用私有目录。成功导入后可选择清理来源文件，支持的 MediaStore 图片会请求系统删除授权。其他来源取决于提供方授予的权限，无法删除时显示原因。
- 拒绝删除或删除失败不会影响已导入的副本。导入失败的来源不会列入删除操作。

## 切分与导出

1. 在切线模式拖动横线和竖线，点按区域切换保留状态。
2. 自动横线使用本地文字检测、行首题号和内容间距生成建议。应用后可一键恢复原切线。结果为空时保留已有切线。
3. 框选模式支持独立矩形，适用于横线无法表达的区域。旋转、裁边与撤销操作保存在编辑记录中。
4. 导出保留区域，或长按单个区域导出。PNG 保存到系统相册的 `Pictures/MathSlice`，使用原图像素。

自动识别需要模型。默认检测和识别模型合计约 30 MB，下载后可离线使用。模型文件固定版本并验证 SHA-256。应用提供下载模型与内置模型两种构建变体。

## 数据与备份

原图、预览、编辑记录和回收站位于应用私有存储。卸载应用会删除这些数据。设置中可以导出或恢复 `.mathslice` 备份，备份格式与升级注意事项见 [备份与升级](docs/migration.md)。

## 构建

需要安装 `just`、JDK 21、Android SDK 37 和仓库中的 Gradle Wrapper。最低 Android 版本为 Android 12（API 31）。

```sh
just                 # 列出命令
just build           # 构建可安装的调试 APK
just dev             # 构建、安装并启动
just test            # JVM 单元测试
just lint            # Android lint
just release         # 构建优化并签名的 release APK

默认构建 `arm64-v8a`，模拟器使用 `MATHSLICE_ABI=x86_64 just dev`。模型内置变体、设备测试和 APK 路径见 [构建说明](docs/android-build.md)。


发布包写入 `releases/`，文件名带版本号，例如 `MathSlice-0.6.0-download-release-arm64-v8a.apk`。版本号只有一个来源：`android/app/version.properties`。

## 项目结构

| 路径 | 职责 |
| --- | --- |
| `android/app/src/main/java/app/mathslice/mobile/core` | 几何、编辑数据、题号解析与切分建议 |
| `data` | 项目文件、导入、PDF 与模型管理 |
| `feature` | 编辑状态与用例协调 |
| `ocr` | 本地 ONNX 检测和识别 |
| `media` | PNG 编码与相册导出 |
| `ui` | Compose 编辑界面 |
| `examples` | 真实输入和历史结果截图 |
| `tests` | 模型准备、测试素材和辅助脚本 |

## 验证与限制

四张示例的题间边界已人工标注，并在模拟器上通过边界数量和位置检查。样本量不足以推断整体准确率，手写或图形仍可能未被检测到。导出前请检查切线。设备性能、系统授权和来源应用行为因设备而异。

项目说明见 [架构](docs/architecture.md)、[导入](docs/import.md)、[OCR](docs/ocr.md)、[已知限制](docs/known-issues.md) 和 [第三方声明](THIRD_PARTY_NOTICES.md)。历史测试报告记录其当时环境，不代表当前版本重新验收。
