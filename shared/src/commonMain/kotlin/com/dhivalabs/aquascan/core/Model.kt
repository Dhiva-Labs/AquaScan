// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core

/** Thrown when the native core rejects input or fails to write a file. */
class AquaScanException(message: String) : RuntimeException(message)

/**
 * An 8-bit image with tightly packed rows. channels: 1 (gray), 3 (RGB) or
 * 4 (RGBA, alpha ignored by the core).
 */
class ScanImage(val width: Int, val height: Int, val channels: Int, val pixels: ByteArray) {
    init {
        require(width > 0 && height > 0) { "empty image ${width}x$height" }
        require(channels == 1 || channels == 3 || channels == 4) { "unsupported channel count $channels" }
        require(pixels.size.toLong() >= width.toLong() * height * channels) { "pixel buffer too small" }
    }

    val stride: Int get() = width * channels

    override fun toString(): String = "ScanImage(${width}x$height, $channels ch)"
}

data class Point(val x: Float, val y: Float)

/** Page corners in image pixels: top-left, top-right, bottom-right, bottom-left. */
data class Quad(val topLeft: Point, val topRight: Point, val bottomRight: Point, val bottomLeft: Point) {
    val corners: List<Point> get() = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun toArray(): FloatArray = corners.flatMap { listOf(it.x, it.y) }.toFloatArray()

    /** Maps a quad found on a preview frame onto the full-size photo. */
    fun scaled(sx: Float, sy: Float = sx): Quad =
        Quad(topLeft.times(sx, sy), topRight.times(sx, sy), bottomRight.times(sx, sy), bottomLeft.times(sx, sy))

    /** Pixel coordinates -> relative (0..1) coordinates of a [width] x [height] image. */
    fun toRelative(width: Int, height: Int): Quad = scaled(1f / width, 1f / height)

    /** Relative (0..1) coordinates -> pixels of a [width] x [height] image. */
    fun toPixels(width: Int, height: Int): Quad = scaled(width.toFloat(), height.toFloat())

    /** Moves one corner, e.g. while the user drags a handle. */
    fun withCorner(index: Int, p: Point): Quad = when (index) {
        0 -> copy(topLeft = p)
        1 -> copy(topRight = p)
        2 -> copy(bottomRight = p)
        3 -> copy(bottomLeft = p)
        else -> throw IndexOutOfBoundsException("corner $index")
    }

    companion object {
        fun fromArray(a: FloatArray): Quad {
            require(a.size >= 8) { "need 8 values" }
            return Quad(Point(a[0], a[1]), Point(a[2], a[3]), Point(a[4], a[5]), Point(a[6], a[7]))
        }

        fun fullFrame(width: Int, height: Int): Quad {
            val w = width.toFloat()
            val h = height.toFloat()
            return Quad(Point(0f, 0f), Point(w, 0f), Point(w, h), Point(0f, h))
        }
    }
}

private fun Point.times(sx: Float, sy: Float) = Point(x * sx, y * sy)

data class Detection(val quad: Quad, val confidence: Float)

/** Scan looks. nativeId matches AQ_FILTER_* in aquascan.h. */
enum class ScanFilter(val nativeId: Int) {
    ORIGINAL(0),
    GRAYSCALE(1),
    BLACK_WHITE(2),
    ENHANCE(3),
    LIGHTEN(4),
}

/** PDF page size in points (1/72 inch). widthPt = 0 sizes the page from the image at [dpi]. */
data class PageSize(val widthPt: Float, val heightPt: Float, val dpi: Float = 0f) {
    companion object {
        val A4 = PageSize(595.28f, 841.89f)
        val LETTER = PageSize(612f, 792f)
        fun fromImage(dpi: Float = 200f) = PageSize(0f, 0f, dpi)
    }
}
