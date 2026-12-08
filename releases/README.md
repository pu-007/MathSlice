# v0.1.0 测试交付

`MathSlice-v0.1.0-debug.apk` 为本次 Android 12+ 测试安装包，使用开发签名。APK 校验和见同目录 `SHA256SUMS`，构建来源为当前项目源码。

Web 构建产物在 `../dist/`。构建方式见项目 README 与 docs/android-build.md，实际测试和待验证范围见 docs/test-report.md 与 docs/known-issues.md。

当前基础版开发使用本地 Git 仓库并按阶段提交。APK 交付后等待用户手机反馈；根据反馈修正并另行安排远程推送，再进入 v0.2.0 自动 Row。自动 Col 不在规划内，v0.3.0 为独立框选模式。
