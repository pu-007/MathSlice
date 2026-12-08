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
        SuggestionBuilder.build(
            boxes = boxes.map { it.bounds },
            anchors = anchors,
            crop = crop,
            elapsedMs = (System.nanoTime() - started) / 1_000_000,
            recognised = anchors.any { !it.text.isNullOrBlank() },
            recognisedSamples = anchors.mapNotNull { it.text?.take(18) }.take(24),
            detectorTier = detector.tier.name.lowercase(),
            recognizerTier = recognizer?.tier?.name?.lowercase()
        )
    } }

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
        // Group detected boxes into visual lines first; recognition runs on the left band of each
        // *line*, so results must be attached to the line's union rect, not to a single box.
        val groups = DetectionGeometry.groupLines(boxes.map { it.bounds })
        val bands = AnchorBand.bands(groups.map { group -> group.sortedBy { it.left } })
        if (bands.isEmpty()) return boxes
        val session = session(file)
        val decoder = CtcDecoder(dictionary)
        val deadline = System.nanoTime() + PAGE_BUDGET_NANOS
        val recognised = mutableListOf<LineCandidate>()
        bands.forEachIndexed { index, band ->
            currentCoroutineContext().ensureActive()
            if (System.nanoTime() > deadline) return@forEachIndexed
            progress("识别序号 ${index + 1}/${bands.size}…")
            val text = runCatching { recogniseBand(session, bitmap, band.bounds, decoder) }.getOrNull()
            if (text != null && text.text.isNotBlank()) {
                recognised += LineCandidate(AnchorBand.union(band.cover), text.text, text.confidence)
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
