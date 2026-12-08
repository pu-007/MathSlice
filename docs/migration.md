# 从 WebView 版升级

原生版沿用 `app.mathslice.mobile` 与 Android 调试签名，可覆盖安装。**不会删除 `app_webview/` 或旧 IndexedDB，但原生版不直接读取 Chromium 私有数据库。** 为避免旧数据暂时看不见，应在覆盖安装前导出项目备份。

## 旧版调试 APK 的备份

本仓库 `releases/MathSlice-v0.1.0-debug.apk` 的 WebView 开启调试，可在 USB 调试设备或本地模拟器中执行只读迁移工具。主机需要 Python 与 Playwright，Android 应用需处于运行状态：

```sh
python -B tests/export_legacy.py
```

工具通过 adb 转发 WebView 调试端口，只读出活动队列、回收站和原 Blob，生成 `artifacts/legacy-backup.mathslice`。保留原尺寸、顺序、切线 ID、裁边与忽略区域，将旧的区域 `/` 分隔符转换为原生 `:`。重新计算原图 SHA-256。旧导出日志未转换；原相册图片不受影响。

安装原生 APK，将备份放入设备可选目录，在“设置 → 恢复项目备份”选择。恢复使用新项目 ID，切线/矩形 ID 保持不变，解除旧来源 URI 关联，避免备份在另一设备误操作来源照片。应用回收站状态保持，系统来源照片不会因恢复备份而回收。

若已经升级但尚未备份，请勿卸载、清除应用数据或安装旧版本来尝试恢复。旧 WebView 数据目录仍在，需先通过 `adb shell run-as app.mathslice.mobile` 备份整个应用私有目录，再安排迁移。版本降级和直接修改 Chromium LevelDB 都不属于原生恢复工具的支持范围。

## 原生版本之间

设置中的项目备份是 schema=1 的 ZIP 容器，包含 `manifest.json` 和原始来源文件。导出所有活动项目及回收站；恢复校验路径、数量、解压体积、尺寸和 SHA-256，事务提交新清单；内容相同的原图跳过，现有项目不覆盖。

恢复默认单个备份解压上限 1 GiB、1000 个项目、单张原图 80 MiB。更大的图库请分批保留原图，当前尚无分卷备份界面。新 schema 必须提供明确迁移，不能遇到未知版本就重建空数据库。
