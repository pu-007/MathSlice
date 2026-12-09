package app.mathslice.mobile.ocr

import android.content.Context
import android.graphics.Bitmap
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import app.mathslice.mobile.core.anchor.AnchorBand
import app.mathslice.mobile.core.anchor.DetectionGeometry
import app.mathslice.mobile.core.anchor.LineCandidate
import app.mathslice.mobile.core.model.Bounds
import app.mathslice.mobile.data.model.ModelRepository
import app.mathslice.mobile.data.model.ModelSelection
import app.mathslice.mobile.data.model.ModelSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max

/**
 * On-device detection + question-number recognition.
 *
 * Detector and recognizer tiers are resolved from [ModelRepository.selection]: the user's pick when
 * downloaded, otherwise any ready tier. Sessions are cached per file because building a session
 * costs far more than an inference. Cancellation is honored between AND inside ONNX runs.
 */
class OcrEngine(private val context: Context, private val models: ModelRepository) {
    private val mutex = Mutex()
    private val environment by lazy { OrtEnvironment.getEnvironment() }
    private val sessions = mutableMapOf<String, OrtSession>()
    @Volatile private var activeRun: OrtSession.RunOptions? = null
    private val dictionary: List<String> by lazy {
        context.assets.open("ocr/ppocrv6_small_rec_dict.txt").bufferedReader().use { it.readLines() }
    }

    fun cancel() { runCatching { activeRun?.setTerminate(true) } }

    fun close() {
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
    }

    /** Runs detection and, when a recognizer is ready, narrow-band number recognition. */
    suspend fun analyze(bitmap: Bitmap, crop: Bounds, progress: (String) -> Unit): RowSuggestion = withContext(Dispatchers.Default) { mutex.withLock {
        val started = System.nanoTime()
        val selection = models.selection()
        val detector = models.resolveDetector(selection)
            ?: run {
                progress("下载横线检测模型…")
                models.ensure(selection.detector) { bytes, total -> progress("下载横线检测模型 ${bytes * 100 / max(1, total)}%") }
                selection.detector
            }
        currentCoroutineContext().ensureActive()
        progress("检测文字行…")
        val boxes = detect(bitmap, models.file(detector))
        currentCoroutineContext().ensureActive()
        val recognizer = models.resolveRecognizer(selection) ?: selection.recognizer.takeIf { models.available(it) }
        val anchors = if (recognizer == null) emptyList() else {
            progress("识别行首序号…")
            recognise(bitmap, boxes, models.file(recognizer), progress)
        }
        currentCoroutineContext().ensureActive()
        val suggestion = SuggestionBuilder.build(
            boxes = boxes.map { it.bounds },
            anchors = anchors,
            crop = crop,
            elapsedMs = (System.nanoTime() - started) / 1_000_000,
            recognised = anchors.any { !it.text.isNullOrBlank() },
            recognisedSamples = anchors.mapNotNull { it.text?.take(18) }.take(24),
            detectorTier = detector.tier.name.lowercase(),
            recognizerTier = recognizer?.tier?.name?.lowercase()
        )
        suggestion.copy(rows = adjustToWhitespace(bitmap, suggestion, crop))
    } }

