# 原生架构

## 分层

| 层 | 目录 | 职责 |
| --- | --- | --- |
| core | `core/model`, `core/anchor` | 纯 Kotlin：几何、历史、序号解析、锚点规划、字符混淆修复。无 Android 依赖，可 JVM 单测 |
| data | `data`, `data/model`, `data/intake` | 原子清单、原图/预览/缩略图、备份恢复、模型下载与校验、分享导入与 PDF 拆页 |
| feature | `feature` | `EditorActions` 承载用例与副作用，`EditorViewModel` 只做状态映射 |
| ui | `ui` | Compose 渲染、画布手势、底部操作、面板；不直接访问存储或导出器 |

依赖方向固定为 `ui → feature → data → core`，`core` 不反向依赖。`EditorSession` 保存每页的临时画布状态（当前工具、选中线、裁边草稿），因为把这些放进各自组件会导致工具栏与画布状态不一致。

## 运行边界

Android 主程序只有 Kotlin/Compose，不打包 HTML、JavaScript、Capacitor 或 WebView。旧源码在 `legacy/v0.1/`，不参与构建。APK 的 `assets/` 只有一份 OCR 字典。

AGP 9.4.1、Kotlin/Compose 编译插件 2.4.0、Compose UI/Foundation 1.11.2、Material3 1.4.0、Activity 1.13.0、Lifecycle 2.10.0、Coroutines 1.9.0、ONNX Runtime Android 1.32.0。minSdk 31、compile/target 37、JDK 21、Gradle Wrapper 9.8.2。默认包只含 arm64-v8a 与 x86_64。

## 状态与几何

`Page` 保存方向校正后的尺寸、SHA-256、修订号、回收状态、导出记录，以及导入时缓存的 `grayscale`（决定 PNG 用灰度还是彩色编码，避免导出时再扫全图）。`Edit` 同时保存切线、裁边、忽略集合、独立矩形与当前模式；切换模式不转换另一种模式。

`Edit.rotation` 保存 0/90/180/270 的顺时针四分之一转。旋转是编辑而不是改写原图：`RotationMath` 把点、矩形、裁边与切线映射到新轴向（横线在四分之一转后变竖线），忽略区域按面积重新推导；导出与预览都按该字段应用旋转。

坐标是原图 [0,1]，像素边界用 round(position × dimension)，相邻区域共用边界。网格区域 ID 由四条边界 ID 组成；插线继承忽略，合并时只有全部面积已忽略才继续忽略。每方向最多 32 条切线、最多 64 个框，矩形允许重叠并分别导出。

历史只存编辑元数据，每页最多 60 步。拖动用 Compose 局部草稿，松手提交一次；多指与取消事件丢弃草稿。显示缩放/平移不进入导出坐标。

## 存储与恢复

`files/native-projects/projects.json` 是 schema=1 的原子清单，用 `AtomicFile` 保证崩溃中写入可回退。原图、2048px 预览、192px 缩略图分开保存；编辑只重写清单。导入先复制、哈希、验证、生成预览，最后提交清单；任何失败清理本次临时文件。

所有读写经 Mutex 与 IO 调度。清单读取失败不重建、不清空。备份是 ZIP（`manifest.json` + `<id>.source`），恢复限制路径/条目数/解压体积，逐张校验 SHA-256，全部 staging 成功才提交；新项目用新 ID、剥离失效来源 URI、按内容去重。

## 图像与导出

ImageDecoder 处理 EXIF 方向；导入只生成有界预览。导出一次解码当前原图，逐区域逐行编码写入 MediaStore，输出永远是原始像素，不分配区域位图。

MediaStore 用 `IS_PENDING=1` 和任务日志；写完且 `IS_PENDING=0` 才记为已保存。失败删除未完成 URI；启动恢复只清理仍 pending 的项。批量不经 Base64、不打包 ZIP。

PNG 逐行读取指定矩形，8 位灰度/RGB/RGBA、SUB 滤波、DEFLATE level 1、分块 IDAT 与 CRC32。灰度/彩色/透明原图均逐像素回归。

单张上限 80 MiB、4800 万像素、单边 32767px。4000×6000 的 RGBA 全图约 91.6 MiB，预览有界不消除原图解码峰值。

## 导入

所有入口（分享、打开方式、应用内选择器）汇入同一条 `IntakeActions` 链路：先 `IntakeInspector` 检查 MIME/扩展名、可读性与写权限，图片直接暂存，PDF 用系统 `PdfRenderer` 逐页渲染为长边 2200px 的白底 JPEG，然后全部走 `ProjectStore.importStream`，因此去重、原子清单、预览与缩略图规则完全一致。整批渲染成功才提交；单份 PDF ≤40 页、单次 ≤60 页。删除源文件是导入后的独立确认，只有真正持有写权限的来源才可删除。

## 模型

检测与识别模型分开固定 revision 与 SHA-256，按需下载、可续传、可删除，不随 APK 打包。推理后台运行，结果绑定 pageId/revision，只有用户确认且版本仍匹配才应用，作为一次可撤销动作。契约见 [OCR](ocr.md)。
