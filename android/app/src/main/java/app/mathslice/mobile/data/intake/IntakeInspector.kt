package app.mathslice.mobile.data.intake

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import java.io.File
import kotlinx.coroutines.ensureActive

/** What an incoming document is, decided from its MIME type and display name. */
enum class IntakeKind(val mimePrefixes: List<String>, val extensions: List<String>) {
    PDF(listOf("application/pdf"), listOf("pdf")),
    IMAGE(
        listOf("image/jpeg", "image/png", "image/webp", "image/jpg", "image/heic", "image/heif"),
        listOf("jpg", "jpeg", "png", "webp", "heic", "heif")
    );

    companion object {
        fun of(mimeType: String?, displayName: String?): IntakeKind? {
            val mime = mimeType?.lowercase()?.substringBefore(';')?.trim().orEmpty()
            val extension = displayName?.substringAfterLast('.', "")?.lowercase().orEmpty()
            return entries.firstOrNull { kind ->
                kind.mimePrefixes.any { mime == it } || (extension.isNotEmpty() && extension in kind.extensions)
            }
        }
    }
}

/** Facts about one shared URI, gathered before importing anything. */
data class SourceInfo(
    val uri: Uri,
    val displayName: String,
    val mimeType: String?,
    val kind: IntakeKind,
    val sizeBytes: Long,
    /** True when the system can be asked to delete this original. */
    val deletable: Boolean,
    /** True when the file is still present and readable. */
    val readable: Boolean,
    /** Reason the source cannot be removed, shown verbatim in the UI. */
    val deleteBlockedReason: String? = null,
    val mediaUri: Uri? = null
) {
    val sizeLabel: String get() = when {
        sizeBytes <= 0 -> "大小未知"
        sizeBytes < 1024 * 1024 -> "${sizeBytes / 1024} KiB"
        else -> "%.1f MiB".format(sizeBytes / 1024.0 / 1024.0)
    }
}

/**
 * Inspects shared documents without copying them. This is what lets the import screen tell the
 * user, before any work happens, whether the file is usable and whether deleting the source is
 * even possible.
 */
class IntakeInspector(private val context: Context) {
    private val resolver: ContentResolver get() = context.contentResolver

    fun inspect(uri: Uri, linkSource: Boolean = true): SourceInfo {
        var name = "共享文件"
        var size = -1L
        query(uri)?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.stringOrNull(OpenableColumns.DISPLAY_NAME)?.let { name = it }
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    size = cursor.getLong(sizeIndex)
                }
            }
        }
        val mime = resolver.getType(uri)
        val kind = IntakeKind.of(mime, name) ?: IntakeKind.IMAGE
        val readable = runCatching { resolver.openInputStream(uri)?.use { true } ?: false }.getOrDefault(false)
        val mediaUri = if (readable && linkSource && kind == IntakeKind.IMAGE) {
            mappedMediaItem(uri) ?: matchingLocalImage(uri, name, size)
        } else null
        val reason = when {
            !readable -> "无法读取来源，可能已被移动或授权已失效"
            uri.scheme == "file" -> "本地文件无法通过系统授权删除"
            mediaUri == null -> "未关联相册原图"
            else -> null
        }
        return SourceInfo(uri, name, mime, kind, size, deletable = readable && reason == null, readable = readable, deleteBlockedReason = reason, mediaUri = mediaUri)
    }

    /** Provider mappings can identify an item even after the original document has been trashed. */
    fun mappedMediaItem(uri: Uri): Uri? {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
        val parts = uri.pathSegments
        val collection = parts.drop(1).dropLast(1)
        if (uri.authority == MediaStore.AUTHORITY && parts.lastOrNull()?.toLongOrNull() != null &&
            collection in listOf(listOf("images", "media"), listOf("file"), listOf("downloads"))) return uri

        val mapped = runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
        if (mapped != null) return mapped
        // DocumentsUI's Images root exposes MediaDocumentsProvider's image:<MediaStore row id>.
        if (uri.authority == "com.android.providers.media.documents" && DocumentsContract.isDocumentUri(context, uri)) {
            val document = DocumentsContract.getDocumentId(uri)
            if (document.startsWith("image:")) {
                val id = document.substringAfter(':').toLongOrNull()
                if (id != null && id > 0) return ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            }
        }

        return null
    }

    /** File providers sometimes expose the same regular file under their own content URI. */
    private fun matchingLocalImage(uri: Uri, name: String, size: Long): Uri? {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || size <= 0) return null
        return runCatching {
            resolver.openFileDescriptor(uri, "r")?.use { source ->
                val stat = Os.fstat(source.fileDescriptor)
                if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_ino == 0L) return@runCatching null
                resolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Images.Media._ID, MediaStore.MediaColumns.VOLUME_NAME),
                    "${OpenableColumns.DISPLAY_NAME} = ? AND ${OpenableColumns.SIZE} = ?",
                    arrayOf(name, size.toString()), null
                )?.use { rows ->
                    if (rows.count != 1 || !rows.moveToFirst()) return@runCatching null
                    val images = MediaStore.Images.Media.getContentUri(rows.getString(1))
                    val item = ContentUris.withAppendedId(images, rows.getLong(0))
                    resolver.openFileDescriptor(item, "r")?.use { candidate ->
                        val other = Os.fstat(candidate.fileDescriptor)
                        item.takeIf { stat.st_dev == other.st_dev && stat.st_ino == other.st_ino }
                    }
                }
            }
        }.getOrNull()
    }

    /** Permanent grants are only possible for documents the picker handed us. */
    fun persist(uri: Uri) {
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /**
     * Deletes the source document when the provider allows it. Returns null on success, or a
     * human-readable reason the file was kept.
     */
    fun delete(uri: Uri): String? = runCatching {
        val removed = resolver.delete(uri, null, null)
        if (removed > 0) null else "来源应用拒绝删除，文件已保留"
    }.getOrElse { "来源应用拒绝删除，文件已保留（${it.message ?: "未知原因"}）" }

    suspend fun copyToCache(uri: Uri, directory: File, limit: Long): File {
        val target = File.createTempFile("source", null, directory)
        try {
            requireNotNull(resolver.openInputStream(uri)) { "无法打开来源文件" }.use { input ->
                target.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    require(total <= limit) { "文件超过暂存大小限制" }
                    output.write(buffer, 0, n)
                }
                }
            }
            return target
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
    }

    private fun query(uri: Uri): Cursor? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
    }.getOrNull()

    private fun Cursor.stringOrNull(column: String): String? {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getString(index) else null
    }
}
