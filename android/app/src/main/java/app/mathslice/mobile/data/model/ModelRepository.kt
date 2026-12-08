package app.mathslice.mobile.data.model

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

/**
 * On-device model cache for every pinned [ModelSpec]. Downloads are resumable, size-capped and
 * SHA-256 verified before the file is promoted to its final name. Nothing is uploaded anywhere
 * except the model GET itself.
 */
class ModelRepository(context: Context, root: File = File(context.filesDir, "models")) {
    private val directory = root.apply { check(isDirectory || mkdirs()) }
    private val mutex = Mutex()
    private val verified = mutableSetOf<String>()
    private val preferences = context.getSharedPreferences("mathslice-models", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    fun file(spec: ModelSpec) = File(directory, spec.fileName)
    fun partial(spec: ModelSpec) = File(directory, spec.fileName + ".part")

    /**
     * Copies a model that ships inside the APK (bundled flavor) into the normal cache after
     * verifying its hash, so the download path and the bundled path converge on the same file.
     * Returns true when the app carries this model.
     */
    fun restoreBundled(spec: ModelSpec): Boolean {
        if (spec.key !in BUNDLED_KEYS) return false
        val target = file(spec)
        if (target.isFile && target.length() == spec.size) return true
        val bytes = runCatching { appContext.assets.open("models/${spec.fileName}").use { it.readBytes() } }.getOrNull() ?: return false
        if (bytes.size.toLong() != spec.size) return false
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        if (digest.joinToString("") { "%02x".format(it) } != spec.sha256) return false
        target.outputStream().use { it.write(bytes) }
        return true
    }

    /** True when the APK itself contains this model, so the UI can hide download actions. */
    fun isBundled(spec: ModelSpec): Boolean = spec.key in BUNDLED_KEYS

    fun state(spec: ModelSpec): ModelState = when {
        file(spec).let { it.isFile && it.length() == spec.size } -> ModelState(spec, ModelStatus.READY, spec.size)
        partial(spec).length() > 0 -> ModelState(spec, ModelStatus.PARTIAL, partial(spec).length())
        else -> ModelState(spec, ModelStatus.MISSING, 0)
    }

    fun states(): List<ModelState> = Models.all.map { spec ->
        if (!state(spec).available) restoreBundled(spec)
        state(spec)
    }

    fun available(spec: ModelSpec): Boolean {
        if (!state(spec).available && restoreBundled(spec)) return true
        return state(spec).available
    }

    fun selection(): ModelSelection = ModelSelection(
        detectorKey = preferences.getString("detector", Models.DetectorSmall.key) ?: Models.DetectorSmall.key,
        recognizerKey = preferences.getString("recognizer", Models.RecognizerSmall.key) ?: Models.RecognizerSmall.key
    )

    fun saveSelection(selection: ModelSelection) {
        check(preferences.edit().putString("detector", selection.detector.key).putString("recognizer", selection.recognizer.key).commit()) { "模型选择保存失败" }
    }

    /**
     * Resolves the model actually used for a run: the user's choice if downloaded, otherwise the
     * smallest ready tier, otherwise the preferred default.
     */
    fun resolveDetector(selection: ModelSelection): ModelSpec? =
        ordered(selection.detector, Models.detectors).firstOrNull { state(it).available }

    fun resolveRecognizer(selection: ModelSelection): ModelSpec? =
        ordered(selection.recognizer, Models.recognizers).firstOrNull { state(it).available }

    private fun ordered(preferred: ModelSpec, group: List<ModelSpec>) = listOf(preferred) + group.filter { it.key != preferred.key }

    /** Returns a verified model file, downloading or resuming as needed. */
    suspend fun ensure(spec: ModelSpec, progress: (Long, Long) -> Unit = { _, _ -> }): File = withContext(Dispatchers.IO) { mutex.withLock {
        val target = file(spec)
        if (target.isFile && target.length() == spec.size && (spec.key in verified || verify(target, spec))) {
            verified += spec.key
            return@withLock target
        }
        require(directory.usableSpace > spec.size * 2) { "下载 ${spec.displayName} 需要至少 ${spec.size * 2 / 1024 / 1024} MiB 可用空间" }
        var last: Exception? = null
        repeat(3) { attempt ->
            currentCoroutineContext().ensureActive()
            try {
                downloadAndVerify(spec, progress)
                return@withLock target
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                last = error
                if (attempt < 2) kotlinx.coroutines.delay(1_000L * (attempt + 1))
            }
        }
        throw requireNotNull(last)
    } }

    private suspend fun downloadAndVerify(spec: ModelSpec, progress: (Long, Long) -> Unit) {
        val target = file(spec)
        val partial = partial(spec)
        if (partial.length() > spec.size) check(partial.delete())
        if (partial.length() == spec.size) {
            if (verify(partial, spec)) return promote(partial, target, spec)
            check(partial.delete())
        }
        val offset = partial.length()
        val connection = URI(spec.remoteUrl).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("Accept-Encoding", "identity")
        if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
        try {
            val code = connection.responseCode
            require(code == 200 || code == 206) { "${spec.displayName}下载失败（HTTP $code）" }
            val append = code == 206 && offset > 0
            if (append) require(connection.getHeaderField("Content-Range")?.startsWith("bytes $offset-") == true) { "断点续传响应不一致" }
            var bytes = if (append) offset else 0L
            connection.inputStream.use { input ->
                FileOutputStream(partial, append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        bytes += n
                        require(bytes <= spec.size) { "模型文件超过锁定大小" }
                        output.write(buffer, 0, n)
                        progress(bytes, spec.size)
                    }
                    output.fd.sync()
                }
            }
        } finally {
            connection.disconnect()
        }
        require(partial.length() == spec.size) { "模型下载不完整，可重试续传" }
        require(verify(partial, spec)) { partial.delete(); "模型 SHA-256 校验失败" }
        promote(partial, target, spec)
    }

    private fun promote(partial: File, target: File, spec: ModelSpec) {
        if (target.exists()) check(target.delete())
        check(partial.renameTo(target)) { "模型缓存写入失败" }
        verified += spec.key
    }

    private suspend fun verify(file: File, spec: ModelSpec): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == spec.sha256
    }

    private companion object {
        /** Only the default small pair is ever bundled, to keep the offline APK predictable. */
        val BUNDLED_KEYS = setOf("det_small", "rec_small")
    }

    suspend fun delete(spec: ModelSpec) = withContext(Dispatchers.IO) { mutex.withLock {
        if (file(spec).exists()) check(file(spec).delete())
        if (partial(spec).exists()) check(partial(spec).delete())
        verified -= spec.key
    } }
}
