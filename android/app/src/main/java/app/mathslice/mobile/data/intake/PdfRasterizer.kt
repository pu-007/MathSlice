package app.mathslice.mobile.data.intake

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File

/** One rendered PDF page, as JPEG bytes ready for the normal image import path. */
data class PdfPage(val index: Int, val bytes: ByteArray, val width: Int, val height: Int) {
    val name: String get() = "第 ${index + 1} 页"
}

/**
 * Rasterizes a PDF into page images with the platform [PdfRenderer].
 *
 * Scanned worksheets are usually one page per sheet, so pages become independent projects that the
 * existing grid/box editor already understands. Rendering is capped so a 30-page document cannot
 * exhaust memory: pages are produced one at a time and JPEG-encoded immediately.
 */
class PdfRasterizer(
    file: File,
    /** Longest output side in pixels; 2200 keeps A4 text sharp enough for slicing. */
    private val maxSide: Int = 2200
) : Closeable {
    private val descriptor: ParcelFileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(descriptor)

    val pageCount: Int get() = renderer.pageCount

    fun render(index: Int, quality: Int = 92): PdfPage {
        require(index in 0 until pageCount) { "PDF 页码超出范围" }
        renderer.openPage(index).use { page ->
            val scale = minOf(1f, maxSide.toFloat() / maxOf(page.width, page.height))
            val width = (page.width * scale).toInt().coerceAtLeast(1)
            val height = (page.height * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                // PdfRenderer leaves untouched pixels transparent, which reads as black; fill white.
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val output = ByteArrayOutputStream()
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) { "PDF 页面编码失败" }
                return PdfPage(index, output.toByteArray(), width, height)
            } finally {
                bitmap.recycle()
            }
        }
    }

    override fun close() {
        runCatching { renderer.close() }
        runCatching { descriptor.close() }
    }
}
