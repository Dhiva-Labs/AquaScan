// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import com.dhivalabs.aquascan.AquaScanApp
import com.dhivalabs.aquascan.core.ScanEngine
import com.dhivalabs.aquascan.core.ScanImage
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** A decoded photo plus how much smaller it is than the full-size original. */
class Decoded(val image: ScanImage, val scale: Float, val fullWidth: Int, val fullHeight: Int)

object Images {
    /** BitmapFactory.decodeFile for the app's encrypted photos. */
    private fun read(file: File, options: BitmapFactory.Options): Bitmap? = try {
        AquaScanApp.storage.vault.input(file).use { BitmapFactory.decodeStream(it, null, options) }
    } catch (_: IOException) {
        null
    }

    /** Upright size of the original (after EXIF rotation) without decoding it. */
    fun orientedSize(file: File): Pair<Int, Int> {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        read(file, o)
        val turns = exifQuarterTurns(file)
        return if (turns % 2 == 1) o.outHeight to o.outWidth else o.outWidth to o.outHeight
    }

    /**
     * Decodes [file] upright with at most [maxPixels] pixels. The bitmap is
     * released as soon as its pixels are copied, so the peak is about two
     * copies of the decoded size.
     */
    fun decode(file: File, maxPixels: Long, engine: ScanEngine): Decoded? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        read(file, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth.toLong() / sample * (bounds.outHeight / sample) > maxPixels) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = read(file, opts) ?: return null
        var img = bmp.toScanImage()
        val scale = bmp.width.toFloat() / bounds.outWidth
        bmp.recycle()
        val turns = exifQuarterTurns(file)
        if (turns != 0) img = engine.rotate(img, turns)
        val (fw, fh) = if (turns % 2 == 1) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
        return Decoded(img, scale, fw, fh)
    }

    private fun exifQuarterTurns(file: File): Int = try {
        val exif = AquaScanApp.storage.vault.input(file).use { ExifInterface(it) }
        when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 1
            ExifInterface.ORIENTATION_ROTATE_180 -> 2
            ExifInterface.ORIENTATION_ROTATE_270 -> 3
            else -> 0
        }
    } catch (_: Exception) {
        0
    }
}

/** RGBA bytes of an ARGB_8888 bitmap (memory order is R, G, B, A). */
fun Bitmap.toScanImage(): ScanImage {
    require(config == Bitmap.Config.ARGB_8888) { "expected ARGB_8888" }
    val packed = width * 4
    val out = ByteArray(packed * height)
    if (rowBytes == packed) {
        copyPixelsToBuffer(ByteBuffer.wrap(out))
    } else {
        val tmp = ByteBuffer.allocate(rowBytes * height)
        copyPixelsToBuffer(tmp)
        for (y in 0 until height) System.arraycopy(tmp.array(), y * rowBytes, out, y * packed, packed)
    }
    return ScanImage(width, height, 4, out)
}

fun ScanImage.toBitmap(): Bitmap {
    val n = width * height
    val colors = IntArray(n)
    val p = pixels
    when (channels) {
        1 -> for (i in 0 until n) {
            val v = p[i].toInt() and 0xFF
            colors[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        else -> for (i in 0 until n) {
            val o = i * channels
            colors[i] = (0xFF shl 24) or ((p[o].toInt() and 0xFF) shl 16) or
                ((p[o + 1].toInt() and 0xFF) shl 8) or (p[o + 2].toInt() and 0xFF)
        }
    }
    return Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888)
}
