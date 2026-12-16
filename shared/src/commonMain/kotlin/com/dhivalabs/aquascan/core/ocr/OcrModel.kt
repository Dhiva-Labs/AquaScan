// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core.ocr

/** A dense float tensor in row-major (NCHW) order. */
class Tensor(val data: FloatArray, val shape: IntArray) {
    init {
        require(shape.fold(1L) { a, d -> a * d } == data.size.toLong()) {
            "shape ${shape.contentToString()} does not match ${data.size} values"
        }
    }
}

/**
 * One neural network with a single input and a single output, such as the
 * PP-OCR text detector or a text recogniser. Desktop and Android implement
 * it with ONNX Runtime; everything around it (resizing, box finding,
 * decoding) is plain Kotlin, so it is shared and tested on every platform.
 */
interface OcrModel : AutoCloseable {
    fun run(input: Tensor): Tensor
}

/** A script the app can read, with the recogniser that handles it. */
enum class OcrLanguage(val code: String, val displayName: String) {
    ENGLISH("en", "English"),
    TAMIL("ta", "தமிழ் (Tamil)"),
    HINDI("hi", "हिन्दी (Hindi, Marathi, Nepali)"),
}
