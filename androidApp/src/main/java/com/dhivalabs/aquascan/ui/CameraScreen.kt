// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import java.util.concurrent.Executors
import kotlin.math.abs

private const val STEADY_FRAMES = 10       // about half a second of a still outline
private const val AUTO_COOLDOWN_MS = 2500L // time to turn the page after an auto capture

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
    val steadyPx = with(LocalDensity.current) { 10.dp.toPx() }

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

    var outline by remember { mutableStateOf<FloatArray?>(null) }  // in preview pixels
    var steady by remember { mutableIntStateOf(0) }
    var auto by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var cooldownUntil by remember { mutableStateOf(0L) }
    var flash by remember { mutableStateOf(false) }

    fun takePhoto() {
        if (busy) return
        busy = true
        flash = true
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        val file = vm.storage.newOriginal()
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(ctx),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    vm.addOriginal(file)
                    busy = false
                    flash = false
                    steady = 0
                    cooldownUntil = SystemClock.uptimeMillis() + AUTO_COOLDOWN_MS
                }

                override fun onError(e: ImageCaptureException) {
                    file.delete()
                    busy = false
                    flash = false
                    Toast.makeText(ctx, R.string.capture_failed, Toast.LENGTH_SHORT).show()
                }
            },
        )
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
                    if (det == null || target == null) {
                        outline = null
                        steady = 0
                    } else {
                        val pts = det.quad.toArray()
                        CoordinateTransform(source, target).mapPoints(pts)
                        val prev = outline
                        steady = if (prev != null && maxDelta(prev, pts) < steadyPx) steady + 1 else 0
                        outline = pts
                        if (auto && !busy && steady >= STEADY_FRAMES && SystemClock.uptimeMillis() > cooldownUntil) {
                            takePhoto()
                        }
                    }
                }
            }
            try {
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture, analysis)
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
            drawPath(path, accent.copy(alpha = 0.18f))
            drawPath(path, accent, style = Stroke(width = 3.dp.toPx()))
            for (i in 0 until 4) drawCircle(Color.White, 6.dp.toPx(), Offset(pts[2 * i], pts[2 * i + 1]))
        }
        if (flash) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.35f)))

        Text(
            stringResource(if (outline != null) R.string.camera_hint_found else R.string.camera_hint_searching),
            color = Color.White,
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(16.dp)
                .background(Color.Black.copy(alpha = 0.45f), MaterialTheme.shapes.small)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )

        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.5f))
                .navigationBarsPadding().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(selected = auto, onClick = { auto = !auto }, label = { Text(stringResource(R.string.auto_capture)) })
            Button(
                onClick = { takePhoto() },
                enabled = !busy,
                shape = CircleShape,
                modifier = Modifier.size(76.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
            ) { Text(stringResource(R.string.action_capture), style = MaterialTheme.typography.labelSmall) }
            TextButton(onClick = { vm.finishCamera() }, enabled = vm.document.size > 0) {
                Text(stringResource(R.string.action_done, vm.document.size), color = Color.White)
            }
        }
    }
}

private fun maxDelta(a: FloatArray, b: FloatArray): Float {
    var m = 0f
    for (i in a.indices) m = maxOf(m, abs(a[i] - b[i]))
    return m
}
