// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan

import android.app.ActivityManager
import android.graphics.Color as AColor
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import com.dhivalabs.aquascan.ui.AquaScanTheme
import com.dhivalabs.aquascan.ui.CameraScreen
import com.dhivalabs.aquascan.ui.CropScreen
import com.dhivalabs.aquascan.ui.LibraryScreen
import com.dhivalabs.aquascan.ui.LocalSnackbar
import com.dhivalabs.aquascan.ui.Motion
import com.dhivalabs.aquascan.ui.PageScreen
import com.dhivalabs.aquascan.ui.RereadDialog
import com.dhivalabs.aquascan.ui.ReviewScreen
import com.dhivalabs.aquascan.ui.SettingsScreen
import com.dhivalabs.aquascan.ui.TextScreen
import com.dhivalabs.aquascan.ui.WorkDialog
import com.dhivalabs.aquascan.ui.isDarkTheme
import com.dhivalabs.aquascan.ui.sharePdf
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val vm: ScanViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isSecondWindow()) return
        enableEdgeToEdge()
        // Documents are private: keep them out of screenshots and the recents preview.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        // Nothing here is for a password manager, which would be handed the text on the screen. See also NoAutofill.
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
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
        // The start screen stays up until there is something to show, instead of an empty page.
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (vm.ready) content.viewTreeObserver.removeOnPreDrawListener(this)
                return vm.ready
            }
        })
    }

    /**
     * There is one unfinished scan, and two windows would each edit their own
     * copy of it. A second one makes way for the first. The usual "singleTask"
     * does the same, but also closes the photo picker when the user comes back
     * to it through the app's icon.
     */
    private fun isSecondWindow(): Boolean {
        if (!isTaskRoot) {
            finish()
            return true
        }
        val first = getSystemService(ActivityManager::class.java).appTasks.firstOrNull { task ->
            runCatching {
                val info = task.taskInfo
                @Suppress("DEPRECATION") // taskId needs Android 10
                info != null && info.persistentId != taskId && info.baseActivity?.className == javaClass.name
            }.getOrDefault(false)  // the task has just gone
        } ?: return false
        finishAndRemoveTask()
        first.moveToFront()
        return true
    }
}

/** How deep a screen sits; moving deeper slides forward, shallower slides back. */
private val Screen.depth: Int
    get() = when (this) {
        Screen.Library -> 0
        Screen.Settings, Screen.Review -> 1
        else -> 2
    }

/** What identifies a screen's saved state (scroll position, typed text, moved corners). */
private val Screen.key: String
    get() = when (this) {
        is Screen.Crop -> "crop:$pageId"
        is Screen.Page -> "page:$pageId"
        else -> javaClass.name
    }

private val Screen.title: Int
    get() = when (this) {
        Screen.Library -> R.string.library_title
        Screen.Camera -> R.string.camera_title
        Screen.Review -> R.string.review_title
        is Screen.Crop -> R.string.crop_title
        is Screen.Page -> R.string.page_title
        Screen.Text -> R.string.text_title
        Screen.Settings -> R.string.settings_title
    }

