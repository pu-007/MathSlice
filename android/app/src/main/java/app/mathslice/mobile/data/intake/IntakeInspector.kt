package app.mathslice.mobile.data.intake

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.MediaStore
import java.io.File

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
        val mediaUri = (if (uri.authority == MediaStore.AUTHORITY) uri else
            runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull())
            ?: if (kind == IntakeKind.IMAGE) findInMediaStore(name, size) else null
        val reason = when {
            !readable -> "无法读取来源，可能已被移动或授权已失效"
            uri.scheme == "file" -> "本地文件无法通过系统授权删除"
            !writable && mediaUri == null -> "来源应用不支持授权删除原文件"
            else -> null
        }
        return SourceInfo(uri, name, mime, kind, size, deletable = readable && reason == null, readable = readable, deleteBlockedReason = reason, mediaUri = mediaUri)
    }

    /**
     * Fallback when the provider has no direct MediaStore mapping: a unique image with the same
     * name and size is treated as the original. Needs photo read access; otherwise returns null.
     */
    private fun findInMediaStore(name: String, size: Long): Uri? = runCatching {
        if (size <= 0) return@runCatching null
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        resolver.query(
            collection,
            arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND ${MediaStore.Images.Media.SIZE} = ?",
            arrayOf(name, size.toString()),
            null
        )?.use { cursor ->
            if (cursor.count == 1 && cursor.moveToFirst()) android.content.ContentUris.withAppendedId(collection, cursor.getLong(0)) else null
        }
    }.getOrNull()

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

    fun copyToCache(uri: Uri, name: String): File {
        val safe = name.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").take(64).ifBlank { "shared" }
        val target = File(context.cacheDir, "intake-${System.nanoTime()}-$safe")
        requireNotNull(resolver.openInputStream(uri)) { "无法打开来源文件" }.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target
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
