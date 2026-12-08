# v0.5.1 实际测试记录

日期：2026-12-09。环境：Linux 主机、本地 `MathSlice_API37` 模拟器（API 37、x86_64、1080×2340）。**没有实体手机验收。**

## 构建与检查

```sh
cd android
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ANDROID_HOME=/opt/android-sdk \
  ./gradlew --init-script mirrors.init.gradle \
  testDownloadDebugUnitTest lintDownloadDebug \
  assembleDownloadRelease assembleBundledRelease \
  --no-daemon --console=plain
```

Debug、测试 APK、R8 优化 unsigned release 全部通过。**JVM 单测 57 项通过、0 失败**（新增 11 项
自动横线提案测试）。Lint **download flavor 0 error / 23 warning**，release flavor 0 error / 21 warning。
设备测试 **39 项通过、0 失败**，`download` 与 `bundled` 两个 flavor 分别各跑一遍。

APK `assets/` 只有 OCR 字典；无网页资产；JNI 仅 arm64-v8a、x86_64。Manifest 已确认注册 `SEND`、`SEND_MULTIPLE`、`VIEW` 三类 `image/*` 与 `application/pdf` 过滤器。

## 分享导入与 PDF 拆页（v0.5.0 新增）

测试用 `content://` URI（MediaStore Downloads，IS_PENDING=0）真实导入，不使用伪 URI：

| 用例 | 结果 |
| --- | --- |
| 3 页 PDF 分享导入 | 生成 3 个项目，每页 `1000×1414`，文件名 `原名-1/2/3.jpg` |
| 图片 + PDF 混合导入 | 一次得到 4 个项目（1 张 WebP + 3 页 PDF） |
| 同文档二次导入 | 指纹去重，项目数不变 |
| 删除源文件弹窗 | 仅列出有写权限来源；选择“保留”后源文件仍可读 |
| `PdfRasterizer` 单测 | 3 页、非空白、纵向 A4 比例 |
| 超过页数上限 / 渲染失败 | 整批拒绝或跳过该来源，已导入项目不变（按实现分支覆盖，未单独构造 41 页样本） |

渲染参数：长边 2200px、白底、JPEG 92。白底是必需的，`PdfRenderer` 未绘制区域默认为透明，不铺白会渲染成黑底。

## 90° 旋转（v0.5.0 新增）

- JVM：10 项旋转测试覆盖点映射、尺寸交换、横线换轴、半周镜像、框/裁边旋转、忽略区域保留、四次旋转还原、往返可逆。
- 设备：真实导出 PNG 宽高从 `1200×1800` 变为 `1800×1200`；顺时针旋转后原图左上角的红色像素出现在右上方，左下角蓝色出现在左上方，证明旋转作用于导出像素而非仅预览。
- 重载清单后 `rotation` 仍为 `CLOCKWISE`，尺寸保持旋转后的值。
- 界面截图确认工具栏“左转 90°/右转 90°”生效，画布与标签尺寸同步变化。

## 既有回归

原图去重、原子清单、备份恢复（含路径穿越/坏哈希）、pending 恢复、取消批量、EXIF 方向 1–8、逐像素 PNG（灰度/RGB/RGBA 各 23,247 像素）、灰度缓存、模型续传与哈希、五张真实 WebP 导出、Compose 触摸画框/拖线/裁边/多指取消/撤销重做均保持通过。

## 性能口径

固定同一模拟器、相同 JPEG 字节，均分 4 块，以 4 张 PNG 成功发布为完成条件。

| 同输入四块导出 | v0.1.0 完整操作 | 函数中位数 | 局部倍数 | 完整操作中位数 | 完整操作倍数 |
| --- | --- | --- | --- | --- | --- |
| 2000×3000 | 28.140s | 0.247s | 114.1× | 0.231s | 121.8× |
| 4000×6000 | 24.823s | 0.739s | 33.6× | 0.704s | 35.3× |

v0.5.1 复测（同一模拟器、同一输入）：完整操作中位数 0.231s / 0.704s。

