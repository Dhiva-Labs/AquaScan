// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core

/**
 * The image pipeline. Android and desktop implement it over JNI; iOS will
 * implement it over the same C API with cinterop.
 */
interface ScanEngine {
    val version: String

    /** Finds the page outline, or null when no page is visible. */
    fun detect(image: ScanImage): Detection?

    /** Flattens the [quad] region. 0 for width/height picks a size from the quad. */
    fun warp(image: ScanImage, quad: Quad, width: Int = 0, height: Int = 0): ScanImage

    fun filter(image: ScanImage, filter: ScanFilter): ScanImage

    /** Rotates clockwise by 90 degrees per quarter turn (negative = counter-clockwise). */
    fun rotate(image: ScanImage, quarterTurns: Int): ScanImage

    /** Downscales so the longest side is at most [maxDim]; for previews and live detection. */
    fun resizeToMax(image: ScanImage, maxDim: Int): ScanImage

    /** Scales down to exactly [width] x [height], averaging so thin strokes survive. Never enlarges. */
    fun shrink(image: ScanImage, width: Int, height: Int): ScanImage

    /**
     * Applies a page's edit recipe to its original capture: crop, turn, filter.
     * The crop is relative (0..1), so any decoded size of the original works.
     */
    fun render(original: ScanImage, edit: PageEdit): ScanImage

    fun writeJpeg(image: ScanImage, quality: Int, path: String)

    /** Opens a streaming PDF: pages are written to disk as they are added. */
    fun openPdf(path: String, title: String? = null, jpegQuality: Int = 80): PdfSink
}

interface PdfSink : AutoCloseable {
    /** Adds a page; [text] becomes an invisible, searchable text layer over the image. */
    fun addPage(image: ScanImage, size: PageSize = PageSize.A4, text: List<TextBox> = emptyList())
}

/** A line of text in image pixels (origin top-left), e.g. from OCR. */
data class TextBox(val text: String, val x0: Float, val y0: Float, val x1: Float, val y1: Float)
