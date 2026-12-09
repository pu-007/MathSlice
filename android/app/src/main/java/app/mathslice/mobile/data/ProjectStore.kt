package app.mathslice.mobile.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.AtomicFile
import app.mathslice.mobile.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Project persistence: one atomic JSON manifest plus one file per page for the original, the
 * bounded preview and the thumbnail. Edits rewrite only the manifest; the original is never
 * re-encoded.
 */
class ProjectStore(
    private val context: Context,
    root: File = File(context.filesDir, "native-projects"),
    private val preferencesFile: android.content.SharedPreferences = context.getSharedPreferences("mathslice-native", Context.MODE_PRIVATE)
) {
    val directory: File = root.apply { check(isDirectory || mkdirs()) }
    private val manifest = AtomicFile(File(directory, "projects.json"))
    private val mutex = Mutex()
    private var cached: ProjectSnapshot? = null
    /** Bytes the cached snapshot was parsed from, so another instance's write is noticed. */
    private var cachedBytes: ByteArray? = null

    /** Exposed for collaborators that need the same app context (intake inspector). */
    fun appContext(): Context = context

    fun original(page: Page) = File(directory, "${page.id}.source")
    fun previewFile(page: Page) = File(directory, "${page.id}.preview")
    fun thumbnailFile(page: Page) = File(directory, "${page.id}.thumb")

    fun preferences() = Preferences(
        defaultRows = preferencesFile.getInt("rows", 3).coerceIn(0, 16),
        autoTrash = preferencesFile.getBoolean("autoTrash", false),
        introduced = preferencesFile.getBoolean("introduced", false),
        deleteSource = preferencesFile.getBoolean("deleteSource", false),
        deleteSourceAsked = preferencesFile.getBoolean("deleteSourceAsked", false)
    )

    fun savePreferences(value: Preferences) {
        check(
            preferencesFile.edit()
                .putInt("rows", value.defaultRows)
                .putBoolean("autoTrash", value.autoTrash)
                .putBoolean("introduced", value.introduced)
                .putBoolean("deleteSource", value.deleteSource)
                .putBoolean("deleteSourceAsked", value.deleteSourceAsked)
                .commit()
        ) { "设置保存失败" }
    }

    suspend fun load(): ProjectSnapshot = withContext(Dispatchers.IO) { mutex.withLock { loadLocked() } }

    private fun loadLocked(): ProjectSnapshot {
        if (!manifest.baseFile.exists() && !File(directory, "projects.json.bak").exists()) {
            cachedBytes = null
            return ProjectSnapshot().also { cached = it }
        }
        // Compare the manifest bytes instead of trusting the instance cache: sharing the same
        // directory between two stores (the ViewModel's and a screen's) must never produce a stale
        // snapshot where a deleted page reappears.
        val bytes = manifest.readFully()
        cached?.let { if (cachedBytes.contentEquals(bytes)) return it }
        val json = JSONObject(String(bytes))
        require(json.getInt("schema") == ProjectCodec.SCHEMA) { "不支持的项目版本；原数据已保留" }
        val selected = json.optString("selected").ifBlank { null }
        val array = json.getJSONArray("pages")
        val decoded = (0 until array.length()).map { ProjectCodec.decode(array.getJSONObject(it)) }
        require(decoded.map { it.id }.distinct().size == decoded.size) { "项目标识重复" }
        // A single unreadable row must not block the whole editor: drop the orphan and keep going.
        // The manifest is rewritten so the missing row cannot come back on the next launch.
        val pages = decoded.filter { original(it).isFile }
        val pruned = pages.size != decoded.size
        val snapshot = ProjectSnapshot(pages, selected?.takeIf { id -> pages.any { it.id == id } })
        if (pruned) {
            runCatching { commit(snapshot) }
            decoded.filterNot { original(it).isFile }.forEach { page ->
                filesOf(page).forEach { file -> runCatching { file.delete() } }
            }
        }
        cachedBytes = bytes
        return snapshot.also { cached = it }
    }

    private fun commit(snapshot: ProjectSnapshot) {
        val data = JSONObject()
            .put("schema", ProjectCodec.SCHEMA)
            .put("selected", snapshot.selectedId ?: "")
            .put("pages", JSONArray().apply { snapshot.pages.forEach { put(ProjectCodec.encode(it)) } })
            .toString().toByteArray()
        val stream = manifest.startWrite()
        try {
            stream.write(data); manifest.finishWrite(stream)
        } catch (error: Exception) {
            manifest.failWrite(stream); throw error
        }
        cached = snapshot
        cachedBytes = runCatching { manifest.readFully() }.getOrNull()
    }

    suspend fun select(id: String?) = withContext(Dispatchers.IO) { mutex.withLock {
        commit(loadLocked().copy(selectedId = id))
    } }

    suspend fun save(page: Page) = withContext(Dispatchers.IO) { mutex.withLock {
        Geometry.validate(page)
        val snapshot = loadLocked()
        require(snapshot.pages.any { it.id == page.id }) { "项目不存在" }
        commit(snapshot.copy(pages = snapshot.pages.map { if (it.id == page.id && it.revision <= page.revision) page else it }))
    } }

    suspend fun remove(page: Page) = withContext(Dispatchers.IO) { mutex.withLock {
        val snapshot = loadLocked()
        val existing = snapshot.pages.firstOrNull { it.id == page.id } ?: return@withLock
        require(existing.trashedAt != null) { "请先移入回收站" }
        commit(snapshot.copy(pages = snapshot.pages.filterNot { p -> p.id == page.id }))
        // File cleanup must not fail the operation: the manifest is already the source of truth, and
        // an orphaned preview would otherwise block the user from finishing the deletion.
        filesOf(existing).forEach { file -> runCatching { file.delete() } }
    } }

    suspend fun import(uri: Uri, defaultRows: Int): Page = withContext(Dispatchers.IO) {
        var name = "作业图片"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) name = cursor.getString(0) ?: name
        }
        val source = requireNotNull(context.contentResolver.openInputStream(uri)) { "无法读取来源图片" }
        // Keep a MediaStore-backed URI so archiving can ask the system to trash the original
        // instead of only moving the app's copy.
        source.use { importStream(it, name, defaultRows, uri.toString(), mediaUriFor(uri)?.toString() ?: uri.toString()) }
    }

    /**
     * Resolves the gallery URI for a picked/shared document.
     *
     * `MediaStore.getMediaUri` only works when the provider exposes a media mapping. Falling back
     * to the original URI keeps picker results usable; returning null is reserved for cases where
     * the URI is not a document at all.
     */
    fun mediaUriFor(uri: Uri): Uri? = runCatching {
        if (uri.authority == MediaStore.AUTHORITY) uri else MediaStore.getMediaUri(context, uri)
    }.getOrNull() ?: uri

    suspend fun importStream(
        input: InputStream,
        name: String,
        defaultRows: Int = 3,
        sourceUri: String? = null,
        mediaUri: String? = null,
        shared: Boolean = false,
        fingerprintOf: String? = null
    ): Page = withContext(Dispatchers.IO) {
        val id = newId()
        val file = File(directory, "$id.source")
        val created = mutableListOf(file)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            FileOutputStream(file).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_SOURCE_BYTES) { "单张图片不能超过 ${MAX_SOURCE_BYTES / 1024 / 1024} MiB" }
                    require(directory.usableSpace > MIN_FREE_BYTES) { "存储空间不足" }
                    digest.update(buffer, 0, count); output.write(buffer, 0, count)
                }
                output.fd.sync()
            }
            require(total > 0) { "图片为空" }
            val fingerprint = digest.digest().toHex()
            // Re-importing an image that only lives in the trash is a "restore", not an error: the
            // user expects the picture back, not a message about a recycle bin they cannot see here.
            val restored = mutex.withLock {
                val existing = loadLocked().pages.firstOrNull { it.fingerprint == fingerprint }
                if (existing != null && existing.trashedAt != null) {
                    val live = existing.copy(trashedAt = null, sourceUri = sourceUri ?: existing.sourceUri, mediaUri = mediaUri ?: existing.mediaUri, shared = existing.shared || shared)
                    val snapshot = loadLocked()
                    commit(snapshot.copy(pages = snapshot.pages.map { if (it.id == live.id) live else it }, selectedId = live.id))
                    live
                } else {
                    require(existing == null) { "图片已在队列中" }
                    null
                }
            }
            if (restored != null) {
                created.forEach { it.delete() }
                return@withContext restored
            }
            var width = 0
            var height = 0
            var grayscale: Boolean? = null
            val preview = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                width = info.size.width; height = info.size.height
                require(width in 4..32767 && height in 4..32767 && width.toLong() * height <= MAX_PIXELS) { "图片超过 4800 万像素或尺寸无效" }
                val scale = minOf(1f, PREVIEW_MAX_SIDE.toFloat() / max(width, height))
                decoder.setTargetSize(max(1, (width * scale).roundToInt()), max(1, (height * scale).roundToInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            try {
                grayscale = detectGrayscale(preview)
                val page = Page(
                    id = id, name = name.take(240), width = width, height = height, fingerprint = fingerprint,
                    edit = Geometry.defaults(minOf(defaultRows, (height / 2 - 1).coerceAtLeast(0))),
                    sourceUri = sourceUri, mediaUri = mediaUri, shared = shared, grayscale = grayscale
                )
                created += previewFile(page)
                created += thumbnailFile(page)
                FileOutputStream(previewFile(page)).use { check(preview.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, it)) }
                val scale = minOf(1f, THUMBNAIL_MAX_SIDE.toFloat() / max(preview.width, preview.height))
                val thumb = Bitmap.createScaledBitmap(preview, max(1, (preview.width * scale).roundToInt()), max(1, (preview.height * scale).roundToInt()), true)
                try {
                    FileOutputStream(thumbnailFile(page)).use { check(thumb.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, it)) }
                } finally {
                    if (thumb !== preview) thumb.recycle()
                }
                mutex.withLock {
                    val snapshot = loadLocked()
                    require(snapshot.pages.none { it.fingerprint == fingerprint }) { "图片已在队列中" }
                    Geometry.validate(page)
                    commit(snapshot.copy(pages = snapshot.pages + page, selectedId = page.id))
                }
                return@withContext page
            } finally {
                preview.recycle()
            }
        } catch (error: Throwable) {
            created.forEach { it.delete() }
            throw error
        }
    }

    /** Decodes the bounded preview and applies the page's stored quarter turn. */
    suspend fun preview(page: Page): Bitmap = withContext(Dispatchers.IO) {
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(previewFile(page))) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        if (page.edit.rotation == Rotation.NONE) return@withContext decoded
        val turns = page.edit.rotation.quarterTurns * 90f
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, Matrix().apply { postRotate(turns) }, true)
        if (rotated !== decoded) decoded.recycle()
        rotated
    }

    suspend fun backup(output: OutputStream) = withContext(Dispatchers.IO) { mutex.withLock {
        val snapshot = loadLocked()
        ZipOutputStream(output.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(JSONObject().put("schema", ProjectCodec.SCHEMA)
                .put("pages", JSONArray().apply { snapshot.pages.forEach { put(ProjectCodec.encode(it)) } })
                .toString().toByteArray())
            zip.closeEntry()
            snapshot.pages.forEach { page ->
                currentCoroutineContext().ensureActive()
                zip.putNextEntry(ZipEntry("${page.id}.source"))
                original(page).inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    } }

    /** Stages the whole archive, verifies every source, then commits once. Existing projects win. */
    suspend fun restore(input: InputStream): Int = withContext(Dispatchers.IO) {
        val staging = File(context.cacheDir, "restore-${newId()}").apply { check(mkdirs()) }
        val added = mutableListOf<Page>()
        try {
            var bytes = 0L
            ZipInputStream(input.buffered()).use { zip ->
                var count = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(++count <= 1001 && !entry.isDirectory && entry.name.matches(SOURCE_ENTRY)) { "备份含有无效文件" }
                    val file = File(staging, entry.name)
                    require(!file.exists()) { "备份含有重复文件" }
                    var fileBytes = 0L
                    file.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = zip.read(buffer)
                            if (n < 0) break
                            bytes += n; fileBytes += n
                            require(bytes <= MAX_ARCHIVE_BYTES && fileBytes <= MAX_SOURCE_BYTES) { "备份超过导入限制" }
                            out.write(buffer, 0, n)
                        }
                    }
                }
            }
            val manifestFile = File(staging, "manifest.json")
            require(manifestFile.length() in 1..MAX_MANIFEST_BYTES)
            val root = JSONObject(manifestFile.readText())
            require(root.getInt("schema") == ProjectCodec.SCHEMA)
            val entries = root.getJSONArray("pages")
            require(entries.length() <= 1000) { "备份项目数量超过限制" }
            val records = (0 until entries.length()).map { ProjectCodec.decode(entries.getJSONObject(it)) }
            require(records.map { it.id }.distinct().size == records.size) { "备份项目标识重复" }
            mutex.withLock {
                val snapshot = loadLocked()
                for (record in records) {
                    currentCoroutineContext().ensureActive()
                    if ((snapshot.pages + added).any { it.fingerprint == record.fingerprint }) continue
                    val file = File(staging, "${record.id}.source")
                    require(file.isFile) { "备份缺少原图" }
                    require(file.inputStream().use { sha256(it) } == record.fingerprint) { "备份原图校验失败" }
                    val page = record.copy(id = newId(), sourceUri = null, mediaUri = null, sourceTrashed = false)
                    added += page
                    file.copyTo(original(page))
                    writePreview(page)
                }
                commit(snapshot.copy(pages = snapshot.pages + added))
            }
            added.size
        } catch (error: Throwable) {
            added.forEach { page -> filesOf(page).forEach { it.delete() } }
            if (error is ZipException) throw IllegalArgumentException("备份包含不安全路径或 ZIP 数据损坏", error)
            throw error
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Decodes the original once, writes a bounded preview and thumbnail, and caches grayscale. */
    private fun writePreview(page: Page) {
        val preview = ImageDecoder.decodeBitmap(ImageDecoder.createSource(original(page))) { decoder, info, _ ->
            val oriented = page.edit.rotation.size(info.size.width, info.size.height)
            require(oriented == (page.width to page.height)) { "备份尺寸不匹配" }
            val scale = minOf(1f, PREVIEW_MAX_SIDE.toFloat() / max(info.size.width, info.size.height))
            decoder.setTargetSize(max(1, (info.size.width * scale).roundToInt()), max(1, (info.size.height * scale).roundToInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        try {
            previewFile(page).outputStream().use { check(preview.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, it)) }
            val scale = minOf(1f, THUMBNAIL_MAX_SIDE.toFloat() / max(preview.width, preview.height))
            val thumb = Bitmap.createScaledBitmap(preview, max(1, (preview.width * scale).roundToInt()), max(1, (preview.height * scale).roundToInt()), true)
            try {
                thumbnailFile(page).outputStream().use { check(thumb.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, it)) }
            } finally {
                if (thumb !== preview) thumb.recycle()
            }
        } finally {
            preview.recycle()
        }
    }

    private fun filesOf(page: Page) = listOf(original(page), previewFile(page), thumbnailFile(page))

    private fun detectGrayscale(bitmap: Bitmap): Boolean {
        val row = IntArray(minOf(bitmap.width, 512))
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val width = minOf(row.size, bitmap.width - x)
                bitmap.getPixels(row, 0, width, x, y, width, 1)
                for (i in 0 until width) {
                    val pixel = row[i]
                    // Any visible alpha forces RGB(A); a fully opaque image can still be gray.
                    if ((pixel ushr 24) != 255) return false
                    if ((pixel and 255) != ((pixel ushr 8) and 255) || (pixel and 255) != ((pixel ushr 16) and 255)) return false
                }
                x += width
            }
            y += max(1, bitmap.height / 256)
        }
        return true
    }

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    companion object {
        const val PREVIEW_MAX_SIDE = 2048
        const val THUMBNAIL_MAX_SIDE = 192
        const val MAX_SOURCE_BYTES = 80L * 1024 * 1024
        const val MAX_ARCHIVE_BYTES = 1024L * 1024 * 1024
        const val MAX_MANIFEST_BYTES = 8L * 1024 * 1024
        const val MAX_PIXELS = 48_000_000L
        private const val MIN_FREE_BYTES = 16L * 1024 * 1024
        private val SOURCE_ENTRY = Regex("manifest\\.json|[a-zA-Z0-9-]{1,80}\\.source")
    }
}