**尚未证明完整操作快 200 倍，也不能称整个应用快 200 倍。** 真机 ARM64、不同噪声与相册服务都会改变结果。

## 自动横线（v0.5.1 重写）

算法改为 `core/anchor/RowProposer.kt` 的多维打分：

- 检测框先并成文本行，几十上百个框不会再变成几十条线；
- 用「边界间隙 / 行内最大间隙」比值划分题块，紧排和松排都能自洽；
- 只有 ≥2 个有序题号才参与主导，1 个题号仅作提示（原先「4 题只识别到 1 个序号 → 只有 1 条线」的根因）；
- 题数先验 2–6 题加分，一页一题不会被硬切；
- 切线若落在文字内部会吸附到该行上边缘，永不穿字；
- 结果上限 6 条，保证人工可复核。

真实样例（`examples/1..5.webp`，small det + small rec，bundled 模型，实体模拟器实测）：

| 样例 | 检测框 | 题数 | 横线数 | 置信度 | 锚点 |
| --- | --- | --- | --- | --- | --- |
| 1.webp | 60 | 5 | 4 | 0.88 | 3 |
| 2.webp | 130 | 7 | 6 | 0.74 | 3 |
| 3.webp | 141 | 5 | 4 | 0.65 | 3 |
| 4.webp | 90 | 4 | 3 | 0.65 | 2 |
| 5.webp | 18 | 2 | 1 | 0.54 | 0 |

`RowProposalQualityTest` 把这些约束固化：1–6 条、有序、在页面内、题数 1–7。

## 手动纠错

- **一键恢复**：自动识别直接替换横线，同时保存识别前快照；底栏出现「恢复原横线」。实测点击后提示
  「已恢复自动识别前的横线」，横线数回到识别前。
- **双击删线**：380 ms 内两次点按同一条横线即删除，不需要进菜单。设备测试覆盖。
- 模型未就绪时给出「打开模型下载」提示，不会把编辑器卡在下载重试上。

## release 运行时修复（v0.5.1 关键）

两个只在 release 暴露、且会让发布包完全不可用的问题：

1. `onnxruntime-mobile:1.18.0` 是 minimal build，只能读 `.ort`，对 `.onnx` 报
   `ONNX format model is not supported in this build`；检测模型 `ir_version = 10` 还需要 ≥1.20。
   已改 `onnxruntime-android:1.20.0`，debug/release 锁同一版本。
2. R8 混淆 `ai.onnxruntime.**` 后，JNI 按类名查找失败，首次推理直接 `SIGABRT`
   （`JNI DETECTED ERROR: java_class == null`）。已在 `proguard-rules.pro` 保留整个包。

两个问题都已在签名 `bundledRelease` APK 上复现并验证修复。最终交付包的端到端实机冒烟：

| 步骤 | 结果 |
| --- | --- |
| 分享 `content://` 图片进入编辑器 | 成功，页面进入编辑状态 |
| 长按「加横线」 | 「自动横线已应用（原 3 条）」，无崩溃、无 `OrtException` |
| 点「恢复原横线」 | 提示「已恢复自动识别前的横线」，横线回到识别前 |
| 点「导出」 | 相册新增 4 张 `1_1行1列 … 1_4行1列` PNG |
| crash 日志（FATAL/SIGABRT/OrtException） | 0 |

同一轮还覆盖了双击删线（650 ms 内两次点按删除该行）、未保存编辑时切换页面、忙碌时排队导入、
回收最后一页回主界面后继续导入。

## 新增证据

- `evidence/native-pdf-pages.json`：`PdfRasterizer` 输出的页数与页面尺寸。
- `evidence/native-pdf-intake.json`：真实 `content://` 导入 3 页 PDF 后的项目命名与尺寸。
- `evidence/native-ocr.json`：五张样例的锚点、横线与识别文本。

## 尚未验证

实体手机性能与 PDF 渲染速度、Android 12 与厂商相册回收、加密 PDF、打印级渲染质量、低内存压力、完整 TalkBack。完整限制见 [known-issues](known-issues.md)。