@Composable
private fun App(vm: ScanViewModel) {
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        launch { vm.messages.collect { snackbar.showSnackbar(it, duration = SnackbarDuration.Long) } }
        // Announce a freshly saved PDF once, with a shortcut to share it.
        snapshotFlow { vm.exportNotice }.filterNotNull().collect { saved ->
            vm.exportNotice = null
            val encrypted = withContext(Dispatchers.IO) { vm.storage.isEncrypted(saved) }
            val r = snackbar.showSnackbar(
                ctx.getString(if (encrypted) R.string.export_done else R.string.export_done_plain, saved.nameWithoutExtension),
                actionLabel = ctx.getString(R.string.action_share),
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            // It may have been renamed or deleted while the note was up.
            if (r == SnackbarResult.ActionPerformed) (if (saved.isFile) saved else vm.lastExport)?.let { sharePdf(ctx, it) }
        }
    }
    Surface(
        Modifier.fillMaxSize().then(if (vm.work != null) Modifier.keepScreenOn() else Modifier),
        color = MaterialTheme.colorScheme.background,
    ) {
        // The library and an unfinished scan are read first, so the app opens where it was left.
        if (vm.ready) CompositionLocalProvider(LocalSnackbar provides snackbar) { Screens(vm) }
    }
    if (vm.rereading != null) {
        RereadDialog(onAnswer = { vm.answerRereading(it) }, onOpen = if (vm.screen == Screen.Text) null else ({ vm.openTextAsItIs() }))
    }
    val work = vm.work
    if (work != null) {
        // Quick jobs end before the dialog would only flash; touches are blocked from the start.
        val shown by produceState(false) { delay(300); value = true }
        if (shown) WorkDialog(work, onCancel = { vm.cancelWork() })
    }
}

@Composable
private fun Screens(vm: ScanViewModel) {
    // Screens keep their place while they are on the way back; a closed screen starts fresh next time.
    val states = rememberSaveableStateHolder()
    val seen = remember { mutableSetOf<String>() }
    LaunchedEffect(vm.screen) {
        val open = vm.openScreens.map { it.key }.toSet()
        (seen - open).forEach { states.removeState(it); seen.remove(it) }
    }
    // A seekable transition lets the back gesture scrub the real animation:
    // the previous screen slides in under the finger, Android 14+ style.
    val nav = remember { SeekableTransitionState(vm.screen) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(vm.screen) {
        if (nav.targetState != vm.screen || nav.currentState != vm.screen) nav.animateTo(vm.screen)
    }
    PredictiveBackHandler(enabled = vm.canGoBack && !vm.consumesBack) { events ->
        val target = vm.previousScreen ?: Screen.Library
        try {
            events.collect { e -> nav.seekTo(Motion.EmphasizedDecelerate.transform(e.progress) * 0.9f, target) }
            vm.back()
        } catch (e: CancellationException) {
            // Let go half way: slide back. This coroutine is over, so another one has to do it.
            scope.launch { if (nav.targetState != vm.screen || nav.currentState != vm.screen) nav.animateTo(vm.screen) }
            throw e
        }
    }
    // At the root, the system's own back-to-home animation leaves the app. Before
    // Android 12 that would also end it; stepping into the background is quicker to return from.
    if (Build.VERSION.SDK_INT < 31) {
        val activity = LocalActivity.current
        BackHandler(enabled = !vm.canGoBack && !vm.consumesBack) { activity?.moveTaskToBack(true) }
    }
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
        // By name: a class object has another hash in every run of the app, and saved state would not be found again.
        contentKey = { it.javaClass.name },
    ) { s ->
        // While screens change places, and under a running job, taps are ignored:
        // the second half of a double tap must not land on whatever slides in.
        val live = s == vm.screen && transition.currentState == s && vm.work == null
        val title = stringResource(s.title)
        Surface(
            // Screen readers say the name of a screen as it opens.
            Modifier.fillMaxSize().semantics { if (s == vm.screen) paneTitle = title }.pointerInput(live) {
                if (!live) awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            },
            color = MaterialTheme.colorScheme.background,
        ) {
            SideEffect { seen.add(s.key) }
            states.SaveableStateProvider(s.key) {
                when (s) {
                    Screen.Library -> LibraryScreen(vm)
                    // No photo by itself under a running job, or while the back gesture is pulling the next screen in.
                    Screen.Camera -> CameraScreen(vm, live = s == vm.screen && transition.targetState == s && vm.work == null)
                    Screen.Review -> ReviewScreen(vm)
                    is Screen.Crop -> CropScreen(vm, s.pageId)
                    is Screen.Page -> PageScreen(vm, s.pageId)
                    Screen.Text -> TextScreen(vm)
                    Screen.Settings -> SettingsScreen(vm)
                }
            }
        }
    }
}
