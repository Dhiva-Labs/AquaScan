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

    /**
     * The trained page finder. Without it, or when it fails, pages are found
     * by the classic edge search.
     */
    @Volatile var finder: PageFinder? = null

    override fun detect(image: ScanImage): Detection? =
        withFinder({ it.find(image) }) {
            NativeBridge.detect(image.pixels, image.width, image.height, image.channels, image.stride)?.toDetection()
        }

    private inline fun withFinder(search: (PageFinder) -> Detection?, classic: () -> Detection?): Detection? {
        val f = finder ?: return classic()
        return try {
            search(f)
        } catch (_: AquaScanException) {
            classic()  // about this one picture: odd in size, or memory was short
        } catch (_: Exception) {
            finder = null
            f.close()
            classic()
        }
    }

    /**
     * Detects on a camera frame held in a direct buffer (for example an
     * RGBA image from the camera), without copying it.
     */
    fun detect(frame: ByteBuffer, width: Int, height: Int, channels: Int, rowStride: Int): Detection? {
        require(frame.isDirect) { "frame must be a direct ByteBuffer" }
        return withFinder({ it.find(frame, width, height, channels, rowStride) }) {
            NativeBridge.detectBuffer(frame, width, height, channels, rowStride)?.toDetection()
        }
    }

    override fun warp(image: ScanImage, quad: Quad, width: Int, height: Int): ScanImage {
        if (width <= 0 || height <= 0) {
            return NativeBridge.warp(image.pixels, image.width, image.height, image.channels, image.stride, quad.toArray(), width, height)
        }
        val ch = if (image.channels == 1) 1 else 3
        return output(width, height, ch, "warp") {
            NativeScan.warp(image.pixels, image.width, image.height, image.channels, quad.toArray(), width, height, it)
        }
    }

    override fun shrink(image: ScanImage, width: Int, height: Int): ScanImage {
        val ch = if (image.channels == 1) 1 else 3
        return output(width, height, ch, "shrink") {
            NativeScan.shrink(image.pixels, image.width, image.height, image.channels, width, height, ch, it)
        }
    }

    override fun render(original: ScanImage, edit: PageEdit): ScanImage {
        if (edit.crop == null && edit.rotation == 0 && edit.filter == ScanFilter.ORIGINAL) return original
        val quad = edit.crop?.toPixels(original.width, original.height)?.toArray()
        val sides = if (quad == null) null else edit.shape?.toPixels(original.width, original.height)?.toArray()
        val size = IntArray(3)
        val rc = NativeScan.renderSize(
            original.width, original.height, original.channels, quad, sides, edit.rotation, edit.filter.nativeId, 0f, size,
        )
        if (rc != 0) throw AquaScanException("render failed (code $rc)")
        return output(size[0], size[1], size[2], "render") {
            NativeScan.render(
                original.pixels, original.width, original.height, original.channels, quad, sides, edit.rotation, edit.filter.nativeId, 0f, it,
            )
        }
    }

    /** Lets native code fill a new image. */
    private inline fun output(w: Int, h: Int, ch: Int, what: String, fill: (ByteArray) -> Int): ScanImage {
        if (w <= 0 || h <= 0 || w.toLong() * h * ch > Int.MAX_VALUE - 16) throw AquaScanException("$what: bad size ${w}x$h")
        val out = ByteArray(w * h * ch)
        val rc = fill(out)
        if (rc != 0) throw AquaScanException("$what failed (code $rc)")
        return ScanImage(w, h, ch, out)
    }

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
