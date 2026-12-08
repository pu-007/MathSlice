# v0.5.1 验证证据

2026-12-09 本地 API 37 模拟器实际输出；不代表真实手机表现。口径与未测范围见 [测试报告](../test-report.md)。

| 文件 | 内容 |
| --- | --- |
| [release.json](release.json) | 已安装验证的 APK 版本、大小、哈希、ABI、打包资产与单测结果 |
| [native-performance.json](native-performance.json) | 原生导出函数三次样本、中位数、固定输入哈希与五张真实 WebP |
| [native-ui-performance.json](native-ui-performance.json) | Compose 按钮到记录持久化及界面完成的三次样本 |
| [native-comparison.json](native-comparison.json) | 局部与完整操作分开计算的观测倍数 |
| [native-ocr.json](native-ocr.json) | small 检测 + small 识别在五页的框数、锚点、建议横线与识别样例 |
| [native-row-proposal.json](native-row-proposal.json) | v0.5.1 自动横线提案：题数、横线、置信度（真实五页） |
| [native-model-download.json](native-model-download.json) | Android HTTP Range 续传、最终大小与官方哈希、缓存复用 |
| [native-png-pixels.json](native-png-pixels.json) | GRAY/RGB/RGBA 共 69,741 个像素逐点一致 |
| [native-exif.json](native-exif.json) | EXIF 方向 1–8 的校正尺寸 |
| [native-migration.json](native-migration.json) | 恢复旧版项目、保留现有数据、去重结果 |
| [native-pdf-pages.json](native-pdf-pages.json) | 系统 PdfRenderer 拆出的页数与页面尺寸 |
| [native-pdf-intake.json](native-pdf-intake.json) | 真实 content:// 导入 3 页 PDF 后的项目命名与尺寸 |

模型目录（tiny/small/medium）的 revision、字节数与 SHA-256 见 [OCR 文档](../ocr.md)，链接已在构建时逐一校验。原始屏幕截图保存在本地 `artifacts/`；固定 JPEG 基准输入位于 `tests/fixtures/`，不混用不同图片比较倍数。重新运行方法见 [构建说明](../android-build.md)。
