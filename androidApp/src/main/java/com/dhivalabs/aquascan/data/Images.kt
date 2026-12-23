// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.PorterDuff
import android.graphics.Rect
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.dhivalabs.aquascan.AquaScanApp
import com.dhivalabs.aquascan.core.ScanEngine
import com.dhivalabs.aquascan.core.ScanImage
import com.dhivalabs.aquascan.core.vault.DamagedFileException
import java.io.File
import java.io.IOException
import kotlin.math.min

/** A decoded photo plus how much smaller it is than the full-size original. */
class Decoded(val image: ScanImage, val scale: Float, val fullWidth: Int, val fullHeight: Int)

/** Copies between bitmaps and images in one step; see core/jni/scan_jni.cpp. */
internal object NativeBitmaps {
    init {
        System.loadLibrary("aquascan_jni")
    }

    /** Puts the first [rows] rows of [bitmap] at [firstRow] of a photo, turned upright, into the RGB image [dst]. */
    @JvmStatic external fun place(bitmap: Bitmap, rows: Int, firstRow: Int, photoHeight: Int, turns: Int, dst: ByteArray): Int

    /** Writes a gray, RGB or RGBA image into [bitmap], which has the same size. */
    @JvmStatic external fun show(px: ByteArray, w: Int, h: Int, ch: Int, bitmap: Bitmap): Int
}

object Images {
    /**
     * Set on phones with little memory: large photos are then decoded in
     * strips, which takes longer but never holds the whole bitmap.
     */
    @Volatile var saveMemory = false

    private const val STRIP_ROWS = 512
    private const val STRIPS_ABOVE = 5_000_000L

    /** The stored photo, decrypted, with its size and rotation. The one place that reads originals. */
    private class Source(val bytes: ByteArray) {
        val width: Int
        val height: Int
        val turns: Int

        init {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            width = o.outWidth
            height = o.outHeight
            turns = exifQuarterTurns(bytes)
        }
    }

    /** Null when the photo is missing or damaged. Throws when it only cannot be opened now. */
    private fun read(file: File): Source? = try {
        Source(AquaScanApp.storage.vault.read(file))
    } catch (e: IOException) {
        if (e is DamagedFileException || !file.exists()) null else throw e
    }

    /** Upright size of the original (after EXIF rotation) without decoding it; 0 x 0 when it cannot be read. */
    fun orientedSize(file: File): Pair<Int, Int> {
        val s = read(file) ?: return 0 to 0
        return if (s.turns % 2 == 1) s.height to s.width else s.width to s.height
    }

    /**
     * Decodes [file] upright as RGB with at most [maxPixels] pixels, or
     * null when it is not a readable photo. When memory runs out the photo
     * is decoded at half the size instead. Throws when the file cannot be
     * opened now, for example because the secure storage does not answer.
     */
    @Suppress("UNUSED_PARAMETER")
    fun decode(file: File, maxPixels: Long, engine: ScanEngine): Decoded? {
        val s = read(file) ?: return null
        if (s.width <= 0 || s.height <= 0) return null
        var sample = 1
        while (s.width.toLong() / sample * (s.height / sample) > maxPixels) sample *= 2
        val image = try {
            decode(s, sample)
        } catch (_: OutOfMemoryError) {
            decode(s, sample * 2)
        } ?: return null
        val (fw, fh) = if (s.turns % 2 == 1) s.height to s.width else s.width to s.height
        return Decoded(image, image.width.toFloat() / fw, fw, fh)
    }

    private fun decode(s: Source, sample: Int): ScanImage? {
        if (saveMemory && s.width.toLong() / sample * (s.height / sample) > STRIPS_ABOVE) {
            decodeStrips(s, sample)?.let { return it }
        }
        val bmp = BitmapFactory.decodeByteArray(s.bytes, 0, s.bytes.size, options(sample))?.argb() ?: return null
        val paper = bmp.onWhite()
        try {
            return upright(paper.width, paper.height, s.turns) { NativeBitmaps.place(paper, paper.height, 0, paper.height, s.turns, it) }
        } finally {
            paper.recycle()
            bmp.recycle()
        }
    }

    /** Null when the format cannot be decoded in parts. */
    private fun decodeStrips(s: Source, sample: Int): ScanImage? {
        val regions = try {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(s.bytes, 0, s.bytes.size)
            else BitmapRegionDecoder.newInstance(s.bytes, 0, s.bytes.size, false)
        } catch (_: Exception) {
            null
        } ?: return null
        val w = s.width / sample
        val h = s.height / sample
        var strip: Bitmap? = null
        try {
            return upright(w, h, s.turns) { dst ->
                var rc = 0
                var y = 0
                while (y < h && rc == 0) {
                    val rows = min(STRIP_ROWS, h - y)
                    val opts = options(sample).apply { inBitmap = strip?.takeIf { it.height == rows } }
                    val part = regions.decodeRegion(Rect(0, y * sample, w * sample, (y + rows) * sample), opts)
                    if (part == null || part.config != Bitmap.Config.ARGB_8888 || part.width != w || part.height < rows) return null
                    if (part !== strip) strip?.recycle()
                    strip = part
                    val paper = part.onWhite()
                    rc = NativeBitmaps.place(paper, rows, y, h, s.turns, dst)
                    if (paper !== part) paper.recycle()
                    y += rows
                }
                rc
            }
        } catch (_: IllegalArgumentException) {
            return null
        } finally {
            strip?.recycle()
            regions.recycle()
        }
    }

    private fun options(sample: Int) = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        inMutable = true
    }

    /** Photos with more than 8 bits per colour may ignore the requested format. */
    private fun Bitmap.argb(): Bitmap {
        if (config == Bitmap.Config.ARGB_8888) return this
        return copy(Bitmap.Config.ARGB_8888, true).also { recycle() }
    }

    /**
     * Puts white paper behind a picture with transparent parts, which would
     * turn black otherwise. A new bitmap when this one cannot be changed.
     */
    private fun Bitmap.onWhite(): Bitmap {
        if (!hasAlpha()) return this
        if (isMutable) return also { Canvas(it).drawColor(Color.WHITE, PorterDuff.Mode.DST_OVER) }
        val paper = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        paper.eraseColor(Color.WHITE)
        Canvas(paper).drawBitmap(this, 0f, 0f, null)
        return paper
    }

    /** Lets [fill] write a [w] x [h] photo into a new RGB image that is [turns] quarter turns further. */
    private inline fun upright(w: Int, h: Int, turns: Int, fill: (ByteArray) -> Int): ScanImage? {
        val dst = ByteArray(w * h * 3)
        if (fill(dst) != 0) return null
        return if (turns % 2 == 1) ScanImage(h, w, 3, dst) else ScanImage(w, h, 3, dst)
    }

    /**
     * Front cameras mark a selfie as mirrored, to show it as a mirror would.
     * That is left out: it would turn the text on a page round.
     */
    private fun exifQuarterTurns(bytes: ByteArray): Int = try {
        when (ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 1
            ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 2
            ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 3
            else -> 0
        }
    } catch (_: Exception) {
        0
    }
}

fun ScanImage.toBitmap(): Bitmap {
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    check(NativeBitmaps.show(pixels, width, height, channels, bmp) == 0) { "cannot show $this" }
    bmp.setHasAlpha(false)
    return bmp
}
