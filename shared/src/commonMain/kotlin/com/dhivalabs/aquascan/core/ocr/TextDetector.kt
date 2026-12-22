// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core.ocr

import com.dhivalabs.aquascan.core.Point
import com.dhivalabs.aquascan.core.Quad
import com.dhivalabs.aquascan.core.ScanImage
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds text lines with a DB (differentiable binarisation) model such as
 * PP-OCRv5 det. The model outputs a text probability map; this class turns
 * the page into the model's input and the map back into line boxes.
 */
class TextDetector(
    private val model: OcrModel,
    /** Longest side the page is scaled to. Larger finds smaller text but costs time and memory. */
    val maxSide: Int = 1536,
    val pixelThreshold: Float = 0.3f,
    val boxThreshold: Float = 0.6f,
    val unclipRatio: Float = 1.5f,
    val minBoxSize: Float = 3f,
) {
    /** [shrink] scales a large page down cleanly first; without it the page is sampled directly. */
    fun detect(image: ScanImage, shrink: ((ScanImage, Int, Int) -> ScanImage)? = null): List<Quad> {
        val (tw, th) = inputSize(image, maxSide)
        val small = if (shrink != null && tw <= image.width && th <= image.height) shrink(image, tw, th) else image
        val (input, rw, rh) = preprocess(small, maxSide)
        val out = model.run(input)
        require(out.shape.size == 4 && out.shape[2] == rh && out.shape[3] == rw) {
            "unexpected detector output ${out.shape.contentToString()}"
        }
        return boxesFromMap(out.data, rw, rh, image.width.toFloat() / rw, image.height.toFloat() / rh)
    }

    /** Probability map -> line quads in original image pixels. */
    internal fun boxesFromMap(prob: FloatArray, w: Int, h: Int, sx: Float, sy: Float): List<Quad> {
        val labels = IntArray(w * h)
        val stack = IntArray(w * h)
        val result = ArrayList<Quad>()
        var next = 0
        // Per component: leftmost and rightmost pixel of each row are enough
        // for the convex hull, and far cheaper than every pixel.
        val rowMin = IntArray(h) { Int.MAX_VALUE }
        val rowMax = IntArray(h) { -1 }
        for (start in 0 until w * h) {
            if (labels[start] != 0 || prob[start] <= pixelThreshold) continue
            next++
            var sp = 0
            stack[sp++] = start
            labels[start] = next
            var sum = 0.0
            var count = 0
            // Raster order: no pixel of this component lies above `start`.
            val y0 = start / w
            var y1 = y0
            while (sp > 0) {
                val p = stack[--sp]
                val px = p % w
                val py = p / w
                sum += prob[p]
                count++
                if (py > y1) y1 = py
                if (px < rowMin[py]) rowMin[py] = px
                if (px > rowMax[py]) rowMax[py] = px
                for (ny in max(0, py - 1)..min(h - 1, py + 1)) {
                    for (nx in max(0, px - 1)..min(w - 1, px + 1)) {
                        val q = ny * w + nx
                        if (labels[q] == 0 && prob[q] > pixelThreshold) {
                            labels[q] = next
                            stack[sp++] = q
                        }
                    }
                }
            }
            val pts = ArrayList<Point>(2 * (y1 - y0 + 1))
            for (yy in y0..y1) {
                if (rowMax[yy] >= 0) {
                    pts.add(Point(rowMin[yy].toFloat(), yy.toFloat()))
                    if (rowMax[yy] != rowMin[yy]) pts.add(Point(rowMax[yy].toFloat(), yy.toFloat()))
                }
                rowMin[yy] = Int.MAX_VALUE
                rowMax[yy] = -1
            }
            if (count < 4 || sum / count < boxThreshold) continue
            val rect = minAreaRect(convexHull(pts)) ?: continue
            if (min(rect.w, rect.h) < minBoxSize) continue
            // Unclip: the model predicts shrunken text kernels; grow them back
            // by the DB offset distance (area * ratio / perimeter).
            val d = rect.w * rect.h * unclipRatio / (2 * (rect.w + rect.h))
            val grown = rect.copy(w = rect.w + 2 * d, h = rect.h + 2 * d)
            if (min(grown.w, grown.h) < minBoxSize + 2) continue
            result.add(grown.toQuad(sx, sy))
        }
        return result
    }

    internal companion object {
        // ImageNet statistics in the BGR channel order PaddleOCR trains with.
        private val MEAN = floatArrayOf(0.406f, 0.456f, 0.485f)
        private val STD = floatArrayOf(0.225f, 0.224f, 0.229f)

        /** Model input for a page: at most [maxSide], both sides multiples of 32. */
        fun inputSize(image: ScanImage, maxSide: Int): Pair<Int, Int> {
            val scale = min(1f, maxSide.toFloat() / max(image.width, image.height))
            return max(32, ((image.width * scale) / 32f).roundToInt() * 32) to max(32, ((image.height * scale) / 32f).roundToInt() * 32)
        }

        /** Scales to [inputSize], normalises, NCHW BGR. */
        fun preprocess(image: ScanImage, maxSide: Int): Triple<Tensor, Int, Int> {
            val (rw, rh) = inputSize(image, maxSide)
            val plane = rw * rh
            val data = FloatArray(3 * plane)
            val ch = image.channels
            val px = image.pixels
            val fx = image.width.toFloat() / rw
            val fy = image.height.toFloat() / rh
            for (y in 0 until rh) {
                // Bilinear sample at the destination pixel centre.
                val syf = ((y + 0.5f) * fy - 0.5f).coerceIn(0f, image.height - 1f)
                val y0 = syf.toInt()
                val y1 = min(y0 + 1, image.height - 1)
                val wy = syf - y0
                for (x in 0 until rw) {
                    val sxf = ((x + 0.5f) * fx - 0.5f).coerceIn(0f, image.width - 1f)
                    val x0 = sxf.toInt()
                    val x1 = min(x0 + 1, image.width - 1)
                    val wx = sxf - x0
                    val i00 = (y0 * image.width + x0) * ch
                    val i01 = (y0 * image.width + x1) * ch
                    val i10 = (y1 * image.width + x0) * ch
                    val i11 = (y1 * image.width + x1) * ch
                    for (c in 0 until 3) {
                        val src = if (ch >= 3) c else 0  // c: R, G, B
                        val a = (px[i00 + src].toInt() and 0xFF).toFloat()
                        val b = (px[i01 + src].toInt() and 0xFF).toFloat()
                        val cc = (px[i10 + src].toInt() and 0xFF).toFloat()
                        val d = (px[i11 + src].toInt() and 0xFF).toFloat()
                        val top = a + (b - a) * wx
                        val bot = cc + (d - cc) * wx
                        val v = (top + (bot - top) * wy) / 255f
                        val dst = 2 - c  // BGR
                        data[dst * plane + y * rw + x] = (v - MEAN[dst]) / STD[dst]
                    }
                }
            }
            return Triple(Tensor(data, intArrayOf(1, 3, rh, rw)), rw, rh)
        }
    }
}

