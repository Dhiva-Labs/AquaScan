package com.dhivalabs.aquascan.core.ocr

import com.dhivalabs.aquascan.core.Point
import com.dhivalabs.aquascan.core.Quad
import com.dhivalabs.aquascan.core.ScanImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OcrLogicTest {
    private class FakeModel(val out: (Tensor) -> Tensor) : OcrModel {
        var lastShape: IntArray? = null
        override fun run(input: Tensor): Tensor { lastShape = input.shape; return out(input) }
        override fun close() {}
    }

    @Test
    fun detectorFindsBoxesInProbabilityMap() {
        val w = 64
        val h = 32
        val prob = FloatArray(w * h)
        // Two text kernels: a wide bar and a short one, plus a faint blob.
        for (y in 4..7) for (x in 4..43) prob[y * w + x] = 0.9f
        for (y in 18..21) for (x in 10..19) prob[y * w + x] = 0.8f
        for (y in 26..29) for (x in 50..60) prob[y * w + x] = 0.4f  // above pixel threshold, below box threshold
        val det = TextDetector(FakeModel { Tensor(FloatArray(0), intArrayOf(1, 1, 0, 0)) })
        val boxes = det.boxesFromMap(prob, w, h, 2f, 2f).sortedBy { it.topLeft.y }
        assertEquals(2, boxes.size)
        val b = boxes[0]
        // Kernel 40x4 px, grown by d = 40*4*1.5/(2*44) = 2.73 on every side, then scaled x2.
        val left = b.corners.minOf { it.x }
        val right = b.corners.maxOf { it.x }
        val top = b.corners.minOf { it.y }
        val bottom = b.corners.maxOf { it.y }
        assertTrue(abs((right - left) - 2 * (40 + 2 * 2.727f)) < 0.5f, "width ${right - left}")
        assertTrue(abs((bottom - top) - 2 * (4 + 2 * 2.727f)) < 0.5f, "height ${bottom - top}")
        // Reading order corners: top-left first, top edge along the text.
        assertTrue(b.topLeft.x < b.topRight.x && b.topLeft.y < b.bottomLeft.y)
    }

    @Test
    fun detectorFindsRotatedLine() {
        val w = 96
        val h = 96
        val prob = FloatArray(w * h)
        // A line tilted by about 10 degrees.
        for (t in 0..60) for (s in -2..2) {
            val x = 15 + t
            val y = (40 + t * 0.176f + s).toInt()
            prob[y * w + x] = 0.95f
        }
        val boxes = TextDetector(FakeModel { it }).boxesFromMap(prob, w, h, 1f, 1f)
        assertEquals(1, boxes.size)
        val q = boxes[0]
        val slope = (q.topRight.y - q.topLeft.y) / (q.topRight.x - q.topLeft.x)
        assertTrue(abs(slope - 0.176f) < 0.05f, "slope $slope")
    }

    @Test
    fun preprocessSizesAreMultiplesOf32AndNormalised() {
        val img = ScanImage(1000, 700, 1, ByteArray(1000 * 700) { 255.toByte() })
        val (t, rw, rh) = TextDetector.preprocess(img, 640)
        assertEquals(640, rw)
        assertEquals(448, rh)
        assertEquals(listOf(1, 3, 448, 640), t.shape.toList())
        // White in channel 0 (blue): (1 - 0.406) / 0.225
        assertTrue(abs(t.data[0] - (1 - 0.406f) / 0.225f) < 1e-4f)
    }

    @Test
    fun ctcDecodeMergesRepeatsAndDropsBlanks() {
        val charset = listOf("a", "b", "c")
        val rec = TextRecognizer(FakeModel { it }, charset)
        // classes: blank, a, b, c, space
        val seq = intArrayOf(1, 1, 0, 1, 2, 4, 3, 3, 0)
        val probs = FloatArray(seq.size * 5)
        seq.forEachIndexed { t, c -> probs[t * 5 + c] = 0.9f }
        val r = rec.decode(probs, seq.size, 5)
        assertEquals("aab c", r.text)
        assertTrue(abs(r.confidence - 0.9f) < 1e-5f)
    }

    @Test
    fun inputWidthKeepsAspectRatio() {
        val rec = TextRecognizer(FakeModel { it }, listOf("a"))
        assertEquals(480, rec.inputWidth(400, 40))
        assertEquals(12, rec.inputWidth(1, 40))
        assertEquals(3200, rec.inputWidth(100000, 40))
    }

    @Test
    fun rowsFollowReadingOrder() {
        fun line(t: String, x: Float, y: Float, w: Float = 100f) =
            TextLine(t, Quad(Point(x, y), Point(x + w, y), Point(x + w, y + 20), Point(x, y + 20)), 0.9f)
        val page = PageText(listOf(line("world", 150f, 12f), line("second", 10f, 60f), line("Hello", 10f, 10f)))
        assertEquals("Hello world\nsecond", page.text)
        assertEquals(3, page.toTextBoxes().size)
    }

    @Test
    fun charsetParsing() {
        assertEquals(listOf("a", " ", "ப"), TextRecognizer.parseCharset("a\r\n \nப\n"))
    }
}
