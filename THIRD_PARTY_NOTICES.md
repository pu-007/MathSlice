# Third-party notices

MathSlice uses AndroidX / Jetpack Compose under Apache License 2.0, Kotlin and kotlinx.coroutines under Apache License 2.0, and ONNX Runtime under the MIT License. Dependency distributions contain their respective copyright and license notices.

Optional OCR models are published by PaddlePaddle under Apache License 2.0, per their official model cards. The app downloads them separately; they are not included in the APK and are not authored by this project.

| Model | Pinned source |
| --- | --- |
| PP-OCRv6 small det | https://huggingface.co/PaddlePaddle/PP-OCRv6_small_det_onnx/tree/28fe5895c24fd108c19eb3e8479f4ab385fbfc62 |
| PP-OCRv6 tiny det | https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_det_onnx/tree/2ba1506c0380b8f0b03dd142459aac66d4421f6c |
| PP-OCRv6 medium det | https://huggingface.co/PaddlePaddle/PP-OCRv6_medium_det_onnx/tree/61323801669c338b7891481ec7bac61ce31b576a |
| PP-OCRv6 small rec | https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx/tree/b8f84f0b80c529de40b4fbb3544b84fa7233a513 |
| PP-OCRv6 tiny rec | https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec_onnx/tree/2612ab37152ae0a677521bae4e1e3d4fb4cf7c30 |
| PP-OCRv6 medium rec | https://huggingface.co/PaddlePaddle/PP-OCRv6_medium_rec_onnx/tree/50c7eacafc52fa7bcf4194e8cd08e46f8558504b |

Size and SHA-256 for each file are recorded in [docs/ocr.md](docs/ocr.md). The CTC dictionary shipped in `android/app/src/main/assets/ocr/` is derived from the official `inference.yml` of `PP-OCRv6_small_rec_onnx`.

Apache License 2.0: https://www.apache.org/licenses/LICENSE-2.0
ONNX Runtime license: https://github.com/microsoft/onnxruntime/blob/main/LICENSE
