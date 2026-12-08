# 架构与设计决策

Android minSdk=31；单击忽略/恢复、长按导出、一键导出所有保留区域。UI 不提供网格预设，由排序的 Row/Col 全长切线计算矩形区域。Android 来源通过原生 OPEN_DOCUMENT 保留访问 URI，MANAGE_MEDIA 获准后系统回收免逐项确认，失败保留来源并回退应用副本回收。自动回收默认关闭。

## 技术与模块

Vite、严格 TypeScript、原生 DOM/CSS、Canvas 2D、Pointer Events。无应用后端，无 UI 框架。editor 负责纯网格计算、历史与手势；image 负责方向一致的解码、预览、裁切；queue 管理图片顺序；storage 负责 IndexedDB；export 负责命名与任务；settings 负责轻量配置；trash 负责恢复；ui 负责页面；platform 隔离 Web 与 Android 保存。

实际采用 Vite 8.4.2、TypeScript 7.0.2、Vitest 5.1.2、Capacitor 9.1.1、fflate 0.8.4，由 package-lock.json 固定。运行环境 Node 26.14.0、npm 12.2.3。npm 12 的安装脚本按实际依赖提示处理，不关闭全局保护。

## 坐标与状态

所有切线持久化为带稳定 ID 的归一化位置（0 < position < 1），数组排序且相邻线不能越过。最小间距同时考虑原图像素和归一化比例，不依赖屏幕方向。区域身份来自上下左右边界 ID，不使用会因插线而错位的行列索引。

像素边界统一计算为 round(position × dimension)，区域宽高由相邻边界相减得到。预览屏幕坐标先减去图片偏移并撤销视图缩放，再转换为归一化坐标。CSS 尺寸、Canvas backing store 和 DPR 分开处理。

每张图片记录 ID、原始名、方向校正后的原始宽高、原 Blob 引用、切线、无效区域、编辑修订号、创建时间、队列位置和处理状态。原图与元数据分开存储，拖动保存不重写 Blob。历史只存编辑元数据，有上限。

快速裁边把 `crop={left,top,right,bottom}` 放在 EditState 内，同样使用原图归一化坐标。区域边界使用 crop 作为外边，预览绘制原图保留部分，屏幕事件逆映射到原图。导出仍按原图计算，所以裁边、改窗口、切线拖动不会累积缩放损失；旧数据缺少 crop 时视为完整图片。列默认不生成，只提供手动添加。

## 图像生命周期

原 Blob 保持不变；预览长边限制为 2048px；原分辨率位图只在导出当前图片时解码。统一使用支持 EXIF 的解码路径，fallback 必须保持方向一致。不得把预览图用于最终导出。导入和导出任务串行，切图取消过期加载；位图 close、对象 URL revoke、临时 Canvas 释放。

拖动通过 requestAnimationFrame 合并重绘，底图为缩小预览。4000×6000 单个 RGBA 缓冲约 91.6 MiB，预览缩小不代表原图解码无峰值。先测量再决定是否使用 OffscreenCanvas/Worker，超大图预检限制并明确提示。

## 数据持久化

IndexedDB 保存原 Blob、缩略图、活动项目、回收站完整快照与必要结果。移入回收站与恢复使用跨 store 事务，保持原图引用和编辑数据；彻底删除才清理图像。每次完成编辑动作提交，切页等待保存，事务完成后报告已保存。写入失败保留内存状态并明确提示，禁止假成功。

localStorage 仅保存默认切线数及偏好，访问失败回退默认值并提示。数据库 schema 有版本和验证；尽量申请 navigator.storage.persist()，报告容量。浏览器清理网站数据、卸载应用会丢失项目。Android 保持固定 origin 和 applicationId，验收强制停止、重启、升级；若持久化达不到要求，存储接口可替换为应用私有文件与项目清单，不盲目引入 SQLite。

## 平台导出

Web：PNG Blob + 下载链接；批量 ZIP 使用成熟的小型 fflate，避免自行实现不完整 ZIP 协议；ZIP 中 PNG 不再高压缩。下载被请求与实际落盘分开记录。

Android：Capacitor 9.1.1；JDK 21、AGP 9.4.1、Gradle Wrapper 9.8.2、compile SDK 37，minSdk 31。Kotlin 使用 MediaStore.Images、RELATIVE_PATH=Pictures/MathSlice、IS_PENDING；发布完成才 resolve。失败清理半成品，启动时清理本应用未完成项。跨桥采用每块 192 KiB 的有界传输，避免整张 PNG 转成巨大 Base64 字符串。

官方依据：https://capacitorjs.com/docs/updating/9-0 、https://capacitorjs.com/docs/guides/storage 、https://developer.android.com/training/data-storage/shared/media 。
