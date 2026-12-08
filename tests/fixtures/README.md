# 固定基准输入

`benchmark-2000.jpg` 与 `benchmark-4000.jpg` 是旧版模拟器基准使用的合成带噪声扫描页，由只读导出工具从旧版数据提取，保留原始字节。不是手工题目样本，也不代表所有扫描输入。

| 文件 | 尺寸 | 字节 | SHA-256 |
| --- | --- | --- | --- |
| benchmark-2000.jpg | 2000×3000 | 3054134 | `46f8621bba02d8eec86f1b424a86af2931e55736c46bbf2622362ee6433fb75f` |
| benchmark-4000.jpg | 4000×6000 | 11973635 | `7fa034886b24a6ce1934b2855948a109e23a5a04b1806ebfb7c0a5def6c85558` |

旧版测量 JSON 归档于 `docs/evidence/`，原生测试记录每次输入哈希。Android 测试 APK 将这些文件与 `examples/` 作为 assets；正式应用 APK 不打包测试图片。

## PDF 拆页样本

`pdf-3pages.pdf` 由 `tests/make_pdf_fixture.py` 生成：3 页 A4 比例白底图，每页 6 道带题号的题目。用于验证分享/选择器导入时的逐页渲染、图片+PDF 混合导入与去重，不参与性能比较。

| 文件 | 页数 | 像素 | 字节 | SHA-256 |
| --- | --- | --- | --- | --- |
| pdf-3pages.pdf | 3 | 1000×1414 | 169021 | `5758f866fae3bf379e6d6d48c03aa2cb8041ea00522a0a22d50e9f5ba59a8394` |

重新生成：`python3 -B tests/make_pdf_fixture.py`。脚本只依赖 Pillow 与标准库，不引入 PDF 库。
