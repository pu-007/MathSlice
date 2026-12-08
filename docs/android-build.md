# Android 构建、安装和网络排错

最低 Android 12（API 31），包名 `app.mathslice.mobile`，目标/编译 SDK 37。用户选择 Android 12+ 后，不再维护旧版兼容分支。项目采用 Capacitor 9.1.1、Kotlin 原生插件和 MediaStore，不需要 Android Studio 才能使用命令行构建。

## 当前实测工具链

| 项目 | 版本 / 路径 |
| --- | --- |
| Node / npm | 26.14.0 / 12.2.3 |
| JDK | 21.0.13.1，`/usr/lib/jvm/java-21-openjdk` |
| Capacitor core / cli / android | 9.1.1 |
| Android Gradle Plugin | 9.4.1，自带 Kotlin 支持，无需重复应用 Kotlin 插件 |
| Gradle Wrapper | 9.8.2，项目自带 `android/gradlew` |
| SDK 根目录 | `/opt/android-sdk` |
| SDK Platform | Android 37.0 revision 2 |
| Build Tools | 36.0.0（AGP 实际需要）和 37.0.0 |
| Platform Tools | 37.0.3 |
| Emulator | 37.3.10，KVM 已验证可用 |

不要切换系统默认 JDK。构建时显式指定 JDK 21。

## Arch / WSL 安装

按照用户偏好，能用 yay 的工具优先用 yay：

```sh
yay -S --needed android-sdk-cmdline-tools-latest android-sdk-platform-tools android-sdk-build-tools
# 仅需要本地模拟器测试时
yay -S --needed android-emulator
```

新终端会读取 `/etc/profile.d/` 中的工具路径；当前终端也可使用完整路径。最新版工具已把 sdkmanager 委托给 Android CLI：

```sh
sudo env JAVA_HOME=/usr/lib/jvm/java-21-openjdk \
  /opt/android-sdk/cmdline-tools/latest/bin/android --no-metrics --sdk=/opt/android-sdk \
  sdk install 'platforms;android-37.0'
sudo env JAVA_HOME=/usr/lib/jvm/java-21-openjdk \
  /opt/android-sdk/cmdline-tools/latest/bin/android --no-metrics --sdk=/opt/android-sdk \
  sdk install 'build-tools;36.0.0'
```

`/opt/android-sdk` 由包管理器/root 管理。补充 SDK 组件时用 sudo；Gradle 构建使用普通用户。不要为了构建把整个 SDK 目录改成任意用户可写。

SDK 许可证按工具实际提示处理。项目内 `android/local.properties` 是本机配置（已忽略）：

```properties
sdk.dir=/opt/android-sdk
```

## 构建 APK

在项目根目录安装依赖并同步前端：

```sh
npm ci --fetch-retries=5 --fetch-timeout=60000
npm run android:sync
```

在 `android/` 目录运行：

```sh
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ANDROID_HOME=/opt/android-sdk \
  ./gradlew assembleDebug --no-daemon --console=plain
```

当前出口 IP 访问 Maven Central 遇到 403，项目提供可选国内镜像配置，不修改用户全局 Gradle：

```sh
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ANDROID_HOME=/opt/android-sdk \
  ./gradlew --init-script mirrors.init.gradle assembleDebug --no-daemon --console=plain
```

镜像按顺序尝试阿里云 Google、阿里云 Public、华为云 Maven；官方仓库保留作后备。若某镜像超时可以重跑同一命令，已校验缓存会复用。Gradle 自身下载地址在 `gradle/wrapper/gradle-wrapper.properties`。不要把 HTML 错误页当作 ZIP，不跳过文件完整性校验。

标准产物位置：`android/app/build/outputs/apk/debug/app-debug.apk`。实际成功与 APK 安装测试结果见 `test-report.md`；Debug APK 使用开发签名，仅用于本地安装验收。

```sh
/opt/android-sdk/platform-tools/adb devices -l
/opt/android-sdk/platform-tools/adb install -r android/app/build/outputs/apk/debug/app-debug.apk
/opt/android-sdk/platform-tools/adb shell am start -n app.mathslice.mobile/.MainActivity
```

实体手机需要启用开发者选项与 USB/无线调试，并在手机确认连接授权。WSL 的 USB 连接需要 Windows USB 转接；也可使用系统支持的无线 adb。模拟器验证不能替代实体手机的触感、相册厂商差异和低内存性能。

## 原生相册和回收

PNG 分为每块 192 KiB 跨桥传输，先写应用缓存，再以流写入 MediaStore；不使用整图巨大 Base64。设置 MIME、唯一文件名、`RELATIVE_PATH=Pictures/MathSlice`、`IS_PENDING=1`。写入完成后发布，返回 content URI，才提示保存成功。异常清理未完成项，重启会清理上次遗留 pending 和缓存任务。

批量逐张原生保存，无 ZIP、不触发 WebView 下载。一个区域失败仍继续后面的任务，记录结果供重试。

通过原生系统选图保留来源 URI，并尝试映射 MediaStore URI。单纯导出本应用创建的图片不需要相册读取或管理权限。只有用户进入设置授权媒体管理时，申请相应图片读取权限（API 33+ 为 READ_MEDIA_IMAGES；API 31–32 为 READ_EXTERNAL_STORAGE）并打开 MANAGE_MEDIA 特殊授权页。

MANAGE_MEDIA 获准后，系统回收使用 `MediaStore.createTrashRequest`，避免逐张确认。不请求 MANAGE_EXTERNAL_STORAGE。未授权、厂商拒绝、云端/文档来源没有 MediaStore 映射时，来源保留，使用应用内回收。不要把“已回收应用副本”伪报为“已回收系统来源”。

“全部保存后自动回收来源原图”默认关闭，仅在所有当前保留区域真实保存成功后触发。应用回收站仍保留可恢复副本和编辑状态；系统回收站可能按系统规则自动清理。恢复应用项目时尝试还原已系统回收的来源，失败会明确提示。

## 已处理的依赖问题

Capacitor CLI 间接依赖的 tar 7 有已公布漏洞。项目 `overrides` 固定 tar 8.1.5，重新安装和 Capacitor 命令须在此版本下验证。该依赖只用于开发工具，最终产品不包含 tar。实际 `npm audit` 结果记入测试报告。
