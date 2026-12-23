// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.view.TransformExperimental
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val TOP_BAR = 64.dp
private val HINT_HEIGHT = 48.dp
private val DOCK_HEIGHT = 124.dp

private const val MISSED_FRAMES = 6        // keep showing the outline through brief detection gaps
private const val SAME_PAGE_MS = 2000L     // an outline that appears this soon after a photo is still that page
private const val SMOOTHING = 0.45f        // share of each new detection mixed into the shown outline

/** [live] is false while the screen is being left: nothing is captured any more. */
@Composable
fun CameraScreen(vm: ScanViewModel, live: Boolean) {
    val ctx = LocalContext.current
    fun allowed() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(allowed()) }
    // After two refusals Android no longer asks; only the phone's settings can turn it on.
    // Android does not tell that apart from a question that was only closed: it wants an
    // explanation shown after a first refusal, but neither before one nor after the last.
    var blocked by rememberSaveable { mutableStateOf(false) }
    var requests by rememberSaveable { mutableIntStateOf(0) }
    var refusedBefore by rememberSaveable { mutableStateOf(false) }
    fun refusedOnce() = ctx.findActivity()?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        blocked = !ok && !refusedOnce() && (refusedBefore || requests > 1)
    }
    fun request() {
        requests++
        refusedBefore = refusedOnce()
        ask.launch(Manifest.permission.CAMERA)
    }
    LaunchedEffect(Unit) { if (!granted && requests == 0) request() }
    LifecycleResumeEffect(Unit) {
        granted = allowed()  // it may have been changed in the settings meanwhile
        onPauseOrDispose { }
    }
    if (granted) {
        CameraContent(vm, live)
        return
    }
    CameraUnavailable(
        vm,
        message = stringResource(if (blocked) R.string.camera_permission_settings else R.string.camera_permission_needed),
        action = stringResource(if (blocked) R.string.open_settings else R.string.grant_permission),
    ) {
        if (blocked) {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
        } else {
            request()
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Shown when there is no camera to use: why, what to do about it, and photos as another way in. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CameraUnavailable(vm: ScanViewModel, message: String, action: String, onAction: () -> Unit) {
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris -> vm.importUris(uris) }
    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbar.current) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.camera_title), maxLines = 1) },
                navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.action_back)) { vm.back() } },
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Ic(R.drawable.ic_camera, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Text(message, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            Button(onClick = onAction, Modifier.heightIn(min = 48.dp)) { Text(action) }
            TextButton(onClick = { pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                Text(stringResource(R.string.action_import))
            }
        }
    }
}

