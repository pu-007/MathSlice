# v0.5.0 实际测试记录

日期：2026-12-08。环境：Linux 主机、本地 `MathSlice_API37` 模拟器（API 37、x86_64、1080×2340）。**没有实体手机验收。**

## 构建与检查

```sh
cd android
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ANDROID_HOME=/opt/android-sdk \
  ./gradlew --init-script mirrors.init.gradle \
  assembleDebug assembleDebugAndroidTest testDebugUnitTest lintDebug assembleRelease \
  --no-daemon --console=plain
```

Debug、测试 APK、R8 优化 unsigned release 通过。**JVM 单测 46 项通过、0 失败**（几何 12、序号/锚点 19、旋转 10、导入类型 5）。Lint **0 error、18 warning**。原生集成/UI/导入测试 **26 项通过、0 失败**（17 项图像存储模型 + 4 项 Compose 操作 + 5 项分享导入）。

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
| 2000×3000 | 28.140s | 0.247s | 114.1× | 0.817s | 34.4× |
| 4000×6000 | 24.823s | 0.739s | 33.6× | 1.358s | 18.3× |

**尚未证明完整操作快 200 倍，也不能称整个应用快 200 倍。** 真机 ARM64、不同噪声与相册服务都会改变结果。

## 新增证据

- `evidence/native-pdf-pages.json`：`PdfRasterizer` 输出的页数与页面尺寸。
- `evidence/native-pdf-intake.json`：真实 `content://` 导入 3 页 PDF 后的项目命名与尺寸。
- `evidence/native-ocr.json`：五张样例的锚点、横线与识别文本。

## 尚未验证

实体手机性能与 PDF 渲染速度、Android 12 与厂商相册回收、加密 PDF、打印级渲染质量、低内存压力、完整 TalkBack。完整限制见 [known-issues](known-issues.md)。
