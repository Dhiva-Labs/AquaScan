// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * Runs an ONNX model with ONNX Runtime on the CPU. The same Java API ships
 * for desktop (onnxruntime) and Android (onnxruntime-android); each app
 * picks its artifact, this module only compiles against it.
 *
 * The CPU memory arena is off: OCR inputs change size with every page and
 * line, and the arena would keep its largest allocation alive, which costs
 * RAM on low-memory phones for little speed.
 */
class OnnxOcrModel private constructor(private val session: OrtSession) : OcrModel {
    private val inputName = session.inputNames.first()

    override fun run(input: Tensor): Tensor {
        val env = OrtEnvironment.getEnvironment()
        val shape = LongArray(input.shape.size) { input.shape[it].toLong() }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input.data), shape).use { t ->
            session.run(mapOf(inputName to t)).use { result ->
                val out = result.get(0) as OnnxTensor
                val outShape = out.info.shape
                val buf = out.floatBuffer
                val data = FloatArray(buf.remaining())
                buf.get(data)
                return Tensor(data, IntArray(outShape.size) { outShape[it].toInt() })
            }
        }
    }

    override fun close() = session.close()

    companion object {
        private fun options(threads: Int): OrtSession.SessionOptions = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(threads)
            setCPUArenaAllocator(false)
            setMemoryPatternOptimization(false)
        }

        fun load(model: ByteArray, threads: Int = defaultThreads()): OnnxOcrModel =
            options(threads).use { OnnxOcrModel(OrtEnvironment.getEnvironment().createSession(model, it)) }

        fun load(path: String, threads: Int = defaultThreads()): OnnxOcrModel =
            options(threads).use { OnnxOcrModel(OrtEnvironment.getEnvironment().createSession(path, it)) }

        private fun defaultThreads() = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    }
}
