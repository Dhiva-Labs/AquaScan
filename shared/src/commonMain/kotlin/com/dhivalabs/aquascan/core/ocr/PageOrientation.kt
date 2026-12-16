// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core.ocr

import com.dhivalabs.aquascan.core.ScanImage
import kotlin.math.max
import kotlin.math.min

/**
 * Tells which way up a page is, with the PP-LCNet document orientation
 * classifier (classes 0, 90, 180 and 270 degrees). Lets the app turn sideways
 * and upside-down scans upright on its own.
 */
class PageOrientation(
    private val model: OcrModel,
    val minConfidence: Float = 0.6f,
    internal val bgr: Boolean = true,
) {
    /** Clockwise quarter turns that make [page] upright; 0 when unsure. */
    fun correction(page: ScanImage): Int {
        val (cls, p) = classify(page)
        if (p < minConfidence) return 0
        return CORRECTION[cls]
    }

    /** Raw class (0..3 = 0/90/180/270 degrees) and its probability. */
    fun classify(page: ScanImage): Pair<Int, Float> {
        val out = model.run(preprocess(page, bgr))
        require(out.data.size == 4) { "unexpected orientation output ${out.shape.contentToString()}" }
        val probs = softmaxIfNeeded(out.data)
        var best = 0
        for (i in 1 until 4) if (probs[i] > probs[best]) best = i
        return best to probs[best]
    }

    internal companion object {
        const val SIZE = 224

        /**
         * Class -> clockwise quarter turns to fix it. Class k means the page
         * content is turned k * 90 degrees clockwise, so k quarter turns
         * counter-clockwise (4 - k clockwise) put it upright. Checked in
         * OcrModelTest against pages rotated with the core.
         */
        val CORRECTION = intArrayOf(0, 3, 2, 1)

        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

        /**
         * As PaddleOCR prepares it: shorter side scaled to 256, centre 224 x 224
         * cut out, ImageNet normalisation, NCHW. Each output pixel averages
         * a few source pixels, so a 12 MP page is fine without resizing first.
         */
        fun preprocess(page: ScanImage, bgr: Boolean = true): Tensor {
            val plane = SIZE * SIZE
            val data = FloatArray(3 * plane)
            val ch = page.channels
            val cell = min(page.width, page.height) / 256f  // source pixels per output pixel
            val left = (page.width - SIZE * cell) / 2
            val top = (page.height - SIZE * cell) / 2
            val step = max(1, (cell / 4).toInt())
            for (y in 0 until SIZE) {
                val y0 = (top + y * cell).toInt().coerceIn(0, page.height - 1)
                val y1 = max(y0 + 1, (top + (y + 1) * cell).toInt()).coerceAtMost(page.height)
                for (x in 0 until SIZE) {
                    val x0 = (left + x * cell).toInt().coerceIn(0, page.width - 1)
                    val x1 = max(x0 + 1, (left + (x + 1) * cell).toInt()).coerceAtMost(page.width)
                    var r = 0L
                    var g = 0L
                    var b = 0L
                    var n = 0
                    var yy = y0
                    while (yy < y1) {
                        var xx = x0
                        while (xx < x1) {
                            val i = (yy * page.width + xx) * ch
                            val rv = page.pixels[i].toInt() and 0xFF
                            r += rv
                            g += if (ch >= 3) page.pixels[i + 1].toInt() and 0xFF else rv
                            b += if (ch >= 3) page.pixels[i + 2].toInt() and 0xFF else rv
                            n++
                            xx += step
                        }
                        yy += step
                    }
                    val o = y * SIZE + x
                    val c0 = if (bgr) b else r
                    val c2 = if (bgr) r else b
                    data[o] = (c0.toFloat() / n / 255f - MEAN[0]) / STD[0]
                    data[plane + o] = (g.toFloat() / n / 255f - MEAN[1]) / STD[1]
                    data[2 * plane + o] = (c2.toFloat() / n / 255f - MEAN[2]) / STD[2]
                }
            }
            return Tensor(data, intArrayOf(1, 3, SIZE, SIZE))
        }

        private fun softmaxIfNeeded(v: FloatArray): FloatArray {
            val sum = v.sum()
            if (v.all { it >= 0f } && kotlin.math.abs(sum - 1f) < 1e-3f) return v
            val m = v.max()
            val e = v.map { kotlin.math.exp((it - m).toDouble()).toFloat() }
            val s = e.sum()
            return FloatArray(v.size) { e[it] / s }
        }
    }
}
