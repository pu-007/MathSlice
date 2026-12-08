package app.mathslice.mobile

import app.mathslice.mobile.core.model.Preferences
import app.mathslice.mobile.data.intake.IntakeKind
import org.junit.Assert.*
import org.junit.Test

class IntakeKindTest {

    @Test fun pdfIsDetectedByMimeOrExtension() {
        assertEquals(IntakeKind.PDF, IntakeKind.of("application/pdf", "scan.pdf"))
        assertEquals(IntakeKind.PDF, IntakeKind.of(null, "扫描件.PDF"))
        // Providers sometimes report octet-stream; the extension must still win.
        assertEquals(IntakeKind.PDF, IntakeKind.of("application/octet-stream", "homework.pdf"))
    }

    @Test fun imagesAreDetectedAcrossCommonScanningFormats() {
        listOf(
            "image/jpeg" to "a.jpg",
            "image/png" to "a.png",
            "image/webp" to "a.webp",
            "image/heic" to "a.heic"
        ).forEach { (mime, name) -> assertEquals(name, IntakeKind.IMAGE, IntakeKind.of(mime, name)) }
        assertEquals(IntakeKind.IMAGE, IntakeKind.of(null, "IMG_0001.JPEG"))
    }

    @Test fun mimeWithParametersIsNormalized() {
        assertEquals(IntakeKind.PDF, IntakeKind.of("application/pdf; charset=binary", "x"))
        assertEquals(IntakeKind.IMAGE, IntakeKind.of("IMAGE/PNG", "x"))
    }

    @Test fun unsupportedAndMissingTypesAreNull() {
        assertNull(IntakeKind.of("text/plain", "notes.txt"))
        assertNull(IntakeKind.of(null, null))
        assertNull(IntakeKind.of("application/zip", "backup.mathslice"))
    }

    @Test fun deleteSourceIsOffByDefaultAndAsksFirst() {
        val defaults = Preferences()
        assertTrue("默认应在导入后单独询问", defaults.askDeleteSource)
        assertFalse("默认不删除源文件", defaults.deleteSource)
    }
}
