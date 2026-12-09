package app.mathslice.mobile.data.intake

import app.mathslice.mobile.core.model.Page
import app.mathslice.mobile.data.ProjectStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File

/** Outcome of staging a shared document, before anything is committed to the project list. */
data class StagedSource(
    val info: SourceInfo,
    /** Rendered or original images in import order. */
    val pages: List<StagedPage>,
    /** Fatal reason the document could not be read; pages is empty when set. */
    val error: String? = null
) {
    val usable get() = error == null && pages.isNotEmpty()
}

data class StagedPage(val name: String, val bytes: ByteArray, val width: Int, val height: Int)

/**
 * Turns a shared URI into staged page images. Nothing is written to the project list here, so the
 * import screen can show what it found and ask about the source file first.
 */
class IntakeStager(
    private val inspector: IntakeInspector,
    private val store: ProjectStore
) {
    private companion object {
        /** Guard against a single PDF exploding into hundreds of projects. */
        const val MAX_PDF_PAGES = 40
    }

    /** Inspects and rasterizes [uri]; nothing is added to the project list here. */
    suspend fun stage(uri: android.net.Uri): StagedSource = stage(inspector.inspect(uri))

    /** Same as [stage], for callers that already inspected the source. */
    suspend fun stage(info: SourceInfo): StagedSource = withContext(Dispatchers.IO) {
        if (!info.readable) return@withContext StagedSource(info, emptyList(), info.deleteBlockedReason ?: "来源无法读取")
        runCatching {
            when (info.kind) {
                IntakeKind.IMAGE -> StagedSource(info, listOf(imagePage(info)))
                IntakeKind.PDF -> pdfPages(info)
            }
        }.getOrElse { error ->
            StagedSource(info, emptyList(), "解析失败：${error.message ?: "未知错误"}")
        }
    }

    private fun imagePage(info: SourceInfo): StagedPage {
        val bytes = requireNotNull(inspector.copyToCache(info.uri, info.displayName)).readBytes()
        val bounds = ImageBounds.probe(bytes) ?: throw IllegalArgumentException("图片无法解码")
        return StagedPage(info.displayName, bytes, bounds.first, bounds.second)
    }

    private suspend fun pdfPages(info: SourceInfo): StagedSource {
        val cached = inspector.copyToCache(info.uri, info.displayName)
        return try {
            PdfRasterizer(cached).use { pdf ->
                val count = pdf.pageCount
                require(count > 0) { "PDF 没有页面" }
                require(count <= MAX_PDF_PAGES) { "PDF 有 $count 页，超过 $MAX_PDF_PAGES 页上限，请拆分后再导入" }
                val pages = mutableListOf<StagedPage>()
                for (index in 0 until count) {
                    currentCoroutineContext().ensureActive()
                    val rendered = pdf.render(index)
                    pages += StagedPage("${info.displayName.substringBeforeLast('.')}-${index + 1}.jpg", rendered.bytes, rendered.width, rendered.height)
                }
                StagedSource(info, pages)
            }
        } finally {
            cached.delete()
        }
    }

    /**
     * Commits staged pages through the same store path the picker uses, so identical images are
     * still deduplicated and every page keeps atomic manifest semantics.
     */
    suspend fun commit(
        staged: StagedSource,
        defaultRows: Int,
        linkSource: Boolean = true,
        shared: Boolean = false,
        progress: (Int, Int) -> Unit
    ): ImportOutcome = withContext(Dispatchers.IO) {
        val imported = mutableListOf<Page>()
        val failures = mutableListOf<String>()
        val info = staged.info
        staged.pages.forEachIndexed { index, page ->
            progress(index + 1, staged.pages.size)
            runCatching {
                // Only a single-image source maps one-to-one onto a gallery item. A PDF (or a page
                // rendered from one) has no MediaStore entry of its own, so it must not inherit the
                // PDF's URI: trashing it would delete the whole document instead of one page.
                val directImage = info.kind == IntakeKind.IMAGE && staged.pages.size == 1
                // Only a gallery pick is linked to its original, so deleting the image in the app also
                // removes the album copy. A shared file belongs to the sending app and is never touched.
                val media = if (directImage && linkSource) info.mediaUri else null
                store.importStream(
                    ByteArrayInputStream(page.bytes),
                    page.name,
                    defaultRows,
                    sourceUri = info.uri.toString(),
                    mediaUri = media?.toString(),
                    shared = shared
                )
            }.onSuccess { imported += it }
                .onFailure { failures += "${page.name}：${it.message ?: "导入失败"}" }
        }
        ImportOutcome(imported, failures)
    }

    suspend fun deleteSource(info: SourceInfo): String? = withContext(Dispatchers.IO) {
        if (!info.deletable) return@withContext info.deleteBlockedReason ?: "来源应用不允许删除"
        inspector.delete(info.uri)
    }
}

data class ImportOutcome(val pages: List<Page>, val failures: List<String>)

/** Minimal bounds probe that does not keep a decoded bitmap alive. */
object ImageBounds {
    fun probe(bytes: ByteArray): Pair<Int, Int>? {
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return if (options.outWidth > 0 && options.outHeight > 0) options.outWidth to options.outHeight else null
    }
}
