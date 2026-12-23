package com.dhivalabs.aquascan.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NativeScanEngineTest {
    private val engine = NativeScanEngine()
    private val outDir = File(System.getProperty("aquascan.testOutput") ?: "build/test-output").apply { mkdirs() }

    // A photo of a page lying on a dark table: rotated quad, text-like bars.
    private val truth = Quad(Point(420f, 90f), Point(1350f, 260f), Point(1180f, 1130f), Point(250f, 960f))

    private fun photo(channels: Int = 3, w: Int = 1600, h: Int = 1200): ScanImage {
        val px = ByteArray(w * h * channels)
        val c = truth.corners
        fun inside(x: Float, y: Float): Boolean {
            var sign = 0
            for (i in 0 until 4) {
                val a = c[i]
                val b = c[(i + 1) % 4]
                val cr = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
                val s = if (cr > 0) 1 else if (cr < 0) -1 else 0
                if (s == 0) continue
                if (sign == 0) sign = s else if (s != sign) return false
            }
            return true
        }
        for (y in 0 until h) for (x in 0 until w) {
            val v = if (inside(x + 0.5f, y + 0.5f)) {
                if ((y / 18) % 3 == 0 && (x / 40) % 4 != 3) 40 else 232
            } else {
                70 + ((x / 7 + y / 5) % 9)
            }
            for (ch in 0 until channels) px[(y * w + x) * channels + ch] = (if (ch == 3) 255 else v).toByte()
        }
        return ScanImage(w, h, channels, px)
    }

    private fun cornerError(a: Quad, b: Quad, w: Int, h: Int): Float =
        a.corners.zip(b.corners).maxOf { (p, q) -> hypot(p.x - q.x, p.y - q.y) } / hypot(w.toFloat(), h.toFloat())

    @Test
    fun versionIsReported() {
        assertTrue(engine.version.isNotBlank())
    }

    @Test
    fun detectsPageInPhoto() {
        val d = assertNotNull(engine.detect(photo()))
        val err = cornerError(d.quad, truth, 1600, 1200)
        println("detect: corner error ${"%.3f".format(err * 100)}% of diagonal, confidence ${d.confidence}")
        assertTrue(err < 0.01f, "corner error $err")
    }

    @Test
    fun previewDetectionMapsBackToFullSize() {
        val d = assertNotNull(engine.detectOnPreview(photo(), previewSize = 400))
        assertTrue(cornerError(d.quad, truth, 1600, 1200) < 0.015f)
    }

    @Test
    fun detectsFromDirectRgbaBufferWithPaddedRows() {
        val img = photo(channels = 4)
        val stride = img.width * 4 + 32
        val buf = ByteBuffer.allocateDirect(stride * img.height)
        for (y in 0 until img.height) {
            buf.position(y * stride)
            buf.put(img.pixels, y * img.width * 4, img.width * 4)
        }
        val d = assertNotNull(engine.detect(buf, img.width, img.height, 4, stride))
        assertTrue(cornerError(d.quad, truth, 1600, 1200) < 0.01f)
    }

    @Test
    fun blankFrameHasNoPage() {
        val w = 640
        val h = 480
        assertNull(engine.detect(ScanImage(w, h, 1, ByteArray(w * h) { 90 })))
    }

    @Test
    fun documentExportsToPdf() {
        val original = photo()
        val quad = assertNotNull(engine.detect(original)).quad.toRelative(original.width, original.height)
        val doc = ScanDocument("Lab record")
        doc.add(Page("1", "a", PageEdit(crop = quad, filter = ScanFilter.BLACK_WHITE)))
        doc.add(Page("2", "a", PageEdit(crop = quad, rotation = 1, filter = ScanFilter.ENHANCE)))
        doc.duplicate("1", "3")
        doc.setFilter(setOf("3"), ScanFilter.GRAYSCALE)

        val out = File(outDir, "export.pdf")
        var progress = 0
        engine.exportPdf(doc, out.path, loadOriginal = { original }, onProgress = { done, _ -> progress = done })
        assertEquals(3, progress)
        val bytes = out.readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        assertTrue(text.startsWith("%PDF-1.7"))
        assertTrue(text.trimEnd().endsWith("%%EOF"))
        assertTrue(text.contains("/Count 3"))
        assertTrue(text.contains("/Title (Lab record)"))
        assertTrue(text.contains("/BitsPerComponent 1"))  // the black-and-white page
        assertTrue(text.contains("/DCTDecode"))           // the color and gray pages
        println("export: 3 pages, ${bytes.size / 1024} KB")
    }

    /** How Android saves: into a file that has no name any more, then read back through a second descriptor. */
    @Test
    fun documentExportsToANamelessFile() {
        if (!File("/proc/self/fd").isDirectory) return println("    SKIP: needs /proc")
        val file = File.createTempFile("scratch", null, outDir)
        RandomAccessFile(file, "rw").use { write ->
            RandomAccessFile(file, "r").use { read ->
                // Java has no public way to get the number of a descriptor.
                val fd = File("/proc/self/fd").listFiles()!!.filter { runCatching { it.canonicalPath }.getOrNull() == file.canonicalPath }
                    .minOf { it.name.toInt() }
                assertTrue(file.delete())
                engine.exportPages(listOf(Page("1", "a"), Page("2", "a")), engine.openPdf(fd), loadOriginal = { photo(w = 400, h = 300) })
                val text = String(ByteArray(read.length().toInt()).also { read.readFully(it) }, Charsets.ISO_8859_1)
                assertTrue(text.startsWith("%PDF-1.7") && text.trimEnd().endsWith("%%EOF"))
                assertTrue("/Count 2" in text)
                assertTrue("/Title" !in text)
                write.length()  // still open: the core closed only its own copy
            }
        }
        assertFailsWith<AquaScanException> { engine.openPdf(-1) }
    }

    @Test
    fun renderAppliesRotation() {
        val img = engine.render(photo(), PageEdit(crop = truth.toRelative(1600, 1200), rotation = 1, filter = ScanFilter.ORIGINAL))
        assertTrue(img.height > img.width, "page should be portrait after one turn: $img")
    }

    @Test
    fun renderInOnePassMatchesTheSeparateSteps() {
        val photo = photo(channels = 4)
        for (filter in ScanFilter.entries) {
            val edit = PageEdit(crop = truth.toRelative(1600, 1200), rotation = 3, filter = filter)
            val page = engine.render(photo, edit)
            assertTrue(page.height > page.width, "this page is wider than high, so three turns make it upright: $page")
            assertEquals(if (filter == ScanFilter.GRAYSCALE || filter == ScanFilter.BLACK_WHITE) 1 else 3, page.channels)
            assertEquals(page.width * page.height * page.channels, page.pixels.size)
        }
        val turned = engine.render(photo(), PageEdit(rotation = 2, filter = ScanFilter.ORIGINAL))
        assertContentEquals(engine.rotate(photo(), 2).pixels, turned.pixels)
    }

    @Test
    fun pageWithoutEditsIsNotCopied() {
        val img = photo()
        assertSame(img, engine.render(img, PageEdit(filter = ScanFilter.ORIGINAL)))
        assertNotSame(img, engine.render(img, PageEdit()))  // the default look is Enhance
    }

    @Test
    fun shrinkAverages() {
        val img = ScanImage(400, 400, 1, ByteArray(160_000) { if ((it / 400 + it % 400) % 2 == 0) -1 else 0 })
        val small = engine.shrink(img, 100, 100)
        assertTrue(small.pixels.all { (it.toInt() and 0xFF) in 120..135 })
        assertFailsWith<AquaScanException> { engine.shrink(img, 500, 500) }
    }

    @Test
    fun renderRejectsBrokenCrops() {
        val img = photo()
        val nan = Quad(Point(Float.NaN, 0f), Point(1f, 0f), Point(1f, 1f), Point(0f, 1f))
        assertFailsWith<AquaScanException> { engine.render(img, PageEdit(crop = nan)) }
        // Corners dragged across each other must never close the app.
        val whole = Quad.fullFrame(1, 1)
        for (i in 0 until 4) for (p in whole.corners + Point(.5f, .5f) + Point(.9f, .8f) + Point(.2f, .1f)) {
            val q = whole.withCorner(i, p)
            val page = engine.render(img, PageEdit(crop = q))
            if (q.isSheet) assertTrue(page.width > 100 && page.height > 100, "$q")
        }
        assertTrue(whole.isSheet)
        assertTrue(!whole.withCorner(0, Point(.6f, .6f)).isSheet)
        assertTrue(!Quad(Point(0f, 0f), Point(.5f, .5f), Point(1f, 1f), Point(.2f, .2f)).isSheet)
        assertTrue(!Quad(Point(1f, 0f), Point(0f, 0f), Point(0f, 1f), Point(1f, 1f)).isSheet)
        assertTrue(NativeScan.warp(img.pixels, 9999, 9999, 3, truth.toArray(), 10, 10, ByteArray(300)) < 0)
        assertTrue(NativeScan.warp(img.pixels, img.width, img.height, 3, truth.toArray(), 100, 100, ByteArray(10)) < 0)
    }

    @Test
    fun jpegExport() {
        val f = File(outDir, "page.jpg")
        engine.writeJpeg(engine.filter(photo(), ScanFilter.ENHANCE), 85, f.path)
        val b = f.readBytes()
        assertEquals(0xFF.toByte(), b[0])
        assertEquals(0xD8.toByte(), b[1])
    }

    @Test
    fun badInputThrowsInsteadOfCrashing() {
        val img = ScanImage(10, 10, 3, ByteArray(300))
        assertFailsWith<AquaScanException> { NativeBridge.filter(img.pixels, 10, 10, 3, 5, 0) }  // stride too small
        assertFailsWith<AquaScanException> { NativeBridge.warp(img.pixels, 10, 10, 3, 30, FloatArray(3), 0, 0) }
        assertFailsWith<AquaScanException> { engine.openPdf("/nonexistent-dir/x.pdf") }
        val pdf = engine.openPdf(File(outDir, "closed.pdf").path)
        pdf.addPage(img)
        pdf.close()
        pdf.close()  // second close is a no-op
        assertFailsWith<IllegalStateException> { pdf.addPage(img) }
    }
}
