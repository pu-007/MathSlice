# 本地测试交付

| 安装包 | 内容 |
| --- | --- |
| [MathSlice-v0.5.0-debug.apk](MathSlice-v0.5.0-debug.apk) | 当前版本：分享/PDF 导入、90° 旋转、序号锚点自动横线、多框、原生 PNG、备份恢复 |
| [MathSlice-v0.4.0-debug.apk](MathSlice-v0.4.0-debug.apk) | 序号锚点与双档模型版本，保留用于回溯 |
| [MathSlice-v0.3.0-debug.apk](MathSlice-v0.3.0-debug.apk) | 首个纯原生 Kotlin/Compose 版本 |
| [MathSlice-v0.1.0-debug.apk](MathSlice-v0.1.0-debug.apk) | 历史 WebView 基础版，用于升级前迁移 |

v0.5.0 最低 Android 12，覆盖 arm64-v8a 与 x86_64，包体 63,367,462 字节（约 60.43 MiB）。模型按需下载（默认 small 合计约 30 MiB），不随包分发。使用 Android 开发签名，仅供侧载测试；可覆盖同签名的旧版。

**升级前先备份旧版数据**，详见 [迁移说明](../docs/migration.md)。原生版保留旧 WebView 目录但不直接读取 IndexedDB，需通过标准备份恢复。

校验：`cd releases && sha256sum -c SHA256SUMS`。v0.5.0 SHA-256：`ec4b92fa76a78e41a9aae13b1e7031e9e849604601cbf504fe7981fa6d95d90e`。

[构建方法](../docs/android-build.md) · [实际测试](../docs/test-report.md) · [导入与 PDF](../docs/import.md) · [已知限制](../docs/known-issues.md) · [机器证据](../docs/evidence/README.md)。已构建 R8 优化的 unsigned release，未配置发行证书，因此本目录交付实际安装验证过的 debug 包。
