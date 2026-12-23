// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.data

import android.content.Context
import com.dhivalabs.aquascan.core.ScanEngine
import com.dhivalabs.aquascan.core.ScanImage
import com.dhivalabs.aquascan.core.ocr.OcrLanguage
import com.dhivalabs.aquascan.core.ocr.OnnxOcrModel
import com.dhivalabs.aquascan.core.ocr.PageOrientation
import com.dhivalabs.aquascan.core.ocr.PageText
import com.dhivalabs.aquascan.core.ocr.TextDetector
import com.dhivalabs.aquascan.core.ocr.TextReader
import com.dhivalabs.aquascan.core.ocr.TextRecognizer

/**
 * On-device text recognition with the PaddleOCR models bundled in the app's
 * assets (assets/ocr). Nothing leaves the phone. Models are loaded for one
 * job and closed after it, so they use no memory while you are not reading
 * text.
 */
class Ocr(private val context: Context, private val engine: ScanEngine) {
    private val assets get() = context.assets

    /** Languages whose models are in this build. */
    fun availableLanguages(): List<OcrLanguage> {
        val files = assets.list(DIR)?.toSet() ?: emptySet()
        if ("det.onnx" !in files) return emptyList()
        return OcrLanguage.entries.filter { "${it.code}.onnx" in files && "${it.code}.txt" in files }
    }

    /** Opens the models for [language]; use the session for every page of a job, then close it. */
    fun open(language: OcrLanguage): Session {
        val det = OnnxOcrModel.load(read("det.onnx"))
        val rec = try {
            OnnxOcrModel.load(read("${language.code}.onnx"))
        } catch (t: Throwable) {
            det.close()
            throw t
        }
        val charset = TextRecognizer.parseCharset(String(read("${language.code}.txt"), Charsets.UTF_8))
        return Session(det, rec, TextReader(engine, TextDetector(det), TextRecognizer(rec, charset)))
    }

    private var orientModel: OnnxOcrModel? = null
    private var orientation: PageOrientation? = null

    private var released = false

    /**
     * The clockwise quarter turns that make [page] upright; 0 when this build
     * has no model for it. The model is loaded on first use and kept (it is
     * small) while scanning.
     */
    @Synchronized
    fun turnsToUpright(page: ScanImage): Int = if (released) 0 else orientation()?.correction(page) ?: 0

    private fun orientation(): PageOrientation? {
        orientation?.let { return it }
        if (assets.list(DIR)?.contains("orient.onnx") != true) return null
        val m = OnnxOcrModel.load(read("orient.onnx"), threads = 2)
        orientModel = m
        return PageOrientation(m).also { orientation = it }
    }

    /** Frees the model for good. Waits for a page that is being looked at, so not for the main thread. */
    @Synchronized
    fun releaseOrientation() {
        released = true
        orientModel?.close()
        orientModel = null
        orientation = null
    }

    private fun read(name: String): ByteArray = assets.open("$DIR/$name").use { it.readBytes() }

    class Session internal constructor(
        private val det: OnnxOcrModel,
        private val rec: OnnxOcrModel,
        private val reader: TextReader,
    ) : AutoCloseable {
        fun read(page: ScanImage): PageText = reader.read(page)

        override fun close() {
            det.close()
            rec.close()
        }
    }

    private companion object {
        const val DIR = "ocr"
    }
}
