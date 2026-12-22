// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core.ocr

import com.dhivalabs.aquascan.core.Point
import com.dhivalabs.aquascan.core.Quad
import com.dhivalabs.aquascan.core.ScanEngine
import com.dhivalabs.aquascan.core.ScanImage
import com.dhivalabs.aquascan.core.TextBox
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One line of text on the page, in image pixels. */
data class TextLine(val text: String, val quad: Quad, val confidence: Float) {
    val left: Float get() = quad.corners.minOf { it.x }
    val right: Float get() = quad.corners.maxOf { it.x }
    val top: Float get() = quad.corners.minOf { it.y }
    val bottom: Float get() = quad.corners.maxOf { it.y }

    fun toTextBox() = TextBox(text, left, top, right, bottom)
}

/** The text of one page, lines in reading order. */
data class PageText(val lines: List<TextLine>) {
    /** Plain text: lines that share a row are joined with spaces. */
    val text: String
        get() = rows().joinToString("\n") { row -> row.joinToString(" ") { it.text } }

    fun toTextBoxes(): List<TextBox> = lines.map { it.toTextBox() }

    /** Groups lines whose vertical centres are within half a line height. */
    fun rows(): List<List<TextLine>> {
        val rows = ArrayList<MutableList<TextLine>>()
        for (line in lines.sortedBy { (it.top + it.bottom) / 2 }) {
            val cy = (line.top + line.bottom) / 2
            val row = rows.lastOrNull()
            val ref = row?.let { r -> r.sumOf { ((it.top + it.bottom) / 2).toDouble() } / r.size }
            val h = row?.let { r -> r.maxOf { it.bottom - it.top } }
            if (row != null && ref != null && h != null &&
                abs(cy - ref) < 0.5 * max(h, line.bottom - line.top)
            ) row.add(line) else rows.add(mutableListOf(line))
        }
        return rows.map { r -> r.sortedBy { it.left } }
    }
}

/**
 * Optical character recognition for a scanned page: finds the text lines,
 * flattens each one with the core's perspective warp and reads it. Memory
 * stays low: one line image at a time, plus the detector's input.
 */
class TextReader(
    private val engine: ScanEngine,
    private val detector: TextDetector,
    private val recognizer: TextRecognizer,
    val minConfidence: Float = 0.5f,
) {
    fun read(page: ScanImage, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): PageText {
        val quads = detector.detect(page, engine::shrink)
        val lines = ArrayList<TextLine>(quads.size)
        quads.forEachIndexed { i, quad ->
            val clipped = quad.clampTo(page.width, page.height)
            val lw = max(hypot(clipped.topRight.x - clipped.topLeft.x, clipped.topRight.y - clipped.topLeft.y), 1f)
            val lh = max(hypot(clipped.bottomLeft.x - clipped.topLeft.x, clipped.bottomLeft.y - clipped.topLeft.y), 1f)
            val w = recognizer.inputWidth(lw.roundToInt(), lh.roundToInt())
            val lineImage = engine.warp(page, clipped, w, recognizer.height)
            val r = recognizer.recognize(lineImage)
            if (r.text.isNotEmpty() && r.confidence >= minConfidence) lines.add(TextLine(r.text, clipped, r.confidence))
            onProgress(i + 1, quads.size)
        }
        val ordered = PageText(lines).rows().flatten()
        return PageText(ordered)
    }
}

private fun Quad.clampTo(width: Int, height: Int): Quad {
    fun c(p: Point) = Point(min(max(p.x, 0f), width.toFloat()), min(max(p.y, 0f), height.toFloat()))
    return Quad(c(topLeft), c(topRight), c(bottomRight), c(bottomLeft))
}
