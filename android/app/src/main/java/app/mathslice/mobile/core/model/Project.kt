package app.mathslice.mobile.core.model

import kotlin.math.roundToInt
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString()

/** Normalized page-space rectangle; all edges are fractions of the oriented original. */
data class Bounds(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    val width get() = right - left
    val height get() = bottom - top
    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom
    fun valid() = listOf(left, top, right, bottom).all { it.isFinite() && it in 0f..1f } && width > 0f && height > 0f
    fun pixels(width: Int, height: Int) = PixelBounds(
        (left * width).roundToInt(), (top * height).roundToInt(),
        (right * width).roundToInt(), (bottom * height).roundToInt()
    )
    fun intersect(other: Bounds) = Bounds(maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom))
}

data class PixelBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

data class Cut(val id: String = newId(), val position: Float)

data class Extraction(val id: String = newId(), val bounds: Bounds, val excluded: Boolean = false)

enum class EditMode { GRID, BOXES }

/** Grid cuts and independent boxes live side by side and are never converted into each other. */
data class Edit(
    val rows: List<Cut> = emptyList(), val cols: List<Cut> = emptyList(),
    val excluded: Set<String> = emptySet(), val crop: Bounds = Bounds(),
    val boxes: List<Extraction> = emptyList(), val mode: EditMode = EditMode.GRID,
    /** Quarter turns applied on top of the imported original; the original file never changes. */
    val rotation: Rotation = Rotation.NONE
)

data class Region(val id: String, val bounds: Bounds, val excluded: Boolean, val label: String)

data class ExportEntry(val id: String, val name: String, val uri: String? = null, val error: String? = null)

data class Page(
    val id: String = newId(), val name: String, val width: Int, val height: Int,
    val fingerprint: String, val createdAt: Long = System.currentTimeMillis(),
    val edit: Edit = Edit(), val revision: Long = 0, val trashedAt: Long? = null,
    val sourceUri: String? = null, val mediaUri: String? = null, val sourceTrashed: Boolean = false,
    /** True when the page arrived through a share/open intent rather than the in-app gallery picker. */
    val shared: Boolean = false,
    val exports: List<ExportEntry> = emptyList(), val exportRevision: Long = -1,
    /** Detected at import: true only when every sampled pixel is neutral gray. */
    val grayscale: Boolean? = null,
    /** The picker source and the MediaStore item were linked by the provider or by file identity. */
    val mediaUriVerified: Boolean = false
)

data class Preferences(
    val defaultRows: Int = 3,
    val autoTrash: Boolean = false,
    val introduced: Boolean = false,
    /**
     * What to do with the gallery original after importing. Only asked once; the answer is saved
     * here and can be changed in settings. Only picker imports apply it; shared files are untouched.
     */
    val deleteSource: Boolean = false,
    /** False until the user has been asked about deleting source files for the first time. */
    val deleteSourceAsked: Boolean = false
)

/** Project list plus the id the user last looked at; list order is the queue order. */
data class ProjectSnapshot(val pages: List<Page> = emptyList(), val selectedId: String? = null) {
    val active get() = pages.filter { it.trashedAt == null }
    val trash get() = pages.filter { it.trashedAt != null }
    fun page(id: String?) = pages.firstOrNull { it.id == id && it.trashedAt == null }
}
