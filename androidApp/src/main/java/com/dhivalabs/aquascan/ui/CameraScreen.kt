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
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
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
import java.io.IOException
import java.util.concurrent.Executors
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.launch
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.height
import kotlin.math.PI
import kotlin.math.sin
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
    val scope = rememberCoroutineScope()
    // A quick white pulse, and the page outline flying into the stack.
    val flash = remember { Animatable(0f) }
    val fly = remember { Animatable(1f) }
    var flyFrom by remember { mutableStateOf<FloatArray?>(null) }
    var stackRect by remember { mutableStateOf(Rect.Zero) }
    val stackBump = remember { Animatable(1f) }

    fun takePhoto() {
        if (busy) return
        val file = vm.storage.newOriginal()
        val sealed = try {
            vm.storage.vault.output(file)
        } catch (_: IOException) {
            // No space left.
            vm.storage.dropOriginal(file)
            progress = 0f
            armed = false
            Toast.makeText(ctx, R.string.capture_failed, Toast.LENGTH_SHORT).show()
            return
        }
        busy = true
        armed = false
        lastCaptured = outline
        flyFrom = outline ?: run {
            // Manual shot with no page found: fly the whole frame.
            val w = previewView.width.toFloat()
            val h = previewView.height.toFloat()
            floatArrayOf(w * 0.1f, h * 0.15f, w * 0.9f, h * 0.15f, w * 0.9f, h * 0.8f, w * 0.1f, h * 0.8f)
        }
        progress = 0f
        scope.launch {
            flash.snapTo(0.45f)
            flash.animateTo(0f, tween(160, delayMillis = Motion.CaptureFlashMs, easing = Motion.EmphasizedDecelerate))
        }
        scope.launch {
            fly.snapTo(0f)
            fly.animateTo(1f, tween(Motion.CaptureFlightMs, easing = FastOutSlowInEasing))
            stackBump.snapTo(1.16f)
            stackBump.animateTo(1f, Motion.stackBump())
        }
        if (vm.settings.haptics) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(sealed).build(),
            ContextCompat.getMainExecutor(ctx),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    // The photo is complete on disk only after this.
                    try {
                        sealed.close()
                    } catch (e: IOException) {
                        return onError(ImageCaptureException(ImageCapture.ERROR_FILE_IO, "cannot store the photo", e))
                    }
                    vm.addOriginal(file)
                    busy = false
                }

                override fun onError(e: ImageCaptureException) {
                    runCatching { sealed.close() }
                    vm.storage.dropOriginal(file)
                    busy = false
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
    val sem = Aqua.colors
    val ready = sem.captureEdgeReady
    val lock = sem.captureEdgeLock
    val scrim = sem.cameraScrimDark
    @Suppress("UNUSED_VARIABLE") val revision = vm.revision  // recompose when pages are added
    val pages = vm.document.pages
    // Read per-frame state only where it is drawn, so a new outline redraws
    // the overlay without recomposing the screen.
    val hint by remember {
        derivedStateOf {
            when {
                outline == null -> R.string.camera_hint_searching
                !armed -> R.string.camera_hint_next
                auto -> R.string.camera_hint_found
                else -> R.string.camera_hint_manual
            }
        }
    }
    val wave = rememberInfiniteTransition(label = "wave")
    val phase by wave.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "phase")

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ previewView }, Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize()) {
            val pts = outline ?: return@Canvas
            val p = progress
            val path = Path().apply {
                moveTo(pts[0], pts[1])
                lineTo(pts[2], pts[3])
                lineTo(pts[4], pts[5])
                lineTo(pts[6], pts[7])
                close()
            }
            // Aqua while looking, amber from 70% on: the shot is about to fire.
            val tint = lerp(ready, lock, (p / 0.7f).coerceIn(0f, 1f))
            drawPath(path, tint.copy(alpha = 0.10f))
            // Hold-to-capture fills the page like water rising in a glass.
            if (p > 0f) {
                val top = minOf(pts[1], pts[3], pts[5], pts[7])
                val bottom = maxOf(pts[1], pts[3], pts[5], pts[7])
                val left = minOf(pts[0], pts[2], pts[4], pts[6])
                val right = maxOf(pts[0], pts[2], pts[4], pts[6])
                val level = bottom - (bottom - top) * p
                val amp = 5.dp.toPx() * (1f - p)
                val water = Path().apply {
                    moveTo(left, bottom)
                    var x = left
                    val step = 12.dp.toPx()
                    lineTo(left, level)
                    while (x <= right) {
                        lineTo(x, level + amp * sin((x - left) / (right - left).coerceAtLeast(1f) * 2f * PI.toFloat() * 1.5f + phase))
                        x += step
                    }
                    lineTo(right, level)
                    lineTo(right, bottom)
                    close()
                }
                clipPath(path) { drawPath(water, tint.copy(alpha = 0.32f)) }
            }
            drawPath(path, tint, style = Stroke(width = 2.5f.dp.toPx(), join = StrokeJoin.Round))
            for (i in 0 until 4) {
                val c = Offset(pts[2 * i], pts[2 * i + 1])
                drawCircle(tint.copy(alpha = 0.2f), 9.dp.toPx(), c)
                drawCircle(tint, 5.dp.toPx(), c)
            }
        }
        // The captured page shrinks along its outline into the page stack.
        Canvas(Modifier.fillMaxSize()) {
            val from = flyFrom ?: return@Canvas
            val t = fly.value
            if (t >= 1f || stackRect == Rect.Zero) return@Canvas
            val to = floatArrayOf(
                stackRect.left, stackRect.top, stackRect.right, stackRect.top,
                stackRect.right, stackRect.bottom, stackRect.left, stackRect.bottom,
            )
            val path = Path().apply {
                for (k in 0 until 4) {
                    val x = from[2 * k] + (to[2 * k] - from[2 * k]) * t
                    val y = from[2 * k + 1] + (to[2 * k + 1] - from[2 * k + 1]) * t
                    if (k == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
            drawPath(path, Color.White.copy(alpha = 0.85f * (1f - t * 0.8f)))
            drawPath(path, ready.copy(alpha = 1f - t * 0.8f), style = Stroke(2.dp.toPx()))
        }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = flash.value }.background(Color.White))

        // Top: close, light and auto capture.
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 16.dp),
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
            Spacer(Modifier.width(10.dp))
            FilterChip(
                selected = auto,
                onClick = { auto = !auto },
                label = { Text(stringResource(if (auto) R.string.auto_capture else R.string.manual_capture)) },
                leadingIcon = { Ic(R.drawable.ic_auto, null, Modifier.size(18.dp)) },
                shape = CircleShape,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = scrim.copy(alpha = 0.68f),
                    labelColor = Color.White,
                    iconColor = lock,
                    selectedContainerColor = scrim.copy(alpha = 0.68f),
                    selectedLabelColor = Color.White,
                    selectedLeadingIconColor = ready,
                ),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                modifier = Modifier.height(40.dp),
            )
        }

        // Status sits under the controls, never over the page.
        AnimatedContent(
            targetState = hint,
            transitionSpec = {
                (fadeIn(tween(220)) + slideInVertically(tween(260, easing = Motion.EmphasizedDecelerate)) { -it / 2 }) togetherWith
                    (fadeOut(tween(140)) + slideOutVertically(tween(180)) { -it / 2 })
            },
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 16.dp + 48.dp + 12.dp),
            label = "hint",
        ) { h ->
            Row(
                Modifier
                    .background(scrim.copy(alpha = 0.76f), CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                    .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (h) {
                    R.string.camera_hint_next -> Ic(R.drawable.ic_check, null, Modifier.size(16.dp), tint = sem.captureSuccess)
                    R.string.camera_hint_found -> Box(Modifier.size(10.dp).border(2.dp, lock, CircleShape))
                    R.string.camera_hint_manual -> Box(Modifier.size(8.dp).background(ready, CircleShape))
                    else -> {
                        val pulse by wave.animateFloat(1f, 0.45f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "dot")
                        Box(Modifier.size(8.dp).graphicsLayer { alpha = pulse; scaleX = 0.8f + 0.2f * pulse; scaleY = scaleX }.background(ready, CircleShape))
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(h),
                    color = if (h == R.string.camera_hint_next) sem.captureSuccess else Color.White,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }

        // Bottom: page stack with count, shutter with the hold ring, done.
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, scrim.copy(alpha = 0.9f))))
                .navigationBarsPadding().padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(width = 46.dp, height = 58.dp)
                    .onGloballyPositioned { stackRect = it.boundsInRoot() }
                    .graphicsLayer { scaleX = stackBump.value; scaleY = stackBump.value }
                    .pressScale()
                    .clickable(enabled = pages.isNotEmpty(), interactionSource = null, indication = null) { vm.finishCamera() },
            ) {
                val last = pages.lastOrNull()
                // A second sheet peeks out behind the top one once there are two pages.
                if (pages.size > 1) {
                    Box(
                        Modifier.fillMaxSize().graphicsLayer { rotationZ = -5f; translationX = -3.dp.toPx() }
                            .background(Color.White.copy(alpha = 0.55f), RoundedCornerShape(3.dp)),
                    )
                }
                Box(
                    Modifier.fillMaxSize().clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.18f))
                        .border(1.5.dp, Color.White, RoundedCornerShape(3.dp)),
                ) {
                    if (last != null) PageImage(vm, last, ContentScale.Crop, Modifier.fillMaxSize())
                }
                if (pages.isNotEmpty()) {
                    Text(
                        "${pages.size}",
                        color = MaterialTheme.colorScheme.onPrimary,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.align(Alignment.TopEnd).offset(x = 10.dp, y = (-10).dp)
                            .background(accent, CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            val captureLabel = stringResource(R.string.action_capture)
            Box(
                Modifier.size(76.dp)
                    .semantics { contentDescription = captureLabel }
                    .pressScale(0.88f)
                    .clip(CircleShape)
                    .clickable(enabled = !busy, interactionSource = null, indication = null) { takePhoto() },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 4.dp.toPx()
                    val p = progress
                    drawCircle(Color.White, radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
                    if (p > 0f) {
                        drawArc(
                            lerp(ready, lock, (p / 0.7f).coerceIn(0f, 1f)), -90f, 360f * p, useCenter = false,
                            topLeft = Offset(stroke / 2, stroke / 2),
                            size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                            style = Stroke(stroke, cap = StrokeCap.Round),
                        )
                    }
                    drawCircle(Color.White, radius = 30.dp.toPx() * (if (busy) 0.86f else 1f))
                }
            }
            Button(
                onClick = { vm.finishCamera() },
                enabled = pages.isNotEmpty(),
                modifier = Modifier.height(48.dp).pressScale(),
                colors = ButtonDefaults.buttonColors(disabledContainerColor = Color.White.copy(alpha = 0.15f), disabledContentColor = Color.White.copy(alpha = 0.5f)),
            ) {
                Text(stringResource(R.string.action_done, pages.size), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** A round translucent icon button for the camera overlay. */
@Composable
private fun RoundIcon(icon: Int, description: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape)
            .background(if (active) Aqua.colors.captureEdgeLock else Aqua.colors.cameraScrimDark.copy(alpha = 0.68f))
            .border(1.dp, Color.White.copy(alpha = if (active) 0f else 0.14f), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Ic(icon, description, Modifier.size(22.dp), tint = if (active) Color(0xFF301800) else Color.White)
    }
}

private fun maxDelta(a: FloatArray, b: FloatArray): Float {
    var m = 0f
    for (i in a.indices step 2) m = maxOf(m, hypot(a[i] - b[i], a[i + 1] - b[i + 1]))
    return m
}
