package app.mathslice.mobile.media

import android.graphics.Bitmap
import app.mathslice.mobile.core.model.PixelBounds
import java.io.DataOutputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * Lossless, row-streamed PNG writer.
 *
 * Each row of the requested rectangle is read directly from the decoded source bitmap, so a crop
 * never allocates a region-sized bitmap. The color type is decided by the caller (cached at import)
 * instead of rescanning the whole image here.
 */
object PngEncoder {
    enum class Format(val channels: Int, val colorType: Int) { GRAY(1, 0), RGB(3, 2), RGBA(4, 6) }

    fun formatFor(grayscale: Boolean?, hasAlpha: Boolean): Format = when {
        hasAlpha -> Format.RGBA
        grayscale == false -> Format.RGB
        else -> Format.GRAY
    }

    /** Kept for callers that have no cached color information (tests, restores). */
    fun format(bitmap: Bitmap, checkCancelled: () -> Unit = {}): Format {
        if (bitmap.hasAlpha()) return Format.RGBA
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            checkCancelled()
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            for (pixel in row) if ((pixel and 255) != ((pixel ushr 8) and 255) || (pixel and 255) != ((pixel ushr 16) and 255)) return Format.RGB
        }
        return Format.GRAY
    }

    fun write(bitmap: Bitmap, rect: PixelBounds, format: Format, output: OutputStream, checkCancelled: () -> Unit = {}) {
        require(rect.left >= 0 && rect.top >= 0 && rect.right <= bitmap.width && rect.bottom <= bitmap.height && rect.width > 0 && rect.height > 0)
        val stream = DataOutputStream(output)
        stream.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
        val header = java.io.ByteArrayOutputStream(13)
        DataOutputStream(header).apply {
            writeInt(rect.width); writeInt(rect.height); writeByte(8); writeByte(format.colorType); writeByte(0); writeByte(0); writeByte(0)
        }
        chunk(stream, "IHDR", header.toByteArray(), 13)
        val idat = IdatStream(stream)
        val deflater = Deflater(Deflater.BEST_SPEED)
        try {
            val compressed = DeflaterOutputStream(idat, deflater, 64 * 1024)
            val pixels = IntArray(rect.width)
            val row = ByteArray(1 + rect.width * format.channels)
            // SUB filter is cheap and preserves high-frequency scan detail exactly.
            row[0] = 1
            for (y in rect.top until rect.bottom) {
                checkCancelled()
                bitmap.getPixels(pixels, 0, rect.width, rect.left, y, rect.width, 1)
                var offset = 1
                var previousR = 0
                var previousG = 0
                var previousB = 0
                var previousA = 0
                for (pixel in pixels) {
                    val r = (pixel ushr 16) and 255
                    row[offset++] = (r - previousR).toByte(); previousR = r
                    if (format != Format.GRAY) {
                        val g = (pixel ushr 8) and 255
                        val b = pixel and 255
                        row[offset++] = (g - previousG).toByte(); previousG = g
                        row[offset++] = (b - previousB).toByte(); previousB = b
                        if (format == Format.RGBA) {
                            val a = pixel ushr 24
                            row[offset++] = (a - previousA).toByte(); previousA = a
                        }
                    }
                }
                compressed.write(row)
            }
            compressed.finish()
            idat.finish()
        } finally {
            deflater.end()
        }
        chunk(stream, "IEND", byteArrayOf(), 0)
        stream.flush()
    }

    private fun chunk(output: DataOutputStream, type: String, bytes: ByteArray, count: Int) {
        val name = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply { update(name); update(bytes, 0, count) }
        output.writeInt(count); output.write(name); output.write(bytes, 0, count); output.writeInt(crc.value.toInt())
    }

    private class IdatStream(private val output: DataOutputStream) : OutputStream() {
        private val buffer = ByteArray(64 * 1024)
        private var count = 0
        override fun write(value: Int) {
            buffer[count++] = value.toByte()
            if (count == buffer.size) finish()
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            var start = offset
            var remaining = length
            while (remaining > 0) {
                val n = minOf(remaining, buffer.size - count)
                bytes.copyInto(buffer, count, start, start + n)
                count += n; start += n; remaining -= n
                if (count == buffer.size) finish()
            }
        }
        fun finish() {
            if (count > 0) {
                chunk(output, "IDAT", buffer, count); count = 0
            }
        }
    }
}
