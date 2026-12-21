# MathSlice 工程约定

- Android 原生 Kotlin/Compose，最低 API 31。主要场景是离线处理单栏手写作业，按独立解答的小题切分。
- 用户图片与识别在本机处理。模型可以按需下载，模型版本和 SHA-256 必须校验。
- 原图保持只读，编辑坐标以方向校正后的页面归一化保存。预览和导出使用相同的旋转与裁剪语义。
- 自动切分只是可编辑的建议。直接应用时保留撤销入口，零结果不覆盖原切线。不要声称检测框覆盖了所有手写内容。
- 原文件清理必须由用户明确选择。只提供已经完整导入的来源，系统要求时通过授权界面操作，失败不影响应用副本。
- 存储、备份、导入和导出变更须保持现有数据兼容，验证失败与恢复路径。
- 测试真实样例时区分模型管线运行成功与切分质量。质量结论应依据标注边界和实测设备，不用合成数据代替真实结果。
- 使用根目录 `justfile` 执行构建、安装和测试，`just` 列出命令。优先用 `just emu-run` 验收模拟器。历史文档或测试报告按其记录时间理解，不覆盖代码现状。
- 版本号只改 `android/app/version.properties`，不要在 Gradle、文档或包名里另写一份。发布构建产物统一进 `releases/`。
- 不为已删除的 WebView 版本保留源码、迁移脚本或文档归档；当前只维护原生代码。

## 本机 Android 开发与验收

- 本机 Zsh 使用 JDK 21（`/usr/lib/jvm/java-21-openjdk`），`ANDROID_HOME` 和 `ANDROID_SDK_ROOT` 均为 `/opt/android-sdk`。旧会话先 `exec zsh`。从根目录运行 `just doctor` 检查 JDK、SDK、ADB、KVM 与 AVD，非交互环境可用 `zsh -ic 'just doctor'`。使用 `android/gradlew`，如有 `android/local.properties` 需与环境一致，不提交本机路径，不用 sudo 构建。
- 编译和目标 API 37。复用 `MathSlice_API37`（Pixel 5，API 37 Google APIs x86_64），应用 `app.mathslice.mobile`。`just emulator` 无窗口冷启动或复用已有实例，首次启动需要窗口时用 `EMU_WINDOW=1 just emulator`。不读写快速启动快照，保留应用数据和已下载模型。
- `just emu-build` 仅构建 x86_64 download Debug；`just emu-install` 启动并覆盖安装；`just emu-run` 还会打开应用。三者自动指定 ABI，不清理 `releases/`。普通 `just build` 是 download Debug，`just release` 才是优化版。发布与真机默认 ARM64，不要全局设置 `MATHSLICE_ABI`。
- `just screenshot` 输出 PNG 路径，`just logs` 跟踪主进程，应用重启后重新执行。日志和截图在 `${XDG_CACHE_HOME:-~/.cache}/android-qa/MathSlice_API37/`。用授权样例验收，不提交原图、截图、模型或调试日志。收尾只用 `just emulator-stop` 关闭自己启动的实例。
- 模拟器命令忽略 `ANDROID_SERIAL`，按 AVD 名匹配。真机用 `adb devices -l` 核对后执行 `ANDROID_SERIAL=<序列号> just dev` 或 `just device-logs`。手动操作模拟器先用 `adb -s <序列号> emu avd name` 核对，不固定端口。不要创建临时 AVD、清库、卸载或删除 `~/.android/debug.keystore` 和 ADB 授权。
- 按范围运行 `just test`、`just lint`。设备测试只在目标模拟器连接时运行 `MATHSLICE_ABI=x86_64 just android-test`。内置模型验收见 [构建说明](docs/android-build.md)，记录变体、设备、模型与实际样例，区分启动成功和切分质量达标。
