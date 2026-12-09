package app.mathslice.mobile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.mathslice.mobile.core.model.*
import app.mathslice.mobile.data.ProjectStore
import app.mathslice.mobile.data.model.ModelRepository
import app.mathslice.mobile.data.model.Models
import app.mathslice.mobile.media.NativeExporter
import app.mathslice.mobile.media.PngEncoder
import app.mathslice.mobile.ocr.OcrEngine
import app.mathslice.mobile.ocr.RowSuggestion
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Device-level checks for storage, export pixels, orientation and the two-model OCR pipeline.
 * These run against the real Android MediaStore and ONNX Runtime, not fakes.
 */
@RunWith(AndroidJUnit4::class)
class NativePipelineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val testContext = instrumentation.context
    private lateinit var root: File
    private lateinit var store: ProjectStore
    private val exported = mutableListOf<Uri>()
    private val reports get() = File(context.filesDir, "native-validation").apply { mkdirs() }

    @Before fun setup() {
        root = File(context.cacheDir, "MathSliceTest-${newId()}")
        store = ProjectStore(context, root)
    }

    @After fun cleanup() {
        exported.forEach { context.contentResolver.delete(it, null, null) }
        root.deleteRecursively()
    }

    private fun fixture(): ByteArray {
        val bitmap = Bitmap.createBitmap(1200, 1800, Bitmap.Config.ARGB_8888)
        for (y in 0 until 1800) for (x in 0 until 1200) {
            bitmap.setPixel(x, y, if (y < 900) { if (x < 600) Color.RED else Color.GREEN } else { if (x < 600) Color.BLUE else Color.YELLOW })
        }
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    @Test fun persistenceDuplicatesTrashAndIndependentModes() = runBlocking {
        val data = fixture()
        val imported = store.importStream(ByteArrayInputStream(data), "MathSliceTest-persistence.png", 1)
        var edit = Geometry.addCut(imported.edit, false, imported.width)
        edit = Geometry.toggle(edit, Geometry.regions(edit).last().id)
        edit = edit.copy(boxes = listOf(Extraction(bounds = Bounds(.1f, .1f, .8f, .6f))), mode = EditMode.BOXES)
        val changed = imported.copy(edit = edit, revision = 2, trashedAt = 100L)
        store.save(changed)
        val reopened = ProjectStore(context, root)
        assertEquals(listOf(changed), reopened.load().pages)
        // A duplicate that only exists in the trash is restored in place instead of failing: the
        // user asked for the picture back, not for a recycle-bin error on the import screen.
        val restored = reopened.importStream(ByteArrayInputStream(data), "different-name.png")
        assertEquals(changed.id, restored.id)
        assertNull(restored.trashedAt)
        assertEquals(1, reopened.load().pages.size)
        // Duplicates of an active page are still rejected.
        try { reopened.importStream(ByteArrayInputStream(data), "duplicate.png"); fail("duplicate imported") } catch (_: IllegalArgumentException) { }
        reopened.save(changed.copy(trashedAt = null, revision = 3))
        assertEquals(edit, ProjectStore(context, root).load().pages.single().edit)
        try { reopened.remove(changed); fail("active page deleted") } catch (_: IllegalArgumentException) { }
        reopened.save(changed.copy(revision = 4))
        reopened.remove(changed)
        assertTrue(reopened.load().pages.isEmpty())
        assertFalse(reopened.original(changed).exists())
    }

    @Test fun grayscaleIsCachedAtImportAndUsedForExport() = runBlocking {
        val page = store.importStream(ByteArrayInputStream(fixture()), "MathSliceTest-grayscale.png", 1)
        assertEquals(false, page.grayscale)
        val mono = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
        for (y in 0 until 300) for (x in 0 until 200) { val v = (x + y) % 256; mono.setPixel(x, y, Color.rgb(v, v, v)) }
        val monoBytes = ByteArrayOutputStream().also { mono.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        mono.recycle()
        val monoPage = store.importStream(ByteArrayInputStream(monoBytes), "MathSliceTest-mono.png", 1)
        assertEquals(true, monoPage.grayscale)
        assertEquals(PngEncoder.Format.GRAY, PngEncoder.formatFor(monoPage.grayscale, false))
        assertEquals(PngEncoder.Format.RGB, PngEncoder.formatFor(page.grayscale, false))
    }

    @Test fun backupsRestoreTransactionallyAndRejectTraversalOrCorruption() = runBlocking {
        val page = store.importStream(ByteArrayInputStream(fixture()), "MathSliceTest-backup.png", 3)
        val changed = page.copy(edit = page.edit.copy(mode = EditMode.BOXES, boxes = listOf(Extraction(bounds = Bounds(.1f, .1f, .7f, .7f), excluded = true))), revision = 3)
        store.save(changed)
        val bytes = ByteArrayOutputStream().also { store.backup(it) }.toByteArray()
        val restored = ProjectStore(context, File(root, "restore-test"))
        assertEquals(1, restored.restore(ByteArrayInputStream(bytes)))
        assertEquals(changed.edit, restored.load().pages.single().edit)
        assertEquals(0, restored.restore(ByteArrayInputStream(bytes)))
        val malicious = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip -> zip.putNextEntry(ZipEntry("../outside.source")); zip.write(byteArrayOf(1)); zip.closeEntry() }
        }.toByteArray()
        try { restored.restore(ByteArrayInputStream(malicious)); fail("traversal accepted") } catch (_: IllegalArgumentException) { }
        assertEquals(1, restored.load().pages.size)
        val corrupt = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(JSONObject().put("schema", 1).put("pages", JSONArray().put(app.mathslice.mobile.data.ProjectCodec.encode(changed))).toString().toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("${changed.id}.source")); zip.write(byteArrayOf(1, 2, 3)); zip.closeEntry()
            }
        }.toByteArray()
        val empty = ProjectStore(context, File(root, "corrupt"))
        try { empty.restore(ByteArrayInputStream(corrupt)); fail("corrupt backup accepted") } catch (_: IllegalArgumentException) { }
        assertTrue(empty.load().pages.isEmpty())
    }

    @Test fun failedAtomicEditAndCorruptManifestPreserveOriginalData() = runBlocking {
        val page = store.importStream(ByteArrayInputStream(fixture()), "MathSliceTest-atomic.png", 3)
        val original = File(root, "projects.json").readBytes()
        // AtomicFile deletes an empty ".new" entry before writing, so the blocker must be
        // non-empty for the write to actually fail.
        val blocking = File(root, "projects.json.new").apply { check(mkdirs()) }
        check(File(blocking, "hold").run { writeText("x"); isFile })
        try { store.save(page.copy(revision = 1, edit = Edit())); fail("save unexpectedly succeeded") } catch (_: java.io.IOException) { }
        assertArrayEquals(original, File(root, "projects.json").readBytes())
        blocking.deleteRecursively()
        assertEquals(listOf(page), ProjectStore(context, root).load().pages)
        File(root, "projects.json").writeText("{broken")
        try { ProjectStore(context, root).load(); fail("corrupt manifest silently rebuilt") } catch (_: org.json.JSONException) { }
        assertEquals("{broken", File(root, "projects.json").readText())
        assertTrue(store.original(page).isFile)
        File(root, "projects.json").writeBytes(original)
    }

    @Test fun originalResolutionExportAndGalleryPublicationAreExact() = runBlocking {
        val page = store.importStream(ByteArrayInputStream(fixture()), "MathSliceTest-pixels.png", 1)
        val grid = Geometry.addCut(page.edit, false, page.width)
        val edit = Geometry.toggle(grid, Geometry.regions(grid).last().id)
        val changed = page.copy(edit = edit)
        val exporter = NativeExporter(context)
        val result = exporter.export(changed, store.original(page), Geometry.regions(edit).filterNot { it.excluded })
        assertEquals(3, result.size)
        assertTrue(result.all { it.error == null && it.uri != null })
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
        result.forEachIndexed { index, entry ->
            val uri = Uri.parse(entry.uri)
            exported += uri
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
            try {
                assertEquals(600, bitmap.width); assertEquals(900, bitmap.height)
                assertEquals(colors[index], bitmap.getPixel(300, 450))
            } finally { bitmap.recycle() }
            context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.IS_PENDING, MediaStore.Images.Media.MIME_TYPE), null, null, null)!!.use {
                assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)); assertEquals("image/png", it.getString(1))
            }
        }
        val invalid = exporter.export(page, store.original(page), listOf(Region("bad", Bounds(-1f, 0f, 1f, 1f), false, "invalid")))
        assertNotNull(invalid.single().error)
        assertNull(invalid.single().uri)
        val boxEdit = edit.copy(mode = EditMode.BOXES, boxes = listOf(Extraction(bounds = Bounds(.25f, .25f, .75f, .75f))))
        val boxResult = exporter.export(page.copy(edit = boxEdit), store.original(page), Geometry.regions(boxEdit)).single()
        exported += Uri.parse(boxResult.uri)
        val box = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, Uri.parse(boxResult.uri)))
        assertEquals(600, box.width); assertEquals(900, box.height); box.recycle()
        exporter.recoverPending()
    }

    @Test fun pendingRecoveryRemovesIncompleteButKeepsPublishedImages() = runBlocking {
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        fun create(pending: Int): Uri = resolver.insert(collection, android.content.ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "MathSliceTest-recovery-${newId()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MathSlice")
            put(MediaStore.Images.Media.IS_PENDING, pending)
        })!!
        val incomplete = create(1)
        val published = create(0)
        exported += published
        val journal = context.getSharedPreferences("mathslice-native-pending", Context.MODE_PRIVATE)
        assertTrue(journal.edit().putString("MathSliceTest-incomplete", incomplete.toString()).putString("MathSliceTest-published", published.toString()).commit())
        NativeExporter(context).recoverPending()
        resolver.query(incomplete, arrayOf(MediaStore.Images.Media._ID), null, null, null)!!.use { assertFalse(it.moveToFirst()) }
        resolver.query(published, arrayOf(MediaStore.Images.Media._ID), null, null, null)!!.use { assertTrue(it.moveToFirst()) }
        assertFalse(journal.contains("MathSliceTest-incomplete"))
        assertFalse(journal.contains("MathSliceTest-published"))
    }

    @Test fun cancelledBatchRetainsPublishedOutputAndNoPendingEntry() = runBlocking {
        val page = store.importStream(ByteArrayInputStream(fixture()), "MathSliceTest-cancel.png", 3)
        val completed = mutableListOf<ExportEntry>()
        try {
            NativeExporter(context).export(page, store.original(page), Geometry.regions(page.edit), onResult = { completed += it }) { progress ->
                if (progress.completed >= 1) throw kotlinx.coroutines.CancellationException("fixture cancelled")
            }
            fail("cancelled batch completed")
        } catch (_: kotlinx.coroutines.CancellationException) { }
        assertEquals(1, completed.size)
        assertNotNull(completed.single().uri)
        val uri = Uri.parse(completed.single().uri)
        exported += uri
        NativeExporter(context).recoverPending()
        context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.IS_PENDING), null, null, null)!!.use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        }
    }

    @Test fun streamingPngPreservesEveryPixelAndAlphaAndChecksCancellation() {
        val formats = JSONArray()
        for (kind in 0..2) {
            val bitmap = Bitmap.createBitmap(137, 211, Bitmap.Config.ARGB_8888)
            if (kind < 2) bitmap.setHasAlpha(false)
            for (y in 0 until 211) for (x in 0 until 137) {
                val gray = (x * 31 + y * 17) and 255
                bitmap.setPixel(x, y, if (kind == 0) Color.rgb(gray, gray, gray) else Color.argb(if (kind == 2) (x + y) and 255 else 255, gray, (x * 73) and 255, (y * 43) and 255))
            }
            val format = PngEncoder.format(bitmap)
            assertEquals(listOf(PngEncoder.Format.GRAY, PngEncoder.Format.RGB, PngEncoder.Format.RGBA)[kind], format)
            val rect = PixelBounds(7, 11, 130, 200)
            val data = ByteArrayOutputStream().also { PngEncoder.write(bitmap, rect, format, it) }.toByteArray()
            val decoded = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size)
            assertEquals(123, decoded.width); assertEquals(189, decoded.height)
            for (y in 0 until decoded.height) for (x in 0 until decoded.width) {
                assertEquals("$format:$x:$y", bitmap.getPixel(x + 7, y + 11), decoded.getPixel(x, y))
            }
            formats.put(JSONObject().put("format", format.name).put("checkedPixels", decoded.width * decoded.height).put("bytes", data.size))
            assertThrows(IllegalStateException::class.java) { PngEncoder.write(bitmap, rect, format, ByteArrayOutputStream()) { error("cancel") } }
            bitmap.recycle(); decoded.recycle()
        }
        File(reports, "png-pixels.json").writeText(formats.toString(2))
    }

    @Test fun exifOrientationsOneThroughEightPreservePreviewAndExportCoordinates() = runBlocking {
        val report = JSONArray()
        for (orientation in 1..8) {
            val source = Bitmap.createBitmap(120, 200, Bitmap.Config.ARGB_8888)
            source.eraseColor(Color.WHITE)
            for (y in 0 until 80) for (x in 0 until 50) source.setPixel(x, y, Color.RED)
            val file = File(root, "orientation-$orientation.jpg")
            file.outputStream().use { source.compress(Bitmap.CompressFormat.JPEG, 100, it) }
            source.recycle()
            ExifInterface(file.absolutePath).apply { setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString()); saveAttributes() }
            val page = file.inputStream().use { store.importStream(it, "MathSliceTest-exif-$orientation.jpg", 0) }
            assertEquals(if (orientation >= 5) 200 else 120, page.width)
            assertEquals(if (orientation >= 5) 120 else 200, page.height)
            val preview = store.preview(page)
            val original = ImageDecoder.decodeBitmap(ImageDecoder.createSource(store.original(page))) { d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
            assertEquals(original.width, preview.width); assertEquals(original.height, preview.height)
            assertEquals(original.getPixel(10, 10), preview.getPixel(10, 10))
            preview.recycle(); original.recycle()
            report.put(JSONObject().put("orientation", orientation).put("width", page.width).put("height", page.height))
        }
        File(reports, "exif.json").writeText(report.toString(2))
    }

    @Test fun sameSourcePerformanceComparisonAndRealWebpPages() = runBlocking {
        val cases = JSONArray()
        val exporter = NativeExporter(context)
        for (width in listOf(2000, 4000)) {
            val page = testContext.assets.open("benchmark-$width.jpg").use { store.importStream(it, "MathSliceTest-benchmark-$width.jpg", 3) }
            val times = mutableListOf<Double>()
            repeat(3) {
                val start = System.nanoTime()
                val result = exporter.export(page, store.original(page), Geometry.regions(page.edit))
                val elapsed = (System.nanoTime() - start) / 1_000_000_000.0
                assertEquals(4, result.size)
                assertTrue(result.all { it.uri != null && it.error == null })
                exported += result.map { Uri.parse(it.uri) }
                times += elapsed
            }
            cases.put(JSONObject().put("source", JSONArray(listOf(page.width, page.height)))
                .put("sourceBytes", store.original(page).length()).put("sourceSha256", page.fingerprint)
                .put("runsSeconds", JSONArray(times)).put("medianSeconds", times.sorted()[1]).put("regions", 4))
        }
        val samples = JSONArray()
        for (name in examples()) {
            val page = testContext.assets.open(name).use { store.importStream(it, name, 3) }
            val start = System.nanoTime()
            val result = exporter.export(page, store.original(page), Geometry.regions(page.edit))
            assertTrue(result.all { it.uri != null && it.error == null })
            exported += result.map { Uri.parse(it.uri) }
            samples.put(JSONObject().put("name", name).put("width", page.width).put("height", page.height)
                .put("grayscale", page.grayscale).put("exportSeconds", (System.nanoTime() - start) / 1_000_000_000.0))
        }
        File(reports, "performance.json").writeText(JSONObject()
            .put("device", android.os.Build.MODEL).put("api", android.os.Build.VERSION.SDK_INT)
            .put("cases", cases).put("examples", samples).toString(2))
    }

    @Test fun sameSourceImportPerformance() = runBlocking {
        val cases = JSONArray()
        for (width in listOf(2000, 4000)) {
            val times = mutableListOf<Double>()
            var previewBytes = 0L
            repeat(3) { run ->
                val imports = ProjectStore(context, File(root, "$width-$run"))
                val start = System.nanoTime()
                val page = testContext.assets.open("benchmark-$width.jpg").use { imports.importStream(it, "worksheet.jpg", 3) }
                times += (System.nanoTime() - start) / 1e9
                previewBytes = imports.previewFile(page).length()
            }
            cases.put(JSONObject().put("width", width).put("runsSeconds", JSONArray(times)).put("medianSeconds", times.sorted()[1]).put("previewBytes", previewBytes))
        }
        File(reports, "import-performance.json").writeText(cases.toString(2))
    }

    private fun examples() = testContext.assets.list("").orEmpty().filter { it.endsWith("-src.webp") }.also { assertTrue(it.isNotEmpty()) }

    @Test fun pinnedSmallModelsRunOfflineAndProduceAnchors() = runBlocking {
        val models = ModelRepository(context)
        // The harness seeds verified files; if they are absent this test self-skips instead of
        // silently downloading 30 MiB during a regression run.
        Models.all.forEach { spec ->
            val seeded = File(context.filesDir, "native-validation-${spec.key}.onnx")
            if (seeded.isFile && !models.available(spec)) seeded.copyTo(models.file(spec), overwrite = true)
        }
        Assume.assumeTrue("Seed ${Models.DetectorSmall.key} and ${Models.RecognizerSmall.key} to run OCR", models.available(Models.DetectorSmall) && models.available(Models.RecognizerSmall))
        val engine = OcrEngine(context, models)
        val report = JSONArray()
        try {
            for (name in examples()) {
                val page = testContext.assets.open(name).use { store.importStream(it, name, 3) }
                val bitmap = store.preview(page)
                val result = try { engine.analyze(bitmap, Bounds()) { } } finally { bitmap.recycle() }
                assertTrue("no boxes on $name", result.detectedBoxes > 0)
                assertTrue(result.rows.all { it.isFinite() && it > 0 && it < 1 })
                report.put(JSONObject().put("name", name)
                    .put("detectedBoxes", result.detectedBoxes)
                    .put("whitespaceRows", JSONArray(result.whitespaceRows))
                    .put("anchors", result.anchorCount)
                    .put("anchorSamples", JSONArray(result.anchorSamples))
                    .put("recognisedSamples", JSONArray(result.recognisedSamples))
                    .put("rows", JSONArray(result.rows))
                    .put("recognised", result.recognised)
                    .put("detectorTier", result.detectorTier)
                    .put("recognizerTier", result.recognizerTier)
                    .put("elapsedMs", result.elapsedMs))
            }
        } finally {
            engine.close()
        }
        File(reports, "ocr.json").writeText(JSONObject()
            .put("detector", Models.DetectorSmall.sha256).put("recognizer", Models.RecognizerSmall.sha256)
            .put("results", report).toString(2))
    }

    @Test fun modelDownloadResumesAndVerifiesOnDevice() = runBlocking {
        val spec = Models.RecognizerTiny
        val source = File(context.filesDir, "native-validation-${spec.key}.onnx")
        Assume.assumeTrue("Seed verified ${spec.key} model for on-device resume fixture", source.isFile)
        val models = ModelRepository(context, File(root, "download-model"))
        val partial = models.partial(spec)
        val prefix = spec.size - 262144
        source.inputStream().use { input ->
            partial.outputStream().use { output ->
                var remaining = prefix
                val buffer = ByteArray(65536)
                while (remaining > 0) {
                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    check(n > 0)
                    output.write(buffer, 0, n)
                    remaining -= n
                }
            }
        }
        var minimum = Long.MAX_VALUE
        val started = System.nanoTime()
        val ready = models.ensure(spec) { n, _ -> minimum = minOf(minimum, n) }
        assertEquals(spec.size, ready.length())
        assertTrue(minimum > prefix)
        assertEquals(spec.sha256, ready.inputStream().use { stream ->
            val hash = java.security.MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(65536)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                hash.update(buffer, 0, n)
            }
            hash.digest().joinToString("") { "%02x".format(it) }
        })
        assertEquals(ready, models.ensure(spec) { _, _ -> fail("cached model downloaded again") })
        File(reports, "model-download.json").writeText(JSONObject()
            .put("spec", spec.key).put("resumedFromBytes", prefix).put("finalBytes", ready.length())
            .put("sha256", spec.sha256).put("cachedOfflineReuse", true)
            .put("elapsedSeconds", (System.nanoTime() - started) / 1e9).toString(2))
        models.delete(spec)
        assertFalse(models.available(spec))
        assertFalse(partial.exists())
    }

    @Test fun rotationIsStoredAndAppliedToExportedPixels() = runBlocking {
        // Fixture is red/green over blue/yellow, so a quarter turn is observable in pixel data.
        val page = store.importStream(ByteArrayInputStream(fixture()), "MathSliceTest-rotation.png", 0)
        val rotated = app.mathslice.mobile.core.model.RotationMath.page(page, app.mathslice.mobile.core.model.Rotation.CLOCKWISE)
        val saved = page.copy(edit = rotated.edit, width = rotated.width, height = rotated.height, revision = 1)
        store.save(saved)
        assertEquals(1800, saved.width)
        assertEquals(1200, saved.height)
        // The preview must follow the stored rotation, not the raw file.
        val preview = store.preview(saved)
        try {
            assertEquals(1800, preview.width)
            assertEquals(1200, preview.height)
        } finally {
            preview.recycle()
        }
        val region = Geometry.regions(saved.edit).single()
        val entry = NativeExporter(context).export(saved, store.original(saved), listOf(region)).single()
        assertNull(entry.error)
        exported += Uri.parse(entry.uri)
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, Uri.parse(entry.uri))) { d, _, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        try {
            assertEquals(1800, decoded.width)
            assertEquals(1200, decoded.height)
            // Clockwise turn: the original top-left (red) lands top-right, and the original
            // bottom-left (blue) lands top-left.
            assertEquals(Color.RED, decoded.getPixel(decoded.width - 60, 60))
            assertEquals(Color.BLUE, decoded.getPixel(60, 60))
        } finally {
            decoded.recycle()
        }
        // Reload from disk: rotation has to survive the manifest.
        val reloaded = ProjectStore(context, root).load().pages.single()
        assertEquals(app.mathslice.mobile.core.model.Rotation.CLOCKWISE, reloaded.edit.rotation)
        assertEquals(1800, reloaded.width)
    }

    @Test fun sharedPdfRasterizesIntoIndependentPages() = runBlocking {
        // A scanned multi-page PDF must arrive as separate page images, not one blob.
        val info = app.mathslice.mobile.data.intake.PdfRasterizer(
            testContext.assets.open("pdf-3pages.pdf").use { stream ->
                File(context.cacheDir, "pdf-fixture-${newId()}.pdf").apply { outputStream().use { stream.copyTo(it) } }
            }
        ).use { pdf ->
            assertEquals(3, pdf.pageCount)
            val pages = (0 until pdf.pageCount).map { pdf.render(it) }
            pages.forEachIndexed { index, page ->
                assertEquals(index, page.index)
                assertTrue("page ${index + 1} bytes", page.bytes.size > 1024)
                // Rendered pages are upright A4-ish sheets, not thumbnails or rotated scans.
                assertTrue("page ${index + 1} size", page.width > 800 && page.height > page.width)
                val decoded = android.graphics.BitmapFactory.decodeByteArray(page.bytes, 0, page.bytes.size)
                try {
                    // Watermark text near the top means the page actually rendered, not just white.
                    val dark = (0 until minOf(240, decoded.height)).sumOf { y ->
                        (0 until decoded.width step 8).count { x -> decoded.getPixel(x, y) != android.graphics.Color.WHITE }
                    }
                    assertTrue("page ${index + 1} appears blank", dark > 20)
                } finally {
                    decoded.recycle()
                }
            }
            JSONObject().put("pages", pdf.pageCount).put("width", pages.first().width).put("height", pages.first().height)
        }
        File(reports, "pdf-pages.json").writeText(info.toString(2))
    }

    @Test fun imageAndPdfKindsComeFromMimeAndName() {
        assertEquals(app.mathslice.mobile.data.intake.IntakeKind.PDF, app.mathslice.mobile.data.intake.IntakeKind.of("application/pdf", "x"))
        assertEquals(app.mathslice.mobile.data.intake.IntakeKind.IMAGE, app.mathslice.mobile.data.intake.IntakeKind.of("image/png", "x.png"))
        assertNull(app.mathslice.mobile.data.intake.IntakeKind.of("text/plain", "x.txt"))
    }

    @Test fun everyCatalogueEntryMatchesItsPinnedContract() {
        val seen = mutableSetOf<String>()
        Models.all.forEach { spec ->
            assertTrue("duplicate key ${spec.key}", seen.add(spec.key))
            assertEquals(64, spec.sha256.length)
            assertTrue(spec.sha256.all { it in "0123456789abcdef" })
            assertTrue(spec.size > 0)
            assertTrue(spec.remoteUrl.startsWith("https://huggingface.co/PaddlePaddle/"))
            assertTrue("URL must pin its revision", spec.remoteUrl.contains("/resolve/${spec.revision}/"))
        }
    }
}
