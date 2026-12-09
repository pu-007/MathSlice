package app.mathslice.mobile.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import app.mathslice.mobile.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Crops regions straight from the decoded original and publishes each as a lossless PNG in
 * `Pictures/MathSlice`.
 *
 * Exactly one decode happens per export, and every region is written row-by-row without allocating
 * a region bitmap. MediaStore rows are created with IS_PENDING=1, published only after a complete
 * write, and tracked in a small journal so a crash cannot leave hidden pending rows behind.
 */
class NativeExporter(private val context: Context) {
    private val resolver = context.contentResolver
    private val journal = context.getSharedPreferences("mathslice-native-pending", 0)
    private val mutex = Mutex()

    suspend fun recoverPending() = withContext(Dispatchers.IO) { mutex.withLock {
        for ((id, raw) in journal.all) {
            runCatching {
                val uri = Uri.parse(raw as String)
                resolver.query(uri, arrayOf(MediaStore.Images.Media.IS_PENDING), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst() && cursor.getInt(0) == 1) resolver.delete(uri, null, null)
                }
                check(journal.edit().remove(id).commit())
            }
        }
    } }

    data class Progress(val completed: Int, val total: Int)

    suspend fun export(
        page: Page,
        file: File,
        regions: List<Region>,
        onResult: (ExportEntry) -> Unit = {},
        onProgress: (Progress) -> Unit = {}
    ): List<ExportEntry> = withContext(Dispatchers.IO) { mutex.withLock {
        require(regions.size in 1..1089) { "没有可导出的区域" }
        Geometry.validate(page)
        currentCoroutineContext().ensureActive()
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            // The page stores rotated dimensions; the source keeps its original orientation.
            val (expectedWidth, expectedHeight) = page.edit.rotation.size(info.size.width, info.size.height)
            require(expectedWidth == page.width && expectedHeight == page.height) { "原图尺寸与项目不一致" }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        // Rotate once per export instead of per region, so a quarter turn costs one transform.
        val oriented = if (page.edit.rotation == Rotation.NONE) bitmap else android.graphics.Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height,
            android.graphics.Matrix().apply { postRotate(page.edit.rotation.quarterTurns * 90f) }, true
        ).also { if (it !== bitmap) bitmap.recycle() }
        try {
            val coroutine = currentCoroutineContext()
            val format = if (page.grayscale == false) PngEncoder.formatFor(false, oriented.hasAlpha())
                else PngEncoder.format(oriented) { coroutine.ensureActive() }
            val base = page.name.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N}_-]"), "_").take(48).ifBlank { "MathSlice" }
            regions.mapIndexed { index, region ->
                coroutine.ensureActive()
                val name = String.format(Locale.ROOT, "%s_%s_%d_%s.png", base, region.label, System.currentTimeMillis(), newId().take(8))
                val result = try {
                    require(region.bounds.valid()) { "区域边界无效" }
                    val rect = region.bounds.pixels(oriented.width, oriented.height)
                    require(rect.width > 0 && rect.height > 0) { "区域为空" }
                    val uri = writePng(oriented, rect, format, name) { coroutine.ensureActive() }
                    ExportEntry(region.id, name, uri = uri.toString())
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    ExportEntry(region.id, name, error = error.message ?: "保存失败")
                }
                onResult(result)
                onProgress(Progress(index + 1, regions.size))
                result
            }
        } finally {
            oriented.recycle()
            if (oriented !== bitmap) bitmap.recycle()
        }
    } }

    private fun writePng(bitmap: Bitmap, rect: PixelBounds, format: PngEncoder.Format, name: String, checkCancelled: () -> Unit): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MathSlice")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)) { "无法创建相册图片" }
        val journalId = newId()
        try {
            check(journal.edit().putString(journalId, uri.toString()).commit()) { "保存日志写入失败" }
            requireNotNull(resolver.openOutputStream(uri, "w")).buffered(64 * 1024).use {
                PngEncoder.write(bitmap, rect, format, it, checkCancelled)
            }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1) { "发布到相册失败" }
            // A stale journal entry is harmless: recovery checks IS_PENDING before deleting.
            journal.edit().remove(journalId).apply()
            return uri
        } catch (error: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            journal.edit().remove(journalId).commit()
            throw error
        }
    }
}
