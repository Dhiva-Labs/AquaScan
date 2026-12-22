// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core

import java.nio.ByteBuffer

/** Raw JNI entry points; see core/jni/aquascan_jni.cpp. */
internal object NativeBridge {
    init {
        System.loadLibrary("aquascan_jni")
    }

    @JvmStatic external fun version(): String

    @JvmStatic external fun detect(px: ByteArray, w: Int, h: Int, ch: Int, stride: Int): FloatArray?

    @JvmStatic external fun detectBuffer(buf: ByteBuffer, w: Int, h: Int, ch: Int, stride: Int): FloatArray?

    @JvmStatic external fun warp(px: ByteArray, w: Int, h: Int, ch: Int, stride: Int, quad: FloatArray, ow: Int, oh: Int): ScanImage

    @JvmStatic external fun filter(px: ByteArray, w: Int, h: Int, ch: Int, stride: Int, filter: Int): ScanImage

    @JvmStatic external fun rotate(px: ByteArray, w: Int, h: Int, ch: Int, stride: Int, turns: Int): ScanImage

    @JvmStatic external fun resizeToMax(px: ByteArray, w: Int, h: Int, ch: Int, stride: Int, maxDim: Int): ScanImage

    @JvmStatic external fun writeJpeg(px: ByteArray, w: Int, h: Int, ch: Int, stride: Int, quality: Int, path: String)

    @JvmStatic external fun pdfOpen(path: String, title: String?, quality: Int): Long

    @JvmStatic external fun pdfOpenFd(fd: Int, title: String?, quality: Int): Long

    @JvmStatic external fun pdfAddPage(
        handle: Long, px: ByteArray, w: Int, h: Int, ch: Int, stride: Int, pw: Float, ph: Float, dpi: Float,
        texts: Array<String>?, boxes: FloatArray?,
    )

    @JvmStatic external fun pdfClose(handle: Long)
}

/** [ScanEngine] backed by the C++ core over JNI (Android and desktop). */
class NativeScanEngine : ScanEngine {
    override val version: String get() = NativeBridge.version()

    override fun detect(image: ScanImage): Detection? =
        NativeBridge.detect(image.pixels, image.width, image.height, image.channels, image.stride)?.toDetection()

    /**
     * Detects on a camera frame held in a direct buffer (for example an
     * RGBA image from the camera), without copying it.
     */
    fun detect(frame: ByteBuffer, width: Int, height: Int, channels: Int, rowStride: Int): Detection? {
        require(frame.isDirect) { "frame must be a direct ByteBuffer" }
        return NativeBridge.detectBuffer(frame, width, height, channels, rowStride)?.toDetection()
    }

    override fun warp(image: ScanImage, quad: Quad, width: Int, height: Int): ScanImage =
        NativeBridge.warp(image.pixels, image.width, image.height, image.channels, image.stride, quad.toArray(), width, height)

    override fun filter(image: ScanImage, filter: ScanFilter): ScanImage =
        NativeBridge.filter(image.pixels, image.width, image.height, image.channels, image.stride, filter.nativeId)

    override fun rotate(image: ScanImage, quarterTurns: Int): ScanImage =
        NativeBridge.rotate(image.pixels, image.width, image.height, image.channels, image.stride, quarterTurns)

    override fun resizeToMax(image: ScanImage, maxDim: Int): ScanImage =
        NativeBridge.resizeToMax(image.pixels, image.width, image.height, image.channels, image.stride, maxDim)

    override fun writeJpeg(image: ScanImage, quality: Int, path: String) =
        NativeBridge.writeJpeg(image.pixels, image.width, image.height, image.channels, image.stride, quality, path)

    override fun openPdf(path: String, title: String?, jpegQuality: Int): PdfSink =
        NativePdf(NativeBridge.pdfOpen(path, title, jpegQuality))

    /**
     * Like [openPdf], into an open file descriptor. The core works on its own
     * copy of [fd]; the caller still closes it.
     */
    fun openPdf(fd: Int, title: String? = null, jpegQuality: Int = 80): PdfSink =
        NativePdf(NativeBridge.pdfOpenFd(fd, title, jpegQuality))

    private class NativePdf(private var handle: Long) : PdfSink {
        override fun addPage(image: ScanImage, size: PageSize, text: List<TextBox>) {
            check(handle != 0L) { "PDF already closed" }
            val texts = if (text.isEmpty()) null else Array(text.size) { text[it].text }
            val boxes = if (text.isEmpty()) null else FloatArray(text.size * 4).also { b ->
                text.forEachIndexed { i, t ->
                    b[4 * i] = t.x0; b[4 * i + 1] = t.y0; b[4 * i + 2] = t.x1; b[4 * i + 3] = t.y1
                }
            }
            NativeBridge.pdfAddPage(
                handle, image.pixels, image.width, image.height, image.channels, image.stride,
                size.widthPt, size.heightPt, size.dpi, texts, boxes,
            )
        }

        override fun close() {
            val h = handle
            if (h == 0L) return
            handle = 0L  // the native side frees the handle even on error
            NativeBridge.pdfClose(h)
        }
    }

    private fun FloatArray.toDetection() = Detection(Quad.fromArray(this), this[8])
}
