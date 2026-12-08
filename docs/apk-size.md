# 安装包体积预算

APK 体积是产品约束，不是事后优化项。每次改动构建配置或新增依赖都要重新核对。

## 硬性要求

- **默认交付 APK 只含 `arm64-v8a`**。需要模拟器时显式加 `-PmathsliceAbi=x86_64`，不默认双 ABI。
- 体积目标：在**不含按需下载模型**的前提下，持续压缩到最小可行。当前 release 目标 ≤ 12 MB，debug 不设预算（调试符号与不混淆代码天然更大）。
- 任何新增原生库、模型、字体、图片资源前，先说明预计增量并给出替代方案。
- 不把模型打进默认包。需要内置模型时构建单独变体（见下），默认包保持精简。

## 已知体积构成

| 组件 | 旧 | 现在 | 说明 |
| --- | --- | --- | --- |
| ONNX Runtime（arm64） | 36.3 MB | ~3.7 MB | 改用 `onnxruntime-mobile`，只保留推理所需算子 |
| ONNX Runtime（x86_64） | 45.0 MB | 不再默认打包 | 仅模拟器构建时加入 |
| `classes.dex` | 1.98 MB | ~2 MB | R8 已开启；新增依赖要复查 |
| OCR 字典 | 73 KB | 73 KB | 必需，无法压缩 |

`onnxruntime-mobile` 固定在 1.18.0：该 artifact 之后不再发布，但 Java API 与桌面版一致，现有检测/识别调用无需改写。若将来需要新算子，先验证模型能在 1.18.0 加载，再决定是否回到 `onnxruntime-android` 并接受体积回归。

## 构建变体

```sh
# 默认：arm64 手机包，模型按需下载
./gradlew assembleRelease

# 模拟器调试
./gradlew assembleDebug -PmathsliceAbi=x86_64

# 内置 small 模型的离线包（额外约 31 MB，见下）
./gradlew assembleRelease -PmathsliceBundleModels=true
```

内置变体把 `det_small` 与 `rec_small` 放进 `assets/models/`，首次启动复制到私有目录并校验 SHA-256，不再联网。**只用于离线分发**，默认包始终按需下载。

## 检查方法

```sh
unzip -l app/build/outputs/apk/release/app-release-unsigned.apk \
  | sort -k1 -nr | head -20
```

关注点：是否出现第二个 ABI、是否意外打包了测试资源、`assets/` 是否只有字典（或内置变体预期的两个模型）。

## 复审清单

1. 新增依赖后对比 release APK 大小，记录增量。
2. 确认 `abiFilters` 仍只含目标 ABI。
3. 确认 `assets/` 未混入 `examples/`、`tests/fixtures/` 或备份文件。
4. 内置模型变体的 `assets/models/` 只在 `-PmathsliceBundleModels=true` 时出现。
5. 体积明显回升时先定位来源，不靠关闭 R8 或删功能凑数字。