    private fun adjustToWhitespace(bitmap: Bitmap, suggestion: RowSuggestion, crop: Bounds): List<Float> {
        val rows = suggestion.rows
        if (rows.isEmpty()) return rows
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width)
        val left = (crop.left * width).toInt().coerceIn(0, width - 1)
        val right = (crop.right * width).toInt().coerceIn(left + 1, width)
        val radius = (height * .015f).toInt().coerceAtLeast(1)
        return rows.map { row ->
            val center = (row * height).toInt().coerceIn(0, height - 1)
            val above = suggestion.lineBoxes.filter { it.bottom <= row }.maxOfOrNull { it.bottom } ?: crop.top
            val below = suggestion.lineBoxes.filter { it.top >= row }.minOfOrNull { it.top } ?: crop.bottom
            val start = maxOf((above * height).toInt() + 1, center - radius, 1)
            val end = minOf((below * height).toInt() - 1, center + radius, height - 2)
            var best = center
            var bestScore = Float.POSITIVE_INFINITY
            for (y in start..end) {
                bitmap.getPixels(pixels, 0, width, 0, y, width, 1)
                var dark = 0
                for (x in left until right step 2) {
                    val color = pixels[x]
                    val brightness = ((color shr 16) and 255) + ((color shr 8) and 255) + (color and 255)
                    if (brightness < 360) dark++
                }
                val score = dark.toFloat() + kotlin.math.abs(y - center) * .08f
                if (score < bestScore) { bestScore = score; best = y }
            }
            best.toFloat() / height
        }.distinct().sorted()
    }

    private suspend fun detect(bitmap: Bitmap, file: File): List<LineCandidate> {
        val coroutine = currentCoroutineContext()
        val prepared = DetectorInput.prepare(bitmap) { coroutine.ensureActive() }
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(prepared.data), longArrayOf(1, 3, prepared.height.toLong(), prepared.width.toLong())).use { tensor ->
            run(session(file), tensor).use { result ->
                val output = result[0] as OnnxTensor
                val shape = (output.info as TensorInfo).shape
                require(shape.size == 4 && shape[0] == 1L && shape[1] == 1L) { "检测模型输出维度不兼容" }
                val height = shape[2].toInt()
                val width = shape[3].toInt()
                val probability = FloatArray(height * width)
                output.floatBuffer.get(probability)
                return DetectionGeometry.components(probability, width, height) { coroutine.ensureActive() }
                    .map { LineCandidate(it) }
            }
        }
    }

    private suspend fun recognise(bitmap: Bitmap, boxes: List<LineCandidate>, file: File, progress: (String) -> Unit): List<LineCandidate> {
        if (boxes.isEmpty()) return emptyList()
        val candidates = boxes.map { it.bounds }
            .filter { it.left < .16f && it.height in .008f.. .09f }
            .sortedBy { it.top }
        if (candidates.isEmpty()) return emptyList()
        val session = session(file)
        val decoder = CtcDecoder(dictionary)
        val deadline = System.nanoTime() + PAGE_BUDGET_NANOS
        val recognised = mutableListOf<LineCandidate>()
        candidates.forEachIndexed { index, bounds ->
            currentCoroutineContext().ensureActive()
            if (System.nanoTime() > deadline) return@forEachIndexed
            progress("识别序号 ${index + 1}/${candidates.size}…")
            val bottom = minOf(bounds.bottom, bounds.top + .045f)
            val right = minOf(bounds.right, bounds.left + (bottom - bounds.top) * bitmap.height / bitmap.width * 3.5f)
            val band = Bounds(bounds.left, bounds.top, right, bottom)
            val text = runCatching { recogniseBand(session, bitmap, band, decoder) }.getOrNull()
            if (text != null && text.text.isNotBlank()) {
                recognised += LineCandidate(bounds, text.text, text.confidence)
            }
        }
        return recognised
    }

    private fun recogniseBand(session: OrtSession, bitmap: Bitmap, bounds: Bounds, decoder: CtcDecoder): CtcDecoder.Recognition {
        val rect = RecognizerInput.pixels(bounds, bitmap.width, bitmap.height)
        if (rect.width < 4 || rect.height < 4) return CtcDecoder.Recognition("", 0f)
        val prepared = RecognizerInput.prepare(bitmap, rect)
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(prepared.data), longArrayOf(1, 3, RecognizerInput.HEIGHT.toLong(), prepared.width.toLong())).use { tensor ->
            run(session, tensor).use { result ->
                val output = result[0] as OnnxTensor
                val shape = (output.info as TensorInfo).shape
                require(shape.size == 3 && shape[0] == 1L) { "识别模型输出维度不兼容" }
                val steps = shape[1].toInt()
                val classes = shape[2].toInt()
                val logits = FloatArray(steps * classes)
                output.floatBuffer.get(logits)
                return decoder.decode(logits, steps, classes)
            }
        }
    }

    private fun run(session: OrtSession, tensor: OnnxTensor): OrtSession.Result {
        val options = OrtSession.RunOptions()
        activeRun = options
        return try {
            session.run(mapOf(session.inputNames.first() to tensor), options)
        } finally {
            activeRun = null
            options.close()
        }
    }

    private fun session(file: File): OrtSession {
        val key = "${file.absolutePath}:${file.length()}"
        sessions[key]?.let { return it }
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads(minOf(4, Runtime.getRuntime().availableProcessors()).coerceAtLeast(1))
        options.setInterOpNumThreads(1)
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        val created = environment.createSession(file.absolutePath, options)
        sessions[key] = created
        return created
    }

    private companion object {
        /** Stop issuing recognition calls after this budget; whitespace suggestions still return. */
        const val PAGE_BUDGET_NANOS = 6_000_000_000L
    }
}
