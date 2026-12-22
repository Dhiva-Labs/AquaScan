// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core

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
        w: Int, h: Int, ch: Int, quad: FloatArray?, turns: Int, filter: Int, focal: Float, size: IntArray,
    ): Int

    @JvmStatic external fun render(
        px: ByteArray, w: Int, h: Int, ch: Int, quad: FloatArray?, turns: Int, filter: Int, focal: Float, dst: ByteArray,
    ): Int

    @JvmStatic external fun warp(px: ByteArray, w: Int, h: Int, ch: Int, quad: FloatArray, ow: Int, oh: Int, dst: ByteArray): Int

    @JvmStatic external fun shrink(px: ByteArray, w: Int, h: Int, ch: Int, ow: Int, oh: Int, och: Int, dst: ByteArray): Int
}
