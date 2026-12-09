package app.mathslice.mobile.data.intake

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.MediaStore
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
    /** True when the URI actually grants write access, which is required for deletion. */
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

    fun inspect(uri: Uri, reportedFlags: Int? = null): SourceInfo {
        var name = "共享文件"
        var size = -1L
        query(uri)?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.stringOrNull(OpenableColumns.DISPLAY_NAME)?.let { name = it }
                if (!cursor.isNull(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE))) {
                    size = cursor.getLong(cursor.getColumnIndexOrThrow(OpenableColumns.SIZE))
                }
            }
        }
        val mime = resolver.getType(uri)
        val kind = IntakeKind.of(mime, name) ?: IntakeKind.IMAGE
        val flags = reportedFlags ?: grantedFlags(uri)
        val readable = runCatching { resolver.openInputStream(uri)?.use { true } ?: false }.getOrDefault(false)
        val writable = flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0
        val mediaUri = if (kind == IntakeKind.IMAGE) galleryUri(context, uri) else null
        val reason = when {
            !readable -> "无法读取来源，可能已被移动或授权已失效"
            uri.scheme == "file" -> "本地文件无法通过系统授权删除"
            mediaUri == null -> "未关联相册原图"
            else -> null
        }
        return SourceInfo(uri, name, mime, kind, size, deletable = readable && reason == null, readable = readable, deleteBlockedReason = reason, mediaUri = mediaUri)
    }

    companion object {
        fun galleryUri(context: Context, uri: Uri): Uri? = runCatching {
            if (uri.authority == MediaStore.AUTHORITY) uri else MediaStore.getMediaUri(context, uri)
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

    private fun grantedFlags(uri: Uri): Int =
        runCatching { context.contentResolver.persistedUriPermissions.firstOrNull { it.uri == uri } }
            .getOrNull()
            ?.let { if (it.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0 } ?: 0

    private fun query(uri: Uri): Cursor? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
    }.getOrNull()

    private fun Cursor.stringOrNull(column: String): String? {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getString(index) else null
    }
}
