// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import com.dhivalabs.aquascan.core.ocr.OnnxOcrModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * Finds the page in a photo or camera frame with a small neural network that
 * was trained for this app (see training/). It copes with what the classic
 * edge search cannot: bent sheets, fingers over the edge, white paper on a
 * white table, and knowing when there is no page at all.
 *
 * All buffers are allocated once and reused, so a running camera creates no
 * garbage. One finder serves the whole app and does one search after the
 * other, in the order they were asked for: a photo waits for at most the
 * camera frame that is being searched, however fast the frames come.
 */
class PageFinder private constructor(private val session: OrtSession, /** What runs the network. */ val runtime: String) : AutoCloseable {
    private val input = direct(3 * INPUT_HEIGHT * INPUT_WIDTH)
    private val maps = direct(4 * MAP_HEIGHT * MAP_WIDTH)
    private val score = direct(1)
    private val inputTensor = tensor(input, 1, 3, INPUT_HEIGHT.toLong(), INPUT_WIDTH.toLong())
    private val mapsTensor = tensor(maps, 1, 4, MAP_HEIGHT.toLong(), MAP_WIDTH.toLong())
    private val scoreTensor = tensor(score, 1, 1)
    private val inputs = mapOf("image" to inputTensor)
    private val outputs = mapOf("maps" to mapsTensor, "page" to scoreTensor)
    private val found = FloatArray(8 + 8 * PageShape.POINTS + 3)
    private var closed = false
    private val turn = ReentrantLock(true)

    /** Time the last search took, in milliseconds. */
    @Volatile var lastMillis = 0f
        private set

    /** Finds the page in a camera frame held in a direct buffer. */
    fun find(frame: ByteBuffer, width: Int, height: Int, channels: Int, rowStride: Int): Detection? =
        find(null, frame, width, height, channels, rowStride)

    fun find(image: ScanImage): Detection? = find(image.pixels, null, image.width, image.height, image.channels, image.stride)

    private fun find(px: ByteArray?, buf: ByteBuffer?, w: Int, h: Int, ch: Int, stride: Int): Detection? {
        if (!turn.tryLock(PATIENCE_S, TimeUnit.SECONDS)) throw AquaScanException("the page finder does not come back")
        try {
            return search(px, buf, w, h, ch, stride)
        } finally {
            turn.unlock()
        }
    }

    private fun search(px: ByteArray?, buf: ByteBuffer?, w: Int, h: Int, ch: Int, stride: Int): Detection? {
        check(!closed) { "page finder is closed" }
        val start = System.nanoTime()
        check(NativeScan.pageInput(px, buf, w, h, ch, stride, input), "pageInput")
        session.run(inputs, emptySet(), outputs).close()
        val rc = NativeScan.pageFind(px, buf, w, h, ch, stride, maps, score.getFloat(0), true, found)
        lastMillis = (System.nanoTime() - start) / 1e6f
        if (rc == NOT_FOUND) return null
        check(rc, "pageFind")
        val sides = 8 * PageShape.POINTS
        val quad = Quad.fromArray(found)
        val cut = found[8 + sides + 2].toInt()
        val bent = found[8 + sides + 1] > MIN_BEND
        val shape = if (!bent) null else PageShape(List(4 * PageShape.POINTS) { Point(found[8 + 2 * it], found[9 + 2 * it]) })
        return Detection(quad, found[8 + sides], shape, cut, look(quad, w, h))
    }