@androidx.annotation.OptIn(TransformExperimental::class)
@Composable
private fun CameraContent(vm: ScanViewModel, live: Boolean) {
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    if (failed) {
        CameraUnavailable(vm, stringResource(R.string.camera_error), stringResource(R.string.action_retry)) { attempt++; failed = false }
        return
    }
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current

    val previewView = remember {
        PreviewView(ctx).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val capture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(
                // The largest photo that is worked on at full size; a larger one would only be halved.
                ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                    .setResolutionFilter { sizes, _ -> sizes.sortedBy { if (it.width.toLong() * it.height <= vm.maxPixels) 0 else 1 } }
                    .build(),
            )
            .build()
    }
    val isLive by rememberUpdatedState(live)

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
    var lastShotAt by remember { mutableLongStateOf(0L) }
    // After a failed photo only the shutter takes the next one, or Auto would fail again and again.
    var autoPaused by remember { mutableStateOf(false) }
    val auto = vm.settings.autoCapture
    var torch by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    // Another app has taken the camera, for example. CameraX gets it back by itself.
    var interrupted by remember { mutableStateOf(false) }
    val away by produceState(false, interrupted) {
        if (interrupted) delay(1000)  // short breaks are not worth a message
        value = interrupted
    }
    var busy by remember { mutableStateOf(false) }
    // Leaving waits for a photo being taken, so the last page is never lost.
    var leaving by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun leave(how: () -> Unit) { if (busy) { if (leaving == null) leaving = how } else how() }
    LaunchedEffect(busy, leaving != null) {
        val how = leaving ?: return@LaunchedEffect
        if (busy) delay(4000)
        leaving = null
        how()
    }
    BackHandler(enabled = busy) { leave { vm.back() } }
    // The screen stays on while pages keep coming, not for a phone left lying around.
    var lastActive by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    var awake by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            awake = SystemClock.uptimeMillis() - lastActive < 120_000
        }
    }
    val scope = rememberCoroutineScope()
    // A quick white pulse, and the page outline flying into the stack.
    val flash = remember { Animatable(0f) }
    val fly = remember { Animatable(1f) }
    var flyFrom by remember { mutableStateOf<FloatArray?>(null) }
    var stackRect by remember { mutableStateOf(Rect.Zero) }
    val stackBump = remember { Animatable(1f) }

    fun takePhoto() {
        if (busy || leaving != null || camera == null || away || !isLive) return
        val file = vm.storage.newOriginal()
        // CameraX writes on a thread of its own, so nothing here waits for the disk or the key.
        val sealed = vm.storage.vault.outputLater(file)
        busy = true
        armed = false
        autoPaused = false
        lastCaptured = outline
        lastShotAt = SystemClock.uptimeMillis()
        // Turned while the camera was open: the photo is upright the way the phone is held now.
        previewView.display?.let { capture.targetRotation = it.rotation }
        flyFrom = outline?.fromTopLeft() ?: run {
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
                    autoPaused = true
                    vm.sayCaptureFailed()
                }
            },
        )
    }

    // No frames come while the camera is away: what the last one showed is over.
    LaunchedEffect(away) {
        if (away) {
            outline = null
            progress = 0f
        }
    }

    fun onFrame(pts: FloatArray?) {
        val diag = hypot(previewView.width.toFloat(), previewView.height.toFloat()).coerceAtLeast(1f)
        val now = SystemClock.uptimeMillis()
        if (pts == null) {
            missed++
            if (missed > MISSED_FRAMES) {
                outline = null
                progress = 0f
                autoPaused = false
                // Page gone: the next one may be captured.
                if (lastCaptured != null || now - lastShotAt > SAME_PAGE_MS) armed = true
            }
            return
        }
        missed = 0
        lastActive = now
        val prev = outline
        val jump = prev?.let { maxDelta(it, pts) } ?: Float.MAX_VALUE
        outline = if (prev == null || jump > 0.12f * diag) pts else FloatArray(8) { prev[it] + (pts[it] - prev[it]) * SMOOTHING }
        if (jump > 0.02f * diag) steadySince = now
        if (!armed) {
            val ref = lastCaptured
            when {
                ref != null -> if (maxDelta(ref, pts) > 0.10f * diag) armed = true
                // The photo was taken before the page was found: right after it, this is still the same page.
                now - lastShotAt < SAME_PAGE_MS -> lastCaptured = pts
                else -> armed = true
            }
        }
        // Read from the settings each time: this runs for as long as the camera does, and Auto can be switched meanwhile.
        progress = if (vm.settings.autoCapture && armed && !autoPaused && !busy && isLive) {
            ((now - steadySince).toFloat() / vm.settings.captureSpeed.holdMs).coerceIn(0f, 1f)
        } else {
            0f
        }
        if (progress >= 1f) takePhoto()
    }

    DisposableEffect(owner, attempt) {
        var gone = false
        val executor = Executors.newSingleThreadExecutor()
        val future = ProcessCameraProvider.getInstance(ctx)
        var provider: ProcessCameraProvider? = null
        future.addListener({
            if (gone) return@addListener  // left before the camera was ready
            val p = try {
                future.get()
            } catch (_: Exception) {
                failed = true
                return@addListener
            }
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
                // Too close to the paper, the outline is only the edge of the picture; an unsure one would not be cut out.
                val det = runCatching {
                    vm.engine.detect(plane.buffer, proxy.width, proxy.height, 4, plane.rowStride)
                }.getOrNull()?.takeIf { Integer.bitCount(it.cut) <= 2 && it.toCrop(proxy.width, proxy.height) != null }
                // The outline is in the coordinates of the frame as it comes from the camera, not turned upright.
                val source = ImageProxyTransformFactory().getOutputTransform(proxy)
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
            } catch (_: Exception) {
                failed = true
            }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            gone = true
            provider?.unbindAll()
            executor.shutdown()
        }
    }
    // The light goes out whenever the camera pauses: show what it does, not what was asked.
    DisposableEffect(camera) {
        val state = camera?.cameraInfo?.torchState
        val watch = Observer<Int> { torch = it == TorchState.ON }
        state?.observeForever(watch)
        val health = camera?.cameraInfo?.cameraState
        val watchHealth = Observer<CameraState> { interrupted = it.error != null }
        health?.observeForever(watchHealth)
        onDispose {
            state?.removeObserver(watch)
            health?.removeObserver(watchHealth)
        }
    }
    // Light status bar icons over the dark picture, whatever the theme.
    val view = LocalView.current
    DisposableEffect(view) {
        val bars = ctx.findActivity()?.window?.let { WindowCompat.getInsetsController(it, view) }
        val status = bars?.isAppearanceLightStatusBars == true
        val nav = bars?.isAppearanceLightNavigationBars == true
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            bars?.isAppearanceLightStatusBars = status
            bars?.isAppearanceLightNavigationBars = nav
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
                vm.settings.autoCapture && !autoPaused -> R.string.camera_hint_found
                else -> R.string.camera_hint_manual
            }
        }
    }
    val holding by remember { derivedStateOf { progress > 0f } }
    val phase = wavePhase(holding)

    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris -> vm.importUris(uris) }
    var pictureAt by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().then(if (awake) Modifier.keepScreenOn() else Modifier).background(Color.Black)) {
        val short = isShortWindow()
        val controls = WindowInsets.safeDrawing
        // In a short window the dock is at the end, so the top row stops before it.
        val dock = if (short) 132.dp else 0.dp

        // The whole photo is shown, 3:4 like the camera takes it, never a cut-out: what is
        // on screen is what the page gets. It sits between the controls where there is room.
        val wide = maxWidth > maxHeight
        val ratio = if (wide) 4f / 3f else 3f / 4f
        val pictureW = minOf(maxWidth - dock, maxHeight * ratio)
        val pictureH = pictureW / ratio
        val insets = controls.asPaddingValues()
        val topBar = insets.calculateTopPadding() + TOP_BAR
        val free = maxHeight - pictureH - insets.calculateBottomPadding() - DOCK_HEIGHT
        val hintOutside = !short && free >= topBar + HINT_HEIGHT
        val pictureTop = if (short) (maxHeight - pictureH) / 2 else free.coerceIn(0.dp, if (hintOutside) topBar + HINT_HEIGHT else topBar)
        Box(
            Modifier.offset(x = (maxWidth - dock - pictureW) / 2, y = pictureTop).size(pictureW, pictureH)
                .onGloballyPositioned { pictureAt = it.positionInRoot() }.clipToBounds(),
        ) {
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
                            lineTo(x, level + amp * sin((x - left) / (right - left).coerceAtLeast(1f) * 2f * PI.toFloat() * 1.5f + phase.value))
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
        }
        if (away) Column(
            Modifier.offset(x = (maxWidth - dock - pictureW) / 2, y = pictureTop).size(pictureW, pictureH)
                .background(Color.Black.copy(alpha = 0.8f)).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        ) {
            Text(
                stringResource(R.string.camera_error), color = Color.White, textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Button(onClick = { pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                Text(stringResource(R.string.action_import))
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
                    val x0 = from[2 * k] + pictureAt.x
                    val y0 = from[2 * k + 1] + pictureAt.y
                    val x = x0 + (to[2 * k] - x0) * t
                    val y = y0 + (to[2 * k + 1] - y0) * t
                    if (k == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
            drawPath(path, Color.White.copy(alpha = 0.85f * (1f - t * 0.8f)))
            drawPath(path, ready.copy(alpha = 1f - t * 0.8f), style = Stroke(2.dp.toPx()))
        }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = flash.value }.background(Color.White))

        // Status sits beside or under the controls, never over the page.
        val spoken = stringResource(hint)
        val status = @Composable {
            if (!away) AnimatedContent(
                targetState = hint,
                transitionSpec = {
                    (fadeIn(tween(220)) + slideInVertically(tween(260, easing = Motion.EmphasizedDecelerate)) { -it / 2 }) togetherWith
                        (fadeOut(tween(140)) + slideOutVertically(tween(180)) { -it / 2 })
                },
                // Announced as it changes, for people who cannot see the outline.
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = spoken
                    liveRegion = LiveRegionMode.Polite
                },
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
                        else -> Box(Modifier.size(8.dp).background(ready, CircleShape))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(h),
                        color = if (h == R.string.camera_hint_next) sem.captureSuccess else Color.White,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
        val autoLabel = stringResource(R.string.settings_auto_capture)

        // Top: close, light and auto capture.
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth()
                .windowInsetsPadding(controls.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(start = 16.dp, top = 8.dp, end = 16.dp + dock),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIcon(R.drawable.ic_close, stringResource(R.string.camera_close), Modifier.clickable(role = Role.Button) { leave { vm.back() } })
            Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.TopCenter) { if (short) status() }
            if (camera?.cameraInfo?.hasFlashUnit() == true) RoundIcon(
                if (torch) R.drawable.ic_flash_on else R.drawable.ic_flash_off,
                stringResource(R.string.torch),
                Modifier.toggleable(value = torch, role = Role.Switch) { camera?.cameraControl?.enableTorch(it) },
                active = torch,
            )
            Spacer(Modifier.width(10.dp))
            FilterChip(
                selected = auto,
                onClick = { vm.settings.autoCapture = !auto },
                // Spoken as one thing that is on or off, not as two names.
                label = {
                    Text(
                        stringResource(if (auto) R.string.auto_capture else R.string.manual_capture),
                        Modifier.clearAndSetSemantics { contentDescription = autoLabel },
                    )
                },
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
                modifier = Modifier.heightIn(min = 40.dp),
            )
        }

        if (!short) Box(
            Modifier.align(Alignment.TopCenter)
                .windowInsetsPadding(controls.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(top = if (hintOutside) TOP_BAR + 2.dp else TOP_BAR + 8.dp, start = 16.dp, end = 16.dp),
        ) { status() }

        // The dock: page stack with count, shutter with the hold ring, done.
        val review = { leave { vm.finishCamera() } }
        val reviewLabel = pluralStringResource(R.plurals.review_pages, pages.size, pages.size)
        val stack: @Composable (Modifier) -> Unit = { m ->
            Box(
                m.size(width = 46.dp, height = 58.dp)
                    .onGloballyPositioned { stackRect = it.boundsInRoot() }
                    .graphicsLayer { scaleX = stackBump.value; scaleY = stackBump.value }
                    .pressScale()
                    .then(if (pages.isEmpty()) Modifier else Modifier.clickable(role = Role.Button, onClick = review))
                    .clearAndSetSemantics {
                        if (pages.isNotEmpty()) {
                            contentDescription = reviewLabel
                            // Spoken after every photo: the sign that it was taken.
                            liveRegion = LiveRegionMode.Polite
                            role = Role.Button
                            onClick { review(); true }
                        }
                    },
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
        }
        val captureLabel = stringResource(R.string.action_capture)
        val shutter: @Composable (Modifier) -> Unit = { m ->
            Box(
                m.size(76.dp)
                    .pressScale(0.88f)
                    .clip(CircleShape)
                    .clickable(enabled = !busy && camera != null && !away, role = Role.Button) { takePhoto() }
                    .semantics { contentDescription = captureLabel },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 4.dp.toPx()
                    val p = progress
                    // A dark disc keeps the white ring visible over white paper.
                    drawCircle(scrim.copy(alpha = 0.55f))
                    drawCircle(Color.White, radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
                    if (p > 0f) {
                        drawArc(
                            lerp(ready, lock, (p / 0.7f).coerceIn(0f, 1f)), -90f, 360f * p, useCenter = false,
                            topLeft = Offset(stroke / 2, stroke / 2),
                            size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                            style = Stroke(stroke, cap = StrokeCap.Round),
                        )
                    }
                    // Pale until the camera can take a photo.
                    val usable = camera != null && !away
                    drawCircle(Color.White.copy(alpha = if (usable) 1f else 0.35f), radius = 30.dp.toPx() * (if (busy) 0.86f else 1f))
                }
            }
        }
        val done: @Composable (Modifier) -> Unit = { m ->
            Button(
                onClick = review,
                enabled = pages.isNotEmpty() || busy || vm.pendingAdds > 0,
                contentPadding = PaddingValues(horizontal = 16.dp),
                modifier = m.heightIn(min = 48.dp).pressScale(),
                colors = ButtonDefaults.buttonColors(disabledContainerColor = Color.White.copy(alpha = 0.15f), disabledContentColor = Color.White.copy(alpha = 0.6f)),
            ) {
                if (leaving != null) CircularProgressIndicator(Modifier.size(20.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                else Text(stringResource(R.string.action_done_short), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
        val shade = listOf(Color.Transparent, scrim.copy(alpha = 0.6f), scrim.copy(alpha = 0.9f))
        if (short) {
            Column(
                Modifier.align(Alignment.CenterEnd).fillMaxHeight().background(Brush.horizontalGradient(shade))
                    .windowInsetsPadding(controls.only(WindowInsetsSides.Vertical + WindowInsetsSides.End))
                    .width(dock).padding(vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                done(Modifier)
                shutter(Modifier)
                stack(Modifier)
            }
        } else {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(shade))
                    .windowInsetsPadding(controls.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 20.dp),
            ) {
                stack(Modifier.align(Alignment.CenterStart))
                shutter(Modifier.align(Alignment.Center))
                done(Modifier.align(Alignment.CenterEnd))
            }
        }
        SnackbarHost(
            LocalSnackbar.current,
            Modifier.align(Alignment.BottomCenter).windowInsetsPadding(controls).padding(bottom = if (short) 0.dp else 128.dp, end = dock),
        )
    }
}

/** The moving water line, animated only while the shot is being held. */
@Composable
private fun wavePhase(running: Boolean): State<Float> =
    if (running) {
        rememberInfiniteTransition(label = "wave")
            .animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "phase")
    } else {
        remember { mutableFloatStateOf(0f) }
    }

/** A round translucent icon button for the camera overlay. */
@Composable
private fun RoundIcon(icon: Int, description: String, action: Modifier, active: Boolean = false) {
    Box(
        Modifier.size(48.dp).clip(CircleShape)
            .background(if (active) Aqua.colors.captureEdgeLock else Aqua.colors.cameraScrimDark.copy(alpha = 0.68f))
            .border(1.dp, Color.White.copy(alpha = if (active) 0f else 0.14f), CircleShape)
            .then(action),
        contentAlignment = Alignment.Center,
    ) {
        Ic(icon, description, Modifier.size(22.dp), tint = if (active) Color(0xFF301800) else Color.White)
    }
}

/** The same outline, starting with the corner that is at the top left of the screen. */
private fun FloatArray.fromTopLeft(): FloatArray {
    val first = (0 until 4).minBy { this[2 * it] + this[2 * it + 1] }
    return FloatArray(8) { this[(2 * first + it) % 8] }
}

private fun maxDelta(a: FloatArray, b: FloatArray): Float {
    var m = 0f
    for (i in a.indices step 2) m = maxOf(m, hypot(a[i] - b[i], a[i + 1] - b[i + 1]))
    return m
}
