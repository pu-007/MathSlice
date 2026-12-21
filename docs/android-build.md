# Android 构建与调试

需要 `just`、JDK 21、Android SDK 37 和仓库内 Gradle Wrapper。通过 `JAVA_HOME` 指定 JDK，通过 `ANDROID_HOME` 或 `android/local.properties` 指定 SDK。首次构建可能下载 Gradle 依赖。

在仓库根目录执行 `just` 查看命令。

| 命令 | 用途 |
| --- | --- |
| `just build` | 构建可安装的 download 调试 APK，模型在应用内按需下载 |
| `just bundled` | 校验并暂存默认模型，构建可离线安装的调试 APK |
| `just release` | 构建优化并用本地调试密钥签名的 download release APK |
| `just bundled-release` | 构建优化并签名的内置模型 release APK |
| `just install` / `just install-bundled` | 构建并安装对应调试 APK |
| `just run` / `just dev` | 启动应用 / 构建、安装并启动 |
| `just test` / `just lint` | JVM 单元测试 / Android lint |
| `just android-test` | 运行已连接设备上的 Android 测试 |
| `just android-test app.mathslice.mobile.RowProposalQualityTest` | 运行指定设备测试类 |
| `just doctor` / `just emulator` | 检查本机工具和 AVD / 启动或复用 MathSlice_API37 |
| `just emu-build` / `just emu-install` / `just emu-run` | 构建 x86_64 download Debug / 覆盖安装 / 安装后启动 |
| `just screenshot` / `just logs` / `just emulator-stop` | 按 AVD 名定位模拟器，分别截图、查看进程日志或关机 |
| `just device-logs` | 查看 ADB 所选设备上的应用进程日志 |
| `just clean` | 删除 Gradle 构建目录、`android/.gradle`、`android/captures`,并调用 `just prune` |
| `just prune` | 只删除 `releases/` 中不属于当前版本的 APK |

版本号只有一个来源：`android/app/version.properties`（`versionName` 与 `versionCode`），Gradle 和 `justfile` 都从这里读取。构建命令把 APK 复制到 `releases/`，命名形如 `MathSlice-0.7.2-download-release-arm64-v8a.apk`，并先删除同变体同版本的旧文件。

Release 构建使用本机 `~/.android/debug.keystore` 签名，可以直接侧载并覆盖同签名的 debug 安装；这不是商店发行签名，正式发布前需要替换 `signingConfig` 并保护好密钥。

默认 ABI 为 `arm64-v8a`。本机模拟器首选 `just emu-run`，自动选择 x86_64 和 `MathSlice_API37`，忽略 `ANDROID_SERIAL`。需要窗口时先用 `EMU_WINDOW=1 just emulator`。普通设备命令通过 `ANDROID_SERIAL` 选择设备，`ADB` 指定 adb 可执行文件。例如内置模型模拟器验收使用 `ANDROID_SERIAL=<已核对的序列号> MATHSLICE_ABI=x86_64 just install-bundled`。

`just models` 调用 `tests/fetch_models.py` 下载并校验默认模型，再复制到 bundled assets。模型文件不纳入版本控制。真实样例质量测试要求默认模型已存在于应用的模型目录，测试数据包括 `examples/` 和 `tests/fixtures/`。

测试报告位于 `android/app/build/reports/`。`tests/native_validation.py` 和 `tests/native_smoke.py` 提供额外的设备验证流程。
