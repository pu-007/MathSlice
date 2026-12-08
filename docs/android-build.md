# 原生 Android 构建

## 工具与命令

Android SDK 37 / Build Tools 37、JDK 21、仓库内 Gradle Wrapper 9.8.2。不需要 Node.js、Capacitor 同步或 Web 产物。

```sh
cd android
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ANDROID_HOME=/opt/android-sdk \
  ./gradlew --init-script mirrors.init.gradle assembleDebug testDebugUnitTest lintDebug --no-daemon --console=plain
```

镜像 init script 仅添加工程级 Maven 仓库，不改系统配置。不需要镜像时可省略该参数。首次构建会下载固定版本依赖，不删除 wrapper 或依赖锁定来绕过网络/校验失败。

```sh
/opt/android-sdk/platform-tools/adb install -r android/app/build/outputs/apk/debug/app-debug.apk
/opt/android-sdk/platform-tools/adb shell am start -n app.mathslice.mobile/.MainActivity
```

输出为可侧载调试 APK。release 构建启用 R8，但没有配置用户发行证书；生成的 unsigned release 不等于可商店发布。不要在仓库内保存签名密钥。

默认包含 arm64-v8a 手机和 x86_64 模拟器，JNI 在 APK 内压缩。仅构建 ARM64 可附加 `-PmathsliceAbi=arm64-v8a`，这会改变兼容设备范围。32 位设备当前不在默认 APK 范围内。

## 原生回归

本地模拟器已经运行且 `adb devices` 可见时：

```sh
cd android
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ANDROID_HOME=/opt/android-sdk \
  ./gradlew --init-script mirrors.init.gradle connectedDebugAndroidTest --no-daemon --console=plain
```

`NativePipelineTest` 隔离创建测试项目，验证存储、备份、EXIF、灰度缓存、真实 PNG 输出、五张 WebP 与固定输入的基准。OCR 测试不联网：把校验过的模型按 `${key}.onnx` 放进应用私有目录 `files/native-validation-<key>.onnx`（`det_small`、`rec_small` 等）供测试复制；缺少文件时该用例自动跳过而不是静默下载。续传测试以 `rec_tiny` 为样本。基准输入已固定保存在 `tests/fixtures/`（从旧版实际基准只读提取），哈希见该目录 README，不随机替换后比较倍数。

`ComposeEditorTest` 验证真实 Compose 点击、切线增删、模式切换、触摸画框和撤销/重做；只删除测试创建的项目。机器报告写入应用 `files/native-validation/`，可用 `adb exec-out run-as app.mathslice.mobile cat files/native-validation/performance.json` 导出。测试本地报告在 `android/app/build/reports/`。

仓库根目录还提供安装并收集报告的统一入口：

```sh
MATHSLICE_MODEL=/path/to/verified/inference.onnx python -B tests/native_validation.py
python -B tests/native_smoke.py
```

前者仅针对本地模拟器，验证所传模型的官方哈希，收集原生 JSON 并与旧版同输入基准比较；后者检查强停恢复并保存竖屏、横屏、深色大字号截图，结束恢复模拟器设置。

截图使用 `adb exec-out screencap -p`，原生 UI 不支持旧版 WebView CDP 自动化。历史浏览器脚本放在 `legacy/v0.1/tests/`，不作为原生验收。
