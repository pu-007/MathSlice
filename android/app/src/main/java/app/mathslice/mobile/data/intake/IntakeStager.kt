package app.mathslice.mobile.data.intake

import app.mathslice.mobile.core.model.Page
import app.mathslice.mobile.data.ProjectStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

data class StagedSource(val info: SourceInfo, val pages: List<StagedPage>, val error: String? = null) {
    val usable get() = error == null && pages.isNotEmpty()
}

data class StagedPage(val name: String, val file: File, val width: Int, val height: Int)

/** Stages source files on disk so a multi-page import does not retain image bytes in the heap. */
class IntakeStager(private val inspector: IntakeInspector, private val store: ProjectStore) {
    companion object {
        const val MAX_PDF_PAGES = 40
    }

    suspend fun stage(info: SourceInfo, directory: File, remaining: Int): StagedSource {
        val files = mutableListOf<File>()
        try {
            val pages = when (info.kind) {
                IntakeKind.IMAGE -> {
                    if (remaining < 1) throw PageLimitExceeded()
                    val file = inspector.copyToCache(info.uri, directory, ProjectStore.MAX_SOURCE_BYTES).also(files::add)
                    val bounds = ImageBounds.probe(file) ?: error("图片无法解码")
                    listOf(StagedPage(info.displayName, file, bounds.first, bounds.second))
                }
                IntakeKind.PDF -> {
                    val source = inspector.copyToCache(info.uri, directory, ProjectStore.MAX_ARCHIVE_BYTES).also(files::add)
                    PdfRasterizer(source).use { pdf ->
                        require(pdf.pageCount in 1..MAX_PDF_PAGES) { "PDF 页数必须在 1 至 $MAX_PDF_PAGES 页之间" }
                        if (pdf.pageCount > remaining) throw PageLimitExceeded()
                        buildList {
                            for (index in 0 until pdf.pageCount) {
                                currentCoroutineContext().ensureActive()
                                val rendered = pdf.render(index)
                                val target = File.createTempFile("rendered", ".jpg", directory).also(files::add)
                                target.writeBytes(rendered.bytes)
                                add(StagedPage("${info.displayName.substringBeforeLast('.')}-${index + 1}.jpg", target, rendered.width, rendered.height))
                            }
                        }
                    }
                }
            }
            val retained = pages.map { it.file }.toSet()
            files.filterNot { it in retained }.forEach(File::delete)
            return StagedSource(info, pages)
        } catch (limit: PageLimitExceeded) {
            files.forEach(File::delete)
            throw limit
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            files.forEach(File::delete)
            throw cancelled
        } catch (error: Exception) {
            files.forEach(File::delete)
            return StagedSource(info, emptyList(), "解析失败：${error.message ?: "未知错误"}")
        }
    }

    suspend fun commit(staged: StagedSource, defaultRows: Int, linkSource: Boolean = true, shared: Boolean = false,
                       progress: (Int, Int) -> Unit): ImportOutcome = withContext(Dispatchers.IO) {
        val imported = mutableListOf<Page>()
        val failures = mutableListOf<String>()
        try {
            staged.pages.forEachIndexed { index, page ->
                currentCoroutineContext().ensureActive()
                progress(index + 1, staged.pages.size)
                runCatching {
                    val directImage = staged.info.kind == IntakeKind.IMAGE && staged.pages.size == 1
                    FileInputStream(page.file).use { input ->
                        store.importStream(input, page.name, defaultRows, staged.info.uri.toString(),
                            if (directImage && linkSource) staged.info.mediaUri?.toString() else null, shared)
                    }
                }.onSuccess(imported::add).onFailure { failures += "${page.name}：${it.message ?: "导入失败"}" }
            }
            ImportOutcome(imported, failures)
        } finally {
            staged.pages.forEach { it.file.delete() }
        }
    }

    suspend fun deleteSource(info: SourceInfo): String? = withContext(Dispatchers.IO) {
        if (!info.deletable) info.deleteBlockedReason ?: "来源应用不允许删除" else inspector.delete(info.uri)
    }
}

data class ImportOutcome(val pages: List<Page>, val failures: List<String>)
class PageLimitExceeded : Exception()

object ImageBounds {
    fun probe(file: File): Pair<Int, Int>? {
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, options)
        return if (options.outWidth > 0 && options.outHeight > 0) options.outWidth to options.outHeight else null
    }
}