    /** Averages the page's brightness in cells, read from the picture the network was given. */
    private fun look(quad: Quad, w: Int, h: Int): PageLook {
        val turned = w > h  // landscape photos are given to the network transposed
        val c = quad.corners
        val cells = FloatArray(PageLook.SIDE * PageLook.SIDE)
        val steps = 2 * PageLook.SIDE
        for (j in 0 until steps) for (i in 0 until steps) {
            val u = 0.04f + 0.92f * (i + 0.5f) / steps
            val v = 0.04f + 0.92f * (j + 0.5f) / steps
            val x = ((c[0].x * (1 - u) + c[1].x * u) * (1 - v) + (c[3].x * (1 - u) + c[2].x * u) * v) / w
            val y = ((c[0].y * (1 - u) + c[1].y * u) * (1 - v) + (c[3].y * (1 - u) + c[2].y * u) * v) / h
            val col = ((if (turned) y else x) * INPUT_WIDTH - 0.5f).coerceIn(0f, INPUT_WIDTH - 1.01f)
            val row = ((if (turned) x else y) * INPUT_HEIGHT - 0.5f).coerceIn(0f, INPUT_HEIGHT - 1.01f)
            val at = 4 * ((INPUT_HEIGHT + row.toInt()) * INPUT_WIDTH + col.toInt())  // the green plane
            val fx = col - col.toInt()
            val fy = row - row.toInt()
            val green = (input.getFloat(at) * (1 - fx) + input.getFloat(at + 4) * fx) * (1 - fy) +
                (input.getFloat(at + 4 * INPUT_WIDTH) * (1 - fx) + input.getFloat(at + 4 * INPUT_WIDTH + 4) * fx) * fy
            // Back from the network's scale to 0..1.
            cells[j / 2 * PageLook.SIDE + i / 2] += (green * 0.25f + 0.5f) / 4
        }
        return PageLook(cells)
    }

    private fun check(rc: Int, what: String) {
        if (rc != 0) throw AquaScanException("$what failed (code $rc)")
    }

    override fun close() {
        if (!turn.tryLock(1, TimeUnit.SECONDS)) return  // still at work, and what it works with must stay
        try {
            if (closed) return
            closed = true
            inputTensor.close()
            mapsTensor.close()
            scoreTensor.close()
            session.close()
        } finally {
            turn.unlock()
        }
    }

    companion object {
        const val INPUT_WIDTH = 192
        const val INPUT_HEIGHT = 256
        private const val MAP_WIDTH = 96
        private const val MAP_HEIGHT = 128
        private const val NOT_FOUND = -2

        /** A search takes milliseconds. Whoever waits this long is better off without the network. */
        private const val PATIENCE_S = 5L

        /** Sides that leave the straight line by more than this share of the photo's diagonal make a bent page. */
        private const val MIN_BEND = 0.004f

        /**
         * Loads the network. XNNPACK runs it fastest on phone processors; the
         * runtime's own kernels are the fallback. Idle threads sleep instead
         * of spinning, which matters for a camera that runs for minutes.
         */
        fun load(model: ByteArray, threads: Int = 2): PageFinder {
            fun options(xnnpack: Boolean) = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                setCPUArenaAllocator(false)
                setMemoryPatternOptimization(false)
                addConfigEntry("session.intra_op.allow_spinning", "0")
                if (xnnpack) {
                    addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                    setIntraOpNumThreads(1)
                } else {
                    setIntraOpNumThreads(threads)
                }
            }
            // The first run is the slowest and shows whether the network works
            // here at all, so it is done before the finder is used.
            fun start(xnnpack: Boolean, runtime: String): PageFinder {
                val finder = PageFinder(options(xnnpack).use { OnnxOcrModel.env.createSession(model, it) }, runtime)
                try {
                    finder.find(ScanImage(INPUT_WIDTH, INPUT_HEIGHT, 1, ByteArray(INPUT_WIDTH * INPUT_HEIGHT)))
                } catch (e: Exception) {
                    finder.close()
                    throw e
                }
                return finder
            }
            return try {
                start(true, "XNNPACK")
            } catch (_: Exception) {
                start(false, "CPU")
            }
        }

        private fun direct(floats: Int): ByteBuffer = ByteBuffer.allocateDirect(4 * floats).order(ByteOrder.nativeOrder())

        private fun tensor(b: ByteBuffer, vararg shape: Long): OnnxTensor = OnnxTensor.createTensor(OnnxOcrModel.env, b.asFloatBuffer(), shape)
    }
}
