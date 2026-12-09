package app.mathslice.mobile.feature

import android.net.Uri
import app.mathslice.mobile.data.ProjectStore
import app.mathslice.mobile.data.intake.IntakeInspector
import app.mathslice.mobile.data.intake.IntakeStager
import app.mathslice.mobile.data.intake.SourceInfo
import app.mathslice.mobile.data.intake.StagedSource
import app.mathslice.mobile.core.model.Page
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Result of importing a batch of mixed images and PDFs. */
data class IntakeResult(
    val pages: List<Page>,
    val failures: List<String>,
    val sources: List<SourceInfo>,
    val skipped: List<String>
) {
    val importedCount get() = pages.size
}

/**
 * One import pipeline for every entry point: the in-app picker, the share sheet and "open with".
 *
 * Images are copied as-is. PDFs are rasterized page by page and then follow the exact same image
 * path, so a scanned multi-page PDF becomes several independent projects. Nothing is committed
 * until the whole batch has been staged, which means a broken PDF cannot leave half a document in
 * the queue.
 */
class IntakeActions(
    private val store: ProjectStore,
    val inspector: IntakeInspector,
    private val stager: IntakeStager
) {
    companion object {
        /** Documents above this page count are refused instead of silently flooding the queue. */
        const val MAX_IMPORTED_PAGES = 60

        fun create(store: ProjectStore): IntakeActions {
            val inspector = IntakeInspector(store.appContext())
            return IntakeActions(store, inspector, IntakeStager(inspector, store))
        }
    }

    fun inspect(uri: Uri): SourceInfo {
        inspector.persist(uri)
        return inspector.inspect(uri)
    }

    /**
     * Stages and commits every source. [progress] receives (done, total) across all pages.
     */
    suspend fun import(
        uris: List<Uri>,
        defaultRows: Int,
        linkSource: Boolean = true,
        shared: Boolean = !linkSource,
        progress: (Int, Int) -> Unit
    ): IntakeResult = withContext(Dispatchers.IO) {
        val distinct = uris.distinct()
        val infos = distinct.map(::inspect)
        val failures = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val staged = mutableListOf<Pair<SourceInfo, StagedSource>>()

        for (info in infos) {
            currentCoroutineContext().ensureActive()
            if (!info.readable) {
                failures += "${info.displayName}：${info.deleteBlockedReason ?: "无法读取"}"
                continue
            }
            val result = stager.stage(info)
            if (!result.usable) {
                failures += "${info.displayName}：${result.error ?: "解析失败"}"
                continue
            }
            staged += info to result
        }

        val totalPages = staged.sumOf { it.second.pages.size }
        if (totalPages > MAX_IMPORTED_PAGES) {
            return@withContext IntakeResult(
                emptyList(),
                failures + "本次共 $totalPages 页，超过 $MAX_IMPORTED_PAGES 页上限，请分批导入",
                emptyList(),
                skipped
            )
        }
        if (staged.isEmpty()) return@withContext IntakeResult(emptyList(), failures, emptyList(), skipped)

        val pages = mutableListOf<Page>()
        val usedSources = mutableListOf<SourceInfo>()
        var done = 0
        for ((info, result) in staged) {
            currentCoroutineContext().ensureActive()
            val outcome = stager.commit(result, defaultRows, linkSource, shared) { index, _ ->
                progress(done + index, totalPages)
            }
            done += result.pages.size
            pages += outcome.pages
            if (outcome.failures.isEmpty() && outcome.pages.isNotEmpty()) usedSources += info
            failures += outcome.failures
            if (outcome.pages.isEmpty()) skipped += info.displayName
        }
        IntakeResult(pages, failures, usedSources, skipped)
    }

    /** Returns null when the source was removed, or a human-readable reason it was kept. */
    suspend fun deleteSource(info: SourceInfo): String? = stager.deleteSource(info)
}
