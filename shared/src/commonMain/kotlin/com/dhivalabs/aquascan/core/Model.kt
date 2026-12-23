// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core

import kotlin.math.abs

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

    /** False when corners were dragged across each other or onto one line, so that no sheet could look like this. */
    val isSheet: Boolean get() {
        val c = corners
        return (0 until 4).all { i ->
            val a = c[i]
            val b = c[(i + 1) % 4]
            val d = c[(i + 2) % 4]
            (b.x - a.x) * (d.y - b.y) - (b.y - a.y) * (d.x - b.x) > MIN_TURN
        }
    }

    /** The area inside the corners. */
    fun area(): Float {
        val c = corners
        var twice = 0f
        for (i in c.indices) {
            val next = c[(i + 1) % c.size]
            twice += c[i].x * next.y - next.x * c[i].y
        }
        return abs(twice) / 2
    }

    /** Moves one corner, e.g. while the user drags a handle. */
    fun withCorner(index: Int, p: Point): Quad = when (index) {
        0 -> copy(topLeft = p)
        1 -> copy(topRight = p)
        2 -> copy(bottomRight = p)
        3 -> copy(bottomLeft = p)
        else -> throw IndexOutOfBoundsException("corner $index")
    }

    companion object {
        // Twice the smallest triangle between three corners, in relative coordinates.
        private const val MIN_TURN = 0.0005f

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

/**
 * The four sides of a page as curves, for sheets that are bent: top from left
 * to right, right from top to bottom, bottom from left to right, left from
 * top to bottom, [POINTS] points each, evenly spaced. A list rather than an
 * array, so edits that contain a shape can be compared.
 */
data class PageShape(val points: List<Point>) {
    init {
        require(points.size == 4 * POINTS) { "need ${4 * POINTS} points" }
    }

    /** The page corners, where the sides meet. */
    val quad: Quad get() = Quad(points[0], points[POINTS - 1], points[3 * POINTS - 1], points[2 * POINTS])

    fun toRelative(width: Int, height: Int) = scaled(1f / width, 1f / height)

    fun toPixels(width: Int, height: Int) = scaled(width.toFloat(), height.toFloat())

    fun scaled(sx: Float, sy: Float) = PageShape(points.map { it.times(sx, sy) })

    /** Moves corner [index] (order of [Quad.corners]) to [p]; the two sides that meet there follow and keep their bend. */
    fun withCorner(index: Int, p: Point): PageShape {
        val moved = points.toMutableList()
        fun follow(side: Int, atStart: Boolean) {
            val first = side * POINTS
            val old = points[if (atStart) first else first + POINTS - 1]
            for (i in 0 until POINTS) {
                val near = (if (atStart) POINTS - 1 - i else i) / (POINTS - 1f)
                val q = points[first + i]
                moved[first + i] = Point(q.x + (p.x - old.x) * near, q.y + (p.y - old.y) * near)
            }
        }
        when (index) {
            0 -> { follow(0, true); follow(3, true) }
            1 -> { follow(0, false); follow(1, true) }
            2 -> { follow(1, false); follow(2, false) }
            else -> { follow(2, true); follow(3, false) }
        }
        return PageShape(moved)
    }

    /** The outline as one closed line: along the top, down the right, back along the bottom, up the left. */
    val outline: List<Point> get() =
        points.subList(0, 2 * POINTS) + points.subList(2 * POINTS, 3 * POINTS).asReversed() + points.subList(3 * POINTS, 4 * POINTS).asReversed()

    fun toArray() = FloatArray(points.size * 2) { if (it % 2 == 0) points[it / 2].x else points[it / 2].y }

    companion object {
        /** Points per side; AQ_PAGE_SIDE_POINTS in scan_api.h. */
        const val POINTS = 17
    }
}

/**
 * A page found in a photo. [shape] is set when the page is bent. [cut] tells
 * which sides run out of the photo (bits 1 top, 2 right, 4 bottom, 8 left).
 * [look] tells pages apart while scanning; null when the finder has none.
 */
data class Detection(val quad: Quad, val confidence: Float, val shape: PageShape? = null, val cut: Int = 0, val look: PageLook? = null) {
    /** The page is larger than the photo in every direction. */
    val fillsPhoto: Boolean get() = cut == 15

    /**
     * The outline a hair smaller (a quarter percent on each side), so that no
     * strip of the table shows along the finished page.
     */
    fun tightened(): Detection {
        val c = quad.corners
        val mx = c.sumOf { it.x.toDouble() }.toFloat() / 4
        val my = c.sumOf { it.y.toDouble() }.toFloat() / 4
        fun f(p: Point) = Point(mx + (p.x - mx) * 0.995f, my + (p.y - my) * 0.995f)
        return copy(quad = Quad(f(c[0]), f(c[1]), f(c[2]), f(c[3])), shape = shape?.let { s -> PageShape(s.points.map(::f)) })
    }

    /** The same page in relative coordinates (0..1) of a photo of [width] x [height] pixels. */
    fun toRelative(width: Int, height: Int) = copy(quad = quad.toRelative(width, height), shape = shape?.toRelative(width, height))

    /**
     * What to crop a photo of [width] x [height] pixels to, in relative
     * coordinates: the whole photo when the page fills it, and null when this
     * is too unsure. Corners may lie a little outside the photo.
     */
    fun toCrop(width: Int, height: Int): Detection? = when {
        fillsPhoto -> copy(quad = Quad.fullFrame(1, 1), shape = null)
        confidence < MIN_CONFIDENCE -> null
        else -> tightened().toRelative(width, height)
    }

    private companion object {
        // On 640 practice photos, 9 of the 53 outlines below this were right, and 385 of the 508 above it.
        const val MIN_CONFIDENCE = 0.3f
    }
}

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