/** A rotated rectangle: centre, size and angle (radians) of its width axis. */
internal data class RotatedRect(val cx: Float, val cy: Float, val w: Float, val h: Float, val angle: Float) {
    /** Corners TL, TR, BR, BL in reading order, scaled to the original image. */
    fun toQuad(sx: Float, sy: Float): Quad {
        // Make the width axis the longer one and point it rightwards, so text
        // reads left to right along the top edge.
        var a = angle
        var ww = w
        var hh = h
        if (hh > ww) { a += (PI / 2).toFloat(); ww = h; hh = w }
        var ux = cos(a)
        var uy = sin(a)
        if (ux < 0) { ux = -ux; uy = -uy }
        val vx = -uy
        val vy = ux  // down
        val hw = ww / 2
        val hh2 = hh / 2
        fun p(su: Float, sv: Float) = Point((cx + ux * su + vx * sv) * sx, (cy + uy * su + vy * sv) * sy)
        return Quad(p(-hw, -hh2), p(hw, -hh2), p(hw, hh2), p(-hw, hh2))
    }
}

internal fun convexHull(points: List<Point>): List<Point> {
    if (points.size < 3) return points
    val p = points.sortedWith(compareBy<Point> { it.x }.thenBy { it.y })
    fun cross(o: Point, a: Point, b: Point) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
    val hull = ArrayList<Point>(2 * p.size)
    for (pt in p) {
        while (hull.size >= 2 && cross(hull[hull.size - 2], hull[hull.size - 1], pt) <= 0) hull.removeAt(hull.size - 1)
        hull.add(pt)
    }
    val lower = hull.size + 1
    for (i in p.size - 2 downTo 0) {
        val pt = p[i]
        while (hull.size >= lower && cross(hull[hull.size - 2], hull[hull.size - 1], pt) <= 0) hull.removeAt(hull.size - 1)
        hull.add(pt)
    }
    hull.removeAt(hull.size - 1)
    return hull
}

/** Smallest-area enclosing rectangle by rotating calipers over hull edges. */
internal fun minAreaRect(hull: List<Point>): RotatedRect? {
    if (hull.isEmpty()) return null
    if (hull.size == 1) return RotatedRect(hull[0].x, hull[0].y, 1f, 1f, 0f)
    var best: RotatedRect? = null
    var bestArea = Float.MAX_VALUE
    for (i in hull.indices) {
        val a = hull[i]
        val b = hull[(i + 1) % hull.size]
        val ex = b.x - a.x
        val ey = b.y - a.y
        val len = sqrt(ex * ex + ey * ey)
        if (len < 1e-6f) continue
        val ux = ex / len
        val uy = ey / len
        var minU = Float.MAX_VALUE
        var maxU = -Float.MAX_VALUE
        var minV = Float.MAX_VALUE
        var maxV = -Float.MAX_VALUE
        for (q in hull) {
            val u = q.x * ux + q.y * uy
            val v = -q.x * uy + q.y * ux
            if (u < minU) minU = u
            if (u > maxU) maxU = u
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }
        // Pixel centres: a one-pixel-thick run still covers one pixel.
        val w = maxU - minU + 1
        val h = maxV - minV + 1
        val area = w * h
        if (area < bestArea) {
            bestArea = area
            val cu = (minU + maxU) / 2
            val cv = (minV + maxV) / 2
            best = RotatedRect(cu * ux - cv * uy, cu * uy + cv * ux, w, h, atan2(uy, ux))
        }
    }
    return best
}
