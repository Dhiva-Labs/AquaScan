// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import com.dhivalabs.aquascan.ui.Motion
import com.dhivalabs.aquascan.ui.PageScreen
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import android.graphics.Color as AColor
import com.dhivalabs.aquascan.ui.AquaScanTheme
import com.dhivalabs.aquascan.ui.CameraScreen
import com.dhivalabs.aquascan.ui.CropScreen
import com.dhivalabs.aquascan.ui.LibraryScreen
import com.dhivalabs.aquascan.ui.ReviewScreen
import com.dhivalabs.aquascan.ui.SettingsScreen
import com.dhivalabs.aquascan.ui.isDarkTheme
import com.dhivalabs.aquascan.ui.TextScreen

class MainActivity : ComponentActivity() {
    private val vm: ScanViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Documents are private: keep them out of screenshots and the recents preview.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        setContent {
            val dark = isDarkTheme(vm.settings)
            // Status and navigation bar icons follow the app's theme, not only the system's.
            DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(AColor.TRANSPARENT, AColor.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(AColor.TRANSPARENT, AColor.TRANSPARENT) { dark },
                )
                onDispose {}
            }
            AquaScanTheme(vm.settings) {
                App(vm)
            }
        }
    }
}

/** How deep a screen sits; moving deeper slides forward, shallower slides back. */
private val Screen.depth: Int
    get() = when (this) {
        Screen.Library -> 0
        Screen.Settings, Screen.Review -> 1
        else -> 2
    }

@Composable
private fun App(vm: ScanViewModel) {
    // A seekable transition lets the back gesture scrub the real animation:
    // the previous screen slides in under the finger, Android 14+ style.
    val nav = remember { SeekableTransitionState(vm.screen) }
    LaunchedEffect(vm.screen) {
        if (nav.targetState != vm.screen || nav.currentState != vm.screen) nav.animateTo(vm.screen)
    }
    PredictiveBackHandler(enabled = vm.canGoBack && !vm.consumesBack) { events ->
        val target = vm.previousScreen ?: Screen.Library
        try {
            events.collect { e -> nav.seekTo(Motion.EmphasizedDecelerate.transform(e.progress) * 0.9f, target) }
            vm.back()
        } catch (e: CancellationException) {
            nav.animateTo(vm.screen)
            throw e
        }
    }
    // At the root, the system's own back-to-home animation closes the app.
    val transition = rememberTransition(nav, label = "screen")
    transition.AnimatedContent(
        transitionSpec = {
            val forward = targetState.depth > initialState.depth
            val enter = tween<IntOffset>(Motion.ScreenEnterMs, easing = Motion.EmphasizedDecelerate)
            val exit = tween<IntOffset>(Motion.ScreenExitMs, easing = Motion.EmphasizedDecelerate)
            when {
                targetState == Screen.Camera -> (
                    fadeIn(tween(Motion.CameraOpenMs, easing = Motion.EmphasizedDecelerate)) +
                        scaleIn(tween(Motion.CameraOpenMs, easing = Motion.EmphasizedDecelerate), initialScale = 0.9f)
                    ) togetherWith fadeOut(tween(160))
                initialState == Screen.Camera -> fadeIn(tween(Motion.ScreenEnterMs, 40)) togetherWith (
                    fadeOut(tween(Motion.CameraCloseMs, easing = Motion.EmphasizedAccelerate)) +
                        scaleOut(tween(Motion.CameraCloseMs, easing = Motion.EmphasizedAccelerate), targetScale = 0.9f)
                    )
                forward -> (slideInHorizontally(enter) { (it * 0.24f).toInt() } + fadeIn(tween(Motion.ScreenEnterMs))) togetherWith
                    (slideOutHorizontally(exit) { -(it * 0.24f).toInt() } + fadeOut(tween(Motion.ScreenExitMs)))
                else -> (slideInHorizontally(enter) { -(it * 0.24f).toInt() } + fadeIn(tween(Motion.ScreenEnterMs))) togetherWith
                    (slideOutHorizontally(exit) { (it * 0.24f).toInt() } + fadeOut(tween(Motion.ScreenExitMs)))
            }.using(SizeTransform(clip = false)).apply {
                targetContentZIndex = if (forward || targetState == Screen.Camera) 1f else 0f
            }
        },
        contentKey = { it::class },
    ) { s ->
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            when (s) {
                Screen.Library -> LibraryScreen(vm)
                Screen.Camera -> CameraScreen(vm)
                Screen.Review -> ReviewScreen(vm)
                is Screen.Crop -> CropScreen(vm, s.pageId)
                is Screen.Page -> PageScreen(vm, s.pageId)
                Screen.Text -> TextScreen(vm)
                Screen.Settings -> SettingsScreen(vm)
            }
        }
    }
}
