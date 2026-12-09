# 备份与升级

## 原生版本之间

设置中的项目备份是 schema=1 的 ZIP 容器，包含 `manifest.json` 和原始来源文件。导出所有活动项目及回收站；恢复校验路径、数量、解压体积、尺寸和 SHA-256，事务提交新清单；内容相同的原图跳过，现有项目不覆盖。

恢复默认单个备份解压上限 1 GiB、1000 个项目、单张原图 80 MiB。更大的图库请分批保留原图，当前尚无分卷备份界面。新 schema 必须提供明确迁移，不能遇到未知版本就重建空数据库。

## 从 WebView 版升级

v0.1 的 WebView 源码、历史文档和迁移工具已经删除，仓库不再提供 IndexedDB 导出。原生版沿用 `app.mathslice.mobile` 与 Android 调试签名，可以覆盖安装：旧的 `app_webview/` 目录不会被删除，但原生版不读取 Chromium 私有数据库，旧项目不会自动出现。

如果需要保留旧项目，请在卸载或清除数据前用 `adb shell run-as app.mathslice.mobile` 备份整个应用私有目录。版本降级和直接修改 Chromium LevelDB 都不受支持。
