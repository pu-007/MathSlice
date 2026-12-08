package app.mathslice.mobile.media

import app.mathslice.mobile.core.model.ExportEntry

/** Per-region result of one batch export. */
data class ExportOutcome(val entries: List<ExportEntry>) {
    val saved get() = entries.count { it.uri != null && it.error == null }
    val failed get() = entries.count { it.error != null }
}
