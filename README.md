# MathSlice

**v0.5.0 · 原生 Kotlin + Jetpack Compose · Android 12+**

把一页数学作业切成逐题图片，存进相册。图片、编辑记录与识别都在本机完成，无账号、无上传。

最顺手的用法：用扫描全能王扫完作业，直接 **分享** 到 MathSlice。多页 PDF 会被拆成多张页面，和图片一样进入同一队列，接着切线、导出即可。

## 导入

| 方式 | 说明 |
| --- | --- |
| 应用内导入 | 文件选择器同时接受 JPEG、PNG、WebP、HEIC 与 PDF，可多选 |
| 系统分享 | 在扫描软件或相册里选“分享到 MathSlice”，支持单张或多张 |
| 打开方式 | 文件管理器/下载通知里用 MathSlice 打开图片或 PDF |

- **PDF 会自动拆页**：每页渲染成一张纵向图片（长边 2200px、白底、JPEG），一页一个项目，文件名是 `原名-页码.jpg`。
- 单份 PDF 最多 40 页，一次导入最多 60 页；超过会直接说明并拒绝，不会导入一半。
- 相同内容按 SHA-256 去重，重复分享不会产生重复项目。
- 所有页面先渲染完成再写入项目清单，失败或取消不会留下半个文档。
- 导入完成后**单独询问是否删除源文件**，默认关闭；只有真正拿到写权限的来源才会出现在“可删除”里，其余会说明原因。删除失败不影响已导入页面。

## 编辑

常用动作在屏幕底部，触控目标至少 48dp。

1. **切线模式**：拖线调整，工具面板可手动加列、逐像素微调、复制上一张。默认 3 条横线、0 条竖线。
2. **框选模式**：点“画新框”拖出矩形，拖框移动，拖角缩放。两个模式各自保存，互不覆盖。
3. **旋转**：工具面板里“左转 90° / 右转 90°”。旋转是编辑的一部分，可撤销，切线随之换轴，**导出会按旋转后的方向裁切**，原图文件不变。
4. **快速裁边**：拖出保留范围或拖角点，去掉页边。
5. 点按区域忽略/恢复，长按约 550ms 后松手导出单题；“导出本页”保存全部保留区域。
6. 双指缩放/平移只改变视图，不影响导出坐标。

导出为原图像素的 PNG，保存到 `Pictures/MathSlice`。失败区域可从“区域与导出记录”重试。

## 自动横线

同时看两件事：**题间空白**和**行首题号**。

- 支持 `1.`、`1)`、`(1)`、`(a)`、`①`–`⑳`、`【2】`、`第三题`、`1.(1)` 等写法。
- 会修复常见 OCR 混淆：`5.C1)`→`5.(1)`、`9c4)`、`g(12)`、`9.(2`、`(l)`；修复后的标号按弱信号参与，不压过干净标号。
- 子序号（如 `1.(1)` 的内层）只作提示，不自动切题。
- 结果先确认再应用，可撤销；零结果不改变现有切线。

模型默认 **small**（检测 9.88 MiB + 识别 21.16 MiB），首次使用下载并校验；设置里可换 tiny（更快）或 medium（更准但更热）。每个文件都锁定官方 revision 与 SHA-256，支持断点续传与删除。识别只读行首窄带，不保存识别文本、不上传、不解题。合同见 [OCR 文档](docs/ocr.md)。

## 数据与升级

原图复制到应用私有目录，编辑记录原子写入，预览与缩略图分开存放。回收站保留完整编辑；删除应用副本不会删除已导出的图片。系统相册来源的回收需要单独授权，自动回收默认关闭。

设置里可导出/恢复 `.mathslice` 备份，包含原图、两种模式、导出记录与回收站。卸载会清除私有数据，请把备份存到别处。**从旧 WebView 版升级前先读 [迁移说明](docs/migration.md)。**

## 构建

需要 JDK 21、Android SDK 37，使用仓库内 Gradle Wrapper；不需要 Node.js 或 Capacitor。

```sh
cd android
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ANDROID_HOME=/opt/android-sdk \
  ./gradlew --init-script mirrors.init.gradle assembleDebug testDebugUnitTest lintDebug --no-daemon --console=plain
```

标准 APK：`android/app/build/outputs/apk/debug/app-debug.apk`。签名与设备测试见 [构建文档](docs/android-build.md)。

```text
android/app/src/main/java/app/mathslice/mobile/
  core/    纯 Kotlin：几何、旋转、序号解析、锚点规划（可 JVM 单测）
  data/    原子清单、原图/预览、备份、模型仓库、导入与 PDF 拆页
  feature/ 用例（EditorActions / IntakeActions）与 ViewModel
  media/   逐行 PNG 编码与 MediaStore 发布
  ocr/     检测 + 窄带序号识别
  ui/      Compose 界面与共享画布会话
tests/     基准输入、PDF 生成脚本与迁移工具
docs/      设计、测试、限制与路线图
```

## 文档

- [版本规划](docs/roadmap.md) · [版本变化](docs/changelog.md)
- [实际测试与性能](docs/test-report.md) · [已知限制](docs/known-issues.md)
- [架构](docs/architecture.md) · [交互](docs/ux-spec.md) · [导入与 PDF](docs/import.md) · [OCR](docs/ocr.md)
- [升级迁移](docs/migration.md) · [构建](docs/android-build.md) · [工程约定](AGENT.md) · [第三方声明](THIRD_PARTY_NOTICES.md)

200 倍是优化目标，不是承诺；是否达到以相同输入与设备的完整任务测量为准。测试报告区分模拟器、真机与未验证范围。
