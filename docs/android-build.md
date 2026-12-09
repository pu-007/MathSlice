# Android 构建与调试

需要 `just`、JDK 21、Android SDK 37 和仓库内 Gradle Wrapper。通过 `JAVA_HOME` 指定 JDK，通过 `ANDROID_HOME` 或 `android/local.properties` 指定 SDK。首次构建可能下载 Gradle 依赖。

在仓库根目录执行 `just` 查看命令。

| 命令 | 用途 |
| --- | --- |
| `just build` | 构建可安装的 download 调试 APK，模型在应用内按需下载 |
| `just bundled` | 校验并暂存默认模型，构建可离线安装的调试 APK |
| `just release` | 构建经过优化的未签名 download release APK |
| `just bundled-release` | 构建经过优化的未签名内置模型 release APK |
| `just install` / `just install-bundled` | 构建并安装对应调试 APK |
| `just run` / `just dev` | 启动应用 / 构建、安装并启动 |
| `just test` / `just lint` | JVM 单元测试 / Android lint |
| `just android-test` | 运行已连接设备上的 Android 测试 |
| `just android-test app.mathslice.mobile.RowProposalQualityTest` | 运行指定设备测试类 |
| `just logs` | 查看当前应用进程日志 |
| `just clean` | 清理 Gradle 构建输出 |

构建命令会将 APK 复制到 `releases/`，文件名包含变体、构建类型和 ABI。Release 构建没有配置发行签名，不能直接安装或发布。

默认 ABI 为 `arm64-v8a`。构建和安装到 x86_64 模拟器时使用 `MATHSLICE_ABI=x86_64 just dev`。多个 adb 设备连接时可设置 `ANDROID_SERIAL`。需要指定 adb 可设置 `ADB` 环境变量。

`just models` 调用 `tests/fetch_models.py` 下载并校验默认模型，再复制到 bundled assets。模型文件不纳入版本控制。真实样例质量测试要求默认模型已存在于应用的模型目录，测试数据包括 `examples/` 和 `tests/fixtures/`。

测试报告位于 `android/app/build/reports/`。`tests/native_validation.py` 和 `tests/native_smoke.py` 提供额外的设备验证流程。
