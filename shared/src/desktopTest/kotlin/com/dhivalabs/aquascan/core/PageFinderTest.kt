package com.dhivalabs.aquascan.core

import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Runs the trained page finder that ships in the app. */
class PageFinderTest {
    private val file = File(System.getProperty("aquascan.pageModel"))
    private val model = if (file.exists()) file.readBytes() else ByteArray(0)
    private val finder = if (model.isEmpty()) null else PageFinder.load(model)
    private val engine = NativeScanEngine().also { it.finder = finder }

    private fun withModel(test: (PageFinder) -> Unit) {
        if (finder == null) println("SKIPPED: no page model at $file") else test(finder)
    }

    @AfterTest
    fun close() {
        finder?.close()
    }

    // A white sheet with lines of text on a wooden table. `bow` bends its top and bottom, in pixels.
    private fun photo(w: Int, h: Int, page: Quad?, bow: Float = 0f, channels: Int = 3): ScanImage {
        val px = ByteArray(w * h * channels)
        for (y in 0 until h) for (x in 0 until w) {
            val grain = 12 * sin(y * 0.11f + 2 * sin(x * 0.013f)) + (x * 31 + y * 17) % 7
            val rgb = floatArrayOf(134 + grain, 98 + grain * 0.8f, 66 + grain * 0.6f)
            if (page != null) {
                val left = page.topLeft.x
                val right = page.topRight.x
                val u = (x - left) / (right - left)
                val sag = 4 * bow * u * (1 - u)
                val v = (y - page.topLeft.y - sag) / (page.bottomLeft.y - page.topLeft.y)
                if (u in 0f..1f && v in 0f..1f) {
                    val text = u in 0.1f..0.88f && v in 0.08f..0.92f && (v * 40).toInt() % 2 == 0 && ((u * 61).toInt() * 7 + (v * 40).toInt()) % 5 != 0
                    val shade = if (text) 70f else 236f - 14 * u
                    rgb.fill(shade)
                }
            }
            val i = (y * w + x) * channels
            for (c in 0 until channels) px[i + c] = (if (c == 3) 255f else rgb[c]).toInt().coerceIn(0, 255).toByte()
        }
        return ScanImage(w, h, channels, px)
    }

    private val sheet = Quad(Point(190f, 170f), Point(1010f, 170f), Point(1010f, 1330f), Point(190f, 1330f))

    private fun worst(a: Quad, b: Quad) = a.corners.zip(b.corners).maxOf { (p, q) -> hypot(p.x - q.x, p.y - q.y) }

    @Test
    fun findsAFlatPageToThePixel() = withModel { finder ->
        val d = assertNotNull(engine.detect(photo(1200, 1600, sheet)))
        println("page finder: corners within ${worst(d.quad, sheet)} px of 1200 x 1600, confidence ${d.confidence}, ${finder.lastMillis} ms")
        assertTrue(worst(d.quad, sheet) < 6f, "corners ${d.quad}")
        assertNull(d.shape)
        assertEquals(0, d.cut)
    }

    @Test
    fun findsABentPageAndFlattensIt() = withModel {
        val img = photo(1200, 1600, sheet, bow = 90f)
        val d = assertNotNull(engine.detect(img))
        val shape = assertNotNull(d.shape, "the page is bent")
        val middle = shape.points[PageShape.POINTS / 2]
        assertTrue(abs(middle.y - (sheet.topLeft.y + 90f)) < 8f, "middle of the top side at $middle")
        val crop = assertNotNull(d.toCrop(1200, 1600))
        val page = engine.render(img, PageEdit(crop = crop.quad, filter = ScanFilter.ORIGINAL, shape = crop.shape))
        // The table must be gone from the finished page: no brown along any border.
        var brown = 0
        for (x in 4 until page.width - 4) for (y in intArrayOf(3, page.height - 4)) {
            val i = (y * page.width + x) * 3
            if ((page.pixels[i].toInt() and 255) - (page.pixels[i + 2].toInt() and 255) > 30) brown++
        }
        assertTrue(brown < page.width / 50, "$brown table pixels along top and bottom")
    }

    @Test
    fun readsCameraFrames() = withModel {
        val img = photo(640, 480, Quad(Point(120f, 60f), Point(420f, 60f), Point(420f, 440f), Point(120f, 440f)), channels = 4)
        val stride = img.stride + 64
        val buf = ByteBuffer.allocateDirect(stride * img.height)
        for (y in 0 until img.height) {
            buf.position(y * stride)
            buf.put(img.pixels, y * img.stride, img.stride)
        }
        val a = assertNotNull(engine.detect(buf, img.width, img.height, 4, stride))
        val b = assertNotNull(engine.detect(img))
        assertEquals(a, b)
    }

    @Test
    fun aPhotoIsNotHeldUpByTheCamera() = withModel {
        val frame = photo(480, 640, null)
        val frames = AtomicInteger()
        val scanning = AtomicBoolean(true)
        val camera = List(2) { thread { while (scanning.get()) { finder!!.find(frame); frames.incrementAndGet() } } }
        try {
            while (frames.get() < 3) Thread.yield()
            repeat(20) {
                val before = frames.get()
                finder!!.find(frame)
                assertTrue(frames.get() - before <= 4, "${frames.get() - before} frames went first")
            }
        } finally {
            scanning.set(false)
            camera.forEach { it.join() }
        }
    }

    @Test
    fun anEmptyTableHasNoPage() = withModel {
        assertNull(engine.detect(photo(1200, 1600, null)))
    }

    @Test
    fun cropsToWhatItIsSureOf() {
        val d = Detection(sheet, 0.9f)
        assertEquals(sheet.topLeft.x / 1200, assertNotNull(d.toCrop(1200, 1600)).quad.topLeft.x, 0.003f)
        assertNull(d.copy(confidence = 0.1f).toCrop(1200, 1600))
        assertEquals(Quad.fullFrame(1, 1), assertNotNull(d.copy(confidence = 0.1f, cut = 15).toCrop(1200, 1600)).quad)
    }

    @Test
    fun theModelIsTheOneThatIsDocumented() = withModel {
        val sum = MessageDigest.getInstance("SHA-256").digest(model).joinToString("") { "%02x".format(it) }
        assertTrue(File("../training/README.md").readText().contains(sum), "training/README.md does not describe the model $sum")
    }

    @Test
    fun fallsBackToTheClassicSearch() = withModel {
        val img = photo(1200, 1600, sheet)
        val classic = NativeScanEngine().detect(img)
        val closed = PageFinder.load(model).also { it.close() }
        closed.close()  // closing twice is fine
        val e = NativeScanEngine().also { it.finder = closed }
        assertEquals(classic, e.detect(img))
        assertNull(e.finder)
        assertFailsWith<Exception> { PageFinder.load(ByteArray(10)) }
    }

    @Test
    fun anOddPictureDoesNotCostTheFinder() = withModel { finder ->
        val strip = ScanImage(20, 32_000, 3, ByteArray(20 * 32_000 * 3))
        assertFailsWith<AquaScanException> { finder.find(strip) }
        assertEquals(NativeScanEngine().detect(strip), engine.detect(strip))
        assertSame(finder, engine.finder)
    }
}
