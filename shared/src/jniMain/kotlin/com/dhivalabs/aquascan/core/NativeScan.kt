// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core

import java.nio.ByteBuffer

/**
 * Raw JNI entry points that write into arrays given by the caller; see
 * core/jni/scan_jni.cpp. Each returns 0, or a negative error code.
 */
internal object NativeScan {
    init {
        System.loadLibrary("aquascan_jni")
    }

    /** Fills [size] with the width, height and channels [render] needs. */
    @JvmStatic external fun renderSize(
        w: Int, h: Int, ch: Int, quad: FloatArray?, sides: FloatArray?, turns: Int, filter: Int, focal: Float, size: IntArray,
    ): Int

    @JvmStatic external fun render(
        px: ByteArray, w: Int, h: Int, ch: Int, quad: FloatArray?, sides: FloatArray?, turns: Int, filter: Int, focal: Float, dst: ByteArray,
    ): Int

    /** Photo in [px], or camera frame in the direct buffer [buf], to network input in the direct buffer [dst]. */
    @JvmStatic external fun pageInput(px: ByteArray?, buf: ByteBuffer?, w: Int, h: Int, ch: Int, stride: Int, dst: ByteBuffer): Int

    /** Reads the page from the network's [maps]; fills [out] with quad, sides, confidence, bend and cut sides. */
    @JvmStatic external fun pageFind(
        px: ByteArray?, buf: ByteBuffer?, w: Int, h: Int, ch: Int, stride: Int, maps: ByteBuffer, score: Float, refine: Boolean, out: FloatArray,
    ): Int

    @JvmStatic external fun warp(px: ByteArray, w: Int, h: Int, ch: Int, quad: FloatArray, ow: Int, oh: Int, dst: ByteArray): Int

    @JvmStatic external fun shrink(px: ByteArray, w: Int, h: Int, ch: Int, ow: Int, oh: Int, och: Int, dst: ByteArray): Int
}
