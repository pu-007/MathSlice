package app.mathslice.mobile.data.model

/**
 * A downloadable, pinned ONNX model. Revision + SHA-256 are part of the contract: the app never runs
 * an unverified file, and a partial download is kept for HTTP Range resume.
 */
data class ModelSpec(
    val key: String,
    val tier: Tier,
    val displayName: String,
    val summary: String,
    val revision: String,
    val sha256: String,
    val size: Long,
    val remoteUrl: String,
    val fileName: String
) {
    enum class Tier { TINY, SMALL, MEDIUM }
    val sizeLabel: String get() = "%.2f MiB".format(size / 1024.0 / 1024.0)
}

/**
 * Model catalogue. Small is the default tier: it is the smallest model that still reads printed and
 * mildly degraded question numbers. Medium is offered as an explicit download for hard pages.
 */
object Models {
    val DetectorTiny = ModelSpec(
        key = "det_tiny",
        tier = ModelSpec.Tier.TINY,
        displayName = "横线检测 · tiny",
        summary = "PP-OCRv6 tiny 检测 · 最快，纯空白切分够用",
        revision = "2ba1506c0380b8f0b03dd142459aac66d4421f6c",
        sha256 = "193bab7a04fca699a6c82e6abb5b81bdb28177f0abd4062552b04908dafb19f8",
        size = 1_780_590L,
        remoteUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_det_onnx/resolve/2ba1506c0380b8f0b03dd142459aac66d4421f6c/inference.onnx",
        fileName = "ppocrv6-tiny-det-2ba1506c.onnx"
    )

    val DetectorSmall = ModelSpec(
        key = "det_small",
        tier = ModelSpec.Tier.SMALL,
        displayName = "横线检测 · small",
        summary = "PP-OCRv6 small 检测 · 默认，移动端均衡",
        revision = "28fe5895c24fd108c19eb3e8479f4ab385fbfc62",
        sha256 = "d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e",
        size = 9_880_512L,
        remoteUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_small_det_onnx/resolve/28fe5895c24fd108c19eb3e8479f4ab385fbfc62/inference.onnx",
        fileName = "ppocrv6-small-det-28fe5895.onnx"
    )

    val DetectorMedium = ModelSpec(
        key = "det_medium",
        tier = ModelSpec.Tier.MEDIUM,
        displayName = "横线检测 · medium",
        summary = "PP-OCRv6 medium 检测 · 59 MiB，复杂版面更稳",
        revision = "61323801669c338b7891481ec7bac61ce31b576a",
        sha256 = "eb13b44b25bb36f89528b68720af8a61d9cf381176107f465db1757b65d086e1",
        size = 62_032_837L,
        remoteUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_medium_det_onnx/resolve/61323801669c338b7891481ec7bac61ce31b576a/inference.onnx",
        fileName = "ppocrv6-medium-det-61323801.onnx"
    )

    val RecognizerTiny = ModelSpec(
        key = "rec_tiny",
        tier = ModelSpec.Tier.TINY,
        displayName = "序号识别 · tiny",
        summary = "PP-OCRv6 tiny 识别 · 4.26 MiB，单次推理最快",
        revision = "2612ab37152ae0a677521bae4e1e3d4fb4cf7c30",
        sha256 = "9ef676d6ed3c88256a2d92c640c44f25b0c40947e111b14b8be8f594091563e6",
        size = 4_462_639L,
        remoteUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec_onnx/resolve/2612ab37152ae0a677521bae4e1e3d4fb4cf7c30/inference.onnx",
        fileName = "ppocrv6-tiny-rec-2612ab37.onnx"
    )

    val RecognizerSmall = ModelSpec(
        key = "rec_small",
        tier = ModelSpec.Tier.SMALL,
        displayName = "序号识别 · small",
        summary = "PP-OCRv6 small 识别 · 默认，序号与手写体更稳",
        revision = "b8f84f0b80c529de40b4fbb3544b84fa7233a513",
        sha256 = "5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634",
        size = 21_159_378L,
        remoteUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_small_rec_onnx/resolve/b8f84f0b80c529de40b4fbb3544b84fa7233a513/inference.onnx",
        fileName = "ppocrv6-small-rec-b8f84f0b.onnx"
    )

    val RecognizerMedium = ModelSpec(
        key = "rec_medium",
        tier = ModelSpec.Tier.MEDIUM,
        displayName = "序号识别 · medium",
        summary = "PP-OCRv6 medium 识别 · 73 MiB，标注页更准",
        revision = "50c7eacafc52fa7bcf4194e8cd08e46f8558504b",
        sha256 = "9c09abf0957f7968c7586464b7397b84ad2387a0497a351af40e9acc71b673ba",
        size = 76_554_979L,
        remoteUrl = "https://huggingface.co/PaddlePaddle/PP-OCRv6_medium_rec_onnx/resolve/50c7eacafc52fa7bcf4194e8cd08e46f8558504b/inference.onnx",
        fileName = "ppocrv6-medium-rec-50c7eaca.onnx"
    )

    /** Ordered best-to-worst; the first ready entry in a group is used. */
    val detectors = listOf(DetectorSmall, DetectorTiny, DetectorMedium)
    val recognizers = listOf(RecognizerSmall, RecognizerTiny, RecognizerMedium)
    val all = detectors + recognizers

    fun detector(key: String?) = detectors.firstOrNull { it.key == key } ?: DetectorSmall
    fun recognizer(key: String?) = recognizers.firstOrNull { it.key == key } ?: RecognizerSmall
}

enum class ModelStatus { MISSING, PARTIAL, READY }

data class ModelState(val spec: ModelSpec, val status: ModelStatus, val downloadedBytes: Long) {
    val available get() = status == ModelStatus.READY
    val progress get() = if (spec.size <= 0) 0f else (downloadedBytes.toFloat() / spec.size).coerceIn(0f, 1f)
}

/** User choice of model tier plus the resolved specs. */
data class ModelSelection(val detectorKey: String = Models.DetectorSmall.key, val recognizerKey: String = Models.RecognizerSmall.key) {
    val detector get() = Models.detector(detectorKey)
    val recognizer get() = Models.recognizer(recognizerKey)
}
