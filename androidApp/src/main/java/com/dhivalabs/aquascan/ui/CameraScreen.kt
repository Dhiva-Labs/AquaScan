// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.view.TransformExperimental
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import java.util.concurrent.Executors
import kotlin.math.hypot

private const val MISSED_FRAMES = 6        // keep showing the outline through brief detection gaps
private const val SMOOTHING = 0.45f        // share of each new detection mixed into the shown outline

@Composable
fun CameraScreen(vm: ScanViewModel) {
    val ctx = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }

    if (!granted) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.camera_permission_needed), style = MaterialTheme.typography.bodyLarge)
            Button(onClick = { ask.launch(Manifest.permission.CAMERA) }, Modifier.padding(top = 16.dp)) {
                Text(stringResource(R.string.grant_permission))
            }
        }
        return
    }
    CameraContent(vm)
}

@androidx.annotation.OptIn(TransformExperimental::class)
@Composable
private fun CameraContent(vm: ScanViewModel) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current

    val previewView = remember {
        PreviewView(ctx).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val capture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(
                ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(Size(4000, 3000), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
                ).build(),
            )
            .build()
    }

    // The outline shown on screen, in preview pixels: smoothed across frames
    // so it glides instead of jittering, and kept through short detection gaps.
    var outline by remember { mutableStateOf<FloatArray?>(null) }
    var missed by remember { mutableIntStateOf(0) }
    var steadySince by remember { mutableLongStateOf(0L) }
    var progress by remember { mutableFloatStateOf(0f) }
    // Auto capture fires once per page: after a capture it waits until the
    // page is taken away or moved before arming again, like turning a page.
    var armed by remember { mutableStateOf(true) }
    var lastCaptured by remember { mutableStateOf<FloatArray?>(null) }
    var auto by remember { mutableStateOf(vm.settings.autoCapture) }
    val holdMs = vm.settings.captureSpeed.holdMs
    var torch by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var busy by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf(false) }

    fun takePhoto() {
        if (busy) return
        busy = true
        flash = true
        armed = false
        lastCaptured = outline
        progress = 0f
        if (vm.settings.haptics) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        val file = vm.storage.newOriginal()
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(ctx),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    vm.addOriginal(file)
                    busy = false
                    flash = false
                }

                override fun onError(e: ImageCaptureException) {
                    file.delete()
                    busy = false
                    flash = false
                    armed = true
                    Toast.makeText(ctx, R.string.capture_failed, Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    fun onFrame(pts: FloatArray?) {
        val diag = hypot(previewView.width.toFloat(), previewView.height.toFloat()).coerceAtLeast(1f)
        val now = SystemClock.uptimeMillis()
        if (pts == null) {
            missed++
            if (missed > MISSED_FRAMES) {
                outline = null
                progress = 0f
                armed = true  // page gone: the next one may be captured
            }
            return
        }
        missed = 0
        val prev = outline
        val jump = prev?.let { maxDelta(it, pts) } ?: Float.MAX_VALUE
        outline = if (prev == null || jump > 0.12f * diag) pts else FloatArray(8) { prev[it] + (pts[it] - prev[it]) * SMOOTHING }
        if (jump > 0.02f * diag) steadySince = now
        if (!armed) {
            val ref = lastCaptured
            if (ref == null || maxDelta(ref, pts) > 0.10f * diag) armed = true
        }
        progress = if (auto && armed && !busy) ((now - steadySince).toFloat() / holdMs).coerceIn(0f, 1f) else 0f
        if (progress >= 1f) takePhoto()
    }

    DisposableEffect(owner) {
        val executor = Executors.newSingleThreadExecutor()
        val future = ProcessCameraProvider.getInstance(ctx)
        var provider: ProcessCameraProvider? = null
        future.addListener({
            val p = future.get()
            provider = p
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(
                    ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                    ).build(),
                )
                .build()
            analysis.setAnalyzer(executor) { proxy ->
                val plane = proxy.planes[0]
                val det = runCatching {
                    vm.engine.detect(plane.buffer, proxy.width, proxy.height, 4, plane.rowStride)
                }.getOrNull()
                val source = ImageProxyTransformFactory().apply { isUsingRotationDegrees = true }.getOutputTransform(proxy)
                proxy.close()
                previewView.post {
                    val target = previewView.outputTransform
                    if (det == null || target == null) onFrame(null) else {
                        val pts = det.quad.toArray()
                        CoordinateTransform(source, target).mapPoints(pts)
                        onFrame(pts)
                    }
                }
            }
            try {
                p.unbindAll()
                camera = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture, analysis)
            } catch (e: Exception) {
                Toast.makeText(ctx, e.message ?: "camera error", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            provider?.unbindAll()
            executor.shutdown()
        }
    }

    val accent = MaterialTheme.colorScheme.primary
    @Suppress("UNUSED_VARIABLE") val revision = vm.revision  // recompose when pages are added
    val pages = vm.document.pages
    val flashAlpha by animateFloatAsState(if (flash) 0.45f else 0f, tween(if (flash) 60 else 300), label = "flash")
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ previewView }, Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize()) {
            val pts = outline ?: return@Canvas
            val path = Path().apply {
                moveTo(pts[0], pts[1])
                lineTo(pts[2], pts[3])
                lineTo(pts[4], pts[5])
                lineTo(pts[6], pts[7])
                close()
            }
            // The page fills in as the hold-steady timer runs.
            drawPath(path, accent.copy(alpha = 0.15f + 0.35f * progress))
            drawPath(path, accent, style = Stroke(width = (3 + 2 * progress).dp.toPx()))
            for (i in 0 until 4) {
                drawCircle(Color.White, 7.dp.toPx(), Offset(pts[2 * i], pts[2 * i + 1]))
                drawCircle(accent, 4.dp.toPx(), Offset(pts[2 * i], pts[2 * i + 1]))
            }
        }
        Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = flashAlpha)))

        // Top: close, status, torch and auto capture.
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIcon(R.drawable.ic_close, stringResource(R.string.cancel), active = false) { vm.back() }
            Spacer(Modifier.weight(1f))
            RoundIcon(
                if (torch) R.drawable.ic_flash_on else R.drawable.ic_flash_off,
                stringResource(R.string.torch),
                active = torch,
            ) {
                torch = !torch
                camera?.cameraControl?.enableTorch(torch)
            }
            Spacer(Modifier.width(12.dp))
            FilterChip(
                selected = auto,
                onClick = { auto = !auto },
                label = { Text(stringResource(if (auto) R.string.auto_capture else R.string.manual_capture)) },
                leadingIcon = { Ic(R.drawable.ic_auto, null, Modifier.size(18.dp)) },
                shape = CircleShape,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = Color.Black.copy(alpha = 0.45f),
                    labelColor = Color.White,
                    iconColor = Color.White,
                    selectedContainerColor = accent,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
                ),
                border = null,
            )
        }

        val hint = when {
            outline == null -> R.string.camera_hint_searching
            !armed -> R.string.camera_hint_next
            auto -> R.string.camera_hint_found
            else -> R.string.camera_hint_manual
        }
        Text(
            stringResource(hint),
            color = Color.White,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.align(Alignment.Center)
                .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(50))
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )

        // Bottom: last page with count, shutter with the hold-steady ring, done.
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.55f))
                .navigationBarsPadding().padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(56.dp).clickable(enabled = pages.isNotEmpty()) { vm.finishCamera() }) {
                val last = pages.lastOrNull()
                val thumb = last?.let { p ->
                    val b by produceState(vm.cachedThumb(p), vm.thumbKey(p)) { value = vm.thumbnail(p) }
                    b
                }
                Box(
                    Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.15f))
                        .border(2.dp, Color.White, RoundedCornerShape(8.dp)),
                ) {
                    if (thumb != null) Image(thumb.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                if (pages.isNotEmpty()) {
                    Text(
                        "${pages.size}",
                        color = MaterialTheme.colorScheme.onPrimary,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.align(Alignment.TopEnd).offset(x = 8.dp, y = (-8).dp)
                            .background(accent, CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            val captureLabel = stringResource(R.string.action_capture)
            Box(
                Modifier.size(80.dp).clip(CircleShape)
                    .semantics { contentDescription = captureLabel }
                    .clickable(enabled = !busy) { takePhoto() },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 5.dp.toPx()
                    drawCircle(Color.White, radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
                    if (progress > 0f) {
                        drawArc(
                            accent, -90f, 360f * progress, useCenter = false,
                            topLeft = Offset(stroke / 2, stroke / 2),
                            size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                            style = Stroke(stroke, cap = StrokeCap.Round),
                        )
                    }
                    drawCircle(if (busy) Color.LightGray else Color.White, radius = size.minDimension / 2 - stroke * 2.2f)
                }
            }
            Button(onClick = { vm.finishCamera() }, enabled = pages.isNotEmpty()) {
                Text(stringResource(R.string.action_done, pages.size))
            }
        }
    }
}

/** A round translucent icon button for the camera overlay. */
@Composable
private fun RoundIcon(icon: Int, description: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(CircleShape)
            .background(if (active) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.45f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Ic(icon, description, Modifier.size(22.dp), tint = if (active) MaterialTheme.colorScheme.onPrimary else Color.White)
    }
}

private fun maxDelta(a: FloatArray, b: FloatArray): Float {
    var m = 0f
    for (i in a.indices step 2) m = maxOf(m, hypot(a[i] - b[i], a[i + 1] - b[i + 1]))
    return m
}
