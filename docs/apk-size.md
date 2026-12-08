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

**已改为 `onnxruntime-android:1.20.0`。** 原先选的 `onnxruntime-mobile:1.18.0` 是 minimal
build，只能读 ORT flatbuffer（`.ort`），对固定下载的 `.onnx` 模型直接报
`ONNX format model is not supported in this build`，也就是说 v0.5.0 的 release 包在真机上无法识别。
检测模型的 `ir_version` 是 10，需要运行时 ≥ 1.20；因此改为完整版，arm64 的 `.so` 约 17.5 MB。

体积影响以实测为准（见 `docs/test-report.md`）：默认 `download` flavor 仍保持较小，`bundled`
flavor 因为带两个 small 模型而明显更大。若要重新压缩体积，可考虑把模型转成 `.ort` 后再用
minimal 运行时，但那需要在发布流程里增加一步离线转换。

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
