// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.view.PreviewView
import androidx.camera.view.TransformExperimental
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import com.dhivalabs.aquascan.core.Detection
import com.dhivalabs.aquascan.core.NativeScanEngine
import com.dhivalabs.aquascan.core.PageShape
import com.dhivalabs.aquascan.core.Point
import com.dhivalabs.aquascan.core.Quad

/**
 * Looks for the page in the camera's frames and reports it on the main
 * thread, in the coordinates of [view]. Leaves the processor idle at least
 * half of the time, and slows down when the phone is hot or saves power.
 */
class PageAnalyzer(
    context: Context,
    private val engine: NativeScanEngine,
    private val view: PreviewView,
    private val onFrame: (now: Long, found: Detection?) -> Unit,
) : ImageAnalysis.Analyzer {
    private val power = context.getSystemService(PowerManager::class.java)
    private var nextAt = 0L
    private var pause = 0L
    private var pauseCheckedAt = 0L

    @OptIn(TransformExperimental::class)
    override fun analyze(image: ImageProxy) {
        val now = SystemClock.uptimeMillis()
        if (now < nextAt) return image.close()
        val plane = image.planes[0]
        val found = runCatching { engine.detect(plane.buffer, image.width, image.height, plane.pixelStride, plane.rowStride) }.getOrNull()
        // The page is found in the frame as it comes from the camera, not turned upright.
        val source = ImageProxyTransformFactory().getOutputTransform(image)
        image.close()
        val end = SystemClock.uptimeMillis()
        nextAt = end + maxOf(end - now, shortestPause(end))
        view.post {
            val target = view.outputTransform
            onFrame(now, if (found == null || target == null) null else found.mapped(CoordinateTransform(source, target)))
        }
    }

    private fun shortestPause(now: Long): Long {
        if (pauseCheckedAt == 0L || now - pauseCheckedAt > 2000) {
            pauseCheckedAt = now
            val heat = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else 0
            pause = when {
                heat >= PowerManager.THERMAL_STATUS_SEVERE -> 350
                heat >= PowerManager.THERMAL_STATUS_MODERATE -> 180
                power.isPowerSaveMode -> 120
                else -> 25
            }
        }
        return pause
    }

    private fun Detection.mapped(t: CoordinateTransform): Detection {
        val corners = quad.toArray().also(t::mapPoints)
        val sides = shape?.toArray()?.also(t::mapPoints)
        return copy(
            quad = Quad.fromArray(corners),
            shape = sides?.let { s -> PageShape(List(s.size / 2) { Point(s[2 * it], s[2 * it + 1]) }) },
        )
    }
}
