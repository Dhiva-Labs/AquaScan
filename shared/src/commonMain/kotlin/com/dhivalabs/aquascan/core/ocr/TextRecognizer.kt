// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core.ocr

import com.dhivalabs.aquascan.core.ScanImage
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Text read from one line image, with the mean confidence of its characters. */
data class Recognized(val text: String, val confidence: Float)

/**
 * Reads one line of text with a CTC recogniser such as PP-OCRv5 rec. The
 * model sees the line scaled to [height] pixels high and outputs, for each
 * horizontal step, a probability for every character in [charset] (index 0
 * is the CTC blank).
 */
class TextRecognizer(
    private val model: OcrModel,
    charset: List<String>,
    val height: Int = 48,
    val maxWidth: Int = 3200,
) {
    /** Class index -> text. Index 0 is blank; a trailing space is added when the model has one more class. */
    private val classes: List<String> = listOf("") + charset

    /** Width the line is scaled to for the model, keeping its aspect ratio. */
    fun inputWidth(lineWidth: Int, lineHeight: Int): Int =
        min(maxWidth, max(height / 4, ceil(height * lineWidth.toFloat() / lineHeight).toInt()))

    /** [line] must already be [height] pixels high (see [inputWidth]). */
    fun recognize(line: ScanImage): Recognized {
        require(line.height == height) { "line image must be $height px high, was ${line.height}" }
        val out = model.run(preprocess(line))
        require(out.shape.size == 3 && out.shape[0] == 1) { "unexpected recogniser output ${out.shape.contentToString()}" }
        return decode(out.data, out.shape[1], out.shape[2])
    }

    /** Greedy CTC decoding: best class per step, repeats merged, blanks dropped. */
    internal fun decode(probs: FloatArray, steps: Int, numClasses: Int): Recognized {
        val withSpace = numClasses == classes.size + 1
        require(numClasses == classes.size || withSpace) {
            "model has $numClasses classes but the character list has ${classes.size - 1}"
        }
        val sb = StringBuilder()
        var confSum = 0f
        var kept = 0
        var prev = -1
        for (t in 0 until steps) {
            var best = 0
            var bestP = probs[t * numClasses]
            for (c in 1 until numClasses) {
                val p = probs[t * numClasses + c]
                if (p > bestP) { bestP = p; best = c }
            }
            if (best != 0 && best != prev) {
                sb.append(if (best < classes.size) classes[best] else " ")
                confSum += bestP
                kept++
            }
            prev = best
        }
        return Recognized(sb.toString().trim(), if (kept == 0) 0f else confSum / kept)
    }

    private fun preprocess(line: ScanImage): Tensor {
        val w = line.width
        val plane = w * height
        val data = FloatArray(3 * plane)
        val ch = line.channels
        val px = line.pixels
        for (i in 0 until plane) {
            val base = i * ch
            for (c in 0 until 3) {
                val v = (px[base + if (ch >= 3) c else 0].toInt() and 0xFF) / 127.5f - 1f
                data[(2 - c) * plane + i] = v  // RGB -> BGR planes
            }
        }
        return Tensor(data, intArrayOf(1, 3, height, w))
    }

    companion object {
        /** Reads a PaddleOCR character list: one character per line. */
        fun parseCharset(text: String): List<String> =
            text.split('\n').map { it.removeSuffix("\r") }.let { if (it.lastOrNull() == "") it.dropLast(1) else it }
    }
}
