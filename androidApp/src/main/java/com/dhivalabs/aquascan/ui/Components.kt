// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.content.ActivityNotFoundException
import android.view.View
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import com.dhivalabs.aquascan.Work
import com.dhivalabs.aquascan.core.Page
import kotlinx.coroutines.launch

/** A Material icon from res/drawable. */
@Composable
fun Ic(@DrawableRes id: Int, description: String?, modifier: Modifier = Modifier, tint: Color = Color.Unspecified) {
    Icon(
        painterResource(id),
        contentDescription = description,
        modifier = modifier,
        tint = if (tint == Color.Unspecified) LocalContentColor.current else tint,
    )
}

@Composable
fun IconAction(@DrawableRes id: Int, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) { Ic(id, description) }
}

/** An icon over a short label, for editing toolbars. */
@Composable
fun ToolButton(@DrawableRes id: Int, label: String, enabled: Boolean = true, tint: Color = Color.Unspecified, onClick: () -> Unit) {
    Column(
        Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).alpha(if (enabled) 1f else 0.38f)
            .pressScale(0.9f)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Ic(id, null, Modifier.size(22.dp), tint = tint)
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (tint == Color.Unspecified) Color.Unspecified else tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Shrinks a little while pressed and springs back on release, so every
 * touch gets an immediate physical answer. Works with any clickable after it.
 */
fun Modifier.pressScale(pressed: Float = 0.95f): Modifier = composed {
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    this
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                scope.launch { scale.animateTo(pressed, Motion.press()) }
                waitForUpOrCancellation()
                scope.launch { scale.animateTo(1f, Motion.press()) }
            }
        }
        .graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }
}

/**
 * A rendered page. While a new edit renders, the previous picture stays and
 * the new one cross-fades in, so filters and rotations never flash empty.
 * With [framed], a hairline marks the edge of the paper itself.
 */
@Composable
fun PageImage(
    vm: ScanViewModel,
    page: Page,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
    large: Boolean = false,
    framed: Boolean = false,
) {
    if (page.id in vm.unreadable) {
        UnreadablePhoto(modifier)
        return
    }
    val key = vm.thumbKey(page)
    val initial = (if (large) vm.cachedPreview(page) else null) ?: vm.cachedThumb(page)
    val bmp by produceState(initial ?: vm.lastThumb(page.id), key, large) {
        // Set even when it is cached: after Undo the picture on screen is the one from before.
        if (initial != null) value = initial
        (if (large) vm.preview(page) else vm.thumbnail(page))?.let { value = it }
    }
    Crossfade(bmp, modifier, animationSpec = tween(Motion.FilterCrossfadeMs, easing = FastOutSlowInEasing), label = "page") { b ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (b == null) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
            } else {
                val img = remember(b) { b.asImageBitmap() }
                val frame = if (framed) {
                    Modifier.aspectRatio(b.width.toFloat() / b.height).border(1.dp, Aqua.colors.paperHairline, PaperShape).clip(PaperShape)
                } else {
                    Modifier.fillMaxSize()
                }
                Image(img, null, contentScale = contentScale, modifier = frame)
            }
        }
    }
}

/** Stands in for a page whose photo cannot be decoded. */
@Composable
private fun UnreadablePhoto(modifier: Modifier) {
    Column(
        modifier.background(MaterialTheme.colorScheme.errorContainer).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        Ic(R.drawable.ic_warning, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onErrorContainer)
        Text(
            stringResource(R.string.photo_unreadable),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The app's one place for short notes; every screen shows it where its own bars leave room. */
val LocalSnackbar = staticCompositionLocalOf { SnackbarHostState() }

/**
 * True in a short, wide window such as a phone held sideways. Tools then go
 * beside the pages instead of above and below them.
 */
@Composable
fun isShortWindow(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { size.height.toDp() < 480.dp && size.width.toDp() >= 560.dp }
}

/**
 * Opens one of the system's own screens, like the one to pick a file. It can
 * be missing, switched off by a clean-up tool for example.
 */
fun <I> ActivityResultLauncher<I>.open(input: I, vm: ScanViewModel) {
    try {
        launch(input)
    } catch (_: ActivityNotFoundException) {
        vm.say(R.string.no_file_picker)
    } catch (_: IllegalStateException) {
        // The screen that asked for it is gone.
    }
}

fun ActivityResultLauncher<PickVisualMediaRequest>.openPhotos(vm: ScanViewModel) =
    open(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly), vm)

/** True when the user reads large text: controls stack instead of sharing a row. */
@Composable
fun isLargeText(): Boolean = LocalDensity.current.fontScale >= 1.3f

/** The tool panel at the end of a short window: content that scrolls, and optionally one main action that stays put. */
@Composable
fun SidePanel(width: Dp, modifier: Modifier = Modifier, pinned: (@Composable () -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End)
    Surface(
        modifier.fillMaxHeight(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.windowInsetsPadding(insets).width(width).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
            if (pinned != null) Box(Modifier.fillMaxWidth().padding(top = 12.dp)) { pinned() }
        }
    }
}

/** A filter or option chip; the chosen one is ticked and outlined, not only tinted. */
@Composable
fun ChoiceChip(label: String, selected: Boolean, dot: Color? = null, enabled: Boolean = true, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(label) },
        leadingIcon = when {
            selected -> ({ Ic(R.drawable.ic_check, null, Modifier.size(18.dp)) })
            dot != null -> ({
                Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                    // The hairline keeps the black dot visible in dark theme and the pale one in light.
                    Box(Modifier.size(10.dp).background(dot, CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
                }
            })
            else -> null
        },
        shape = CircleShape,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = enabled, selected = selected,
            borderColor = Color.Transparent, selectedBorderColor = MaterialTheme.colorScheme.primary, selectedBorderWidth = 1.5.dp,
        ),
    )
}

/**
 * Single choice over a few values: a segmented row when every label fits, and
 * chips that wrap when they do not (large text, long translations).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> Int, onSelect: (T) -> Unit) {
    val names = options.map { stringResource(label(it)) }
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val widest = with(LocalDensity.current) { names.maxOf { measurer.measure(it, style, maxLines = 1).size.width }.toDp() }
        val room = maxWidth / options.size - widest - 26.dp  // the button's own padding and border
        if (room < 0.dp) {
            FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEachIndexed { i, o -> ChoiceChip(names[i], selected == o) { onSelect(o) } }
            }
        } else {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                options.forEachIndexed { i, o ->
                    SegmentedButton(
                        selected = selected == o,
                        onClick = { onSelect(o) },
                        shape = SegmentedButtonDefaults.itemShape(i, options.size),
                        icon = { if (room >= 26.dp) SegmentedButtonDefaults.Icon(selected == o) },
                    ) { Text(names[i], maxLines = 1) }
                }
            }
        }
    }
}

/** A title, an optional explanation and a switch, as one control. */
@Composable
fun SwitchRow(title: String, hint: String?, checked: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/**
 * For every dialog and sheet with a text field: keeps what is typed there from
 * password managers. They are windows of their own, which what MainActivity
 * sets for its window does not reach.
 */
@Composable
fun NoAutofill() {
    val view = LocalView.current
    SideEffect { view.rootView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS }
}

/** The words of a dialog. They scroll when large text leaves too little room. */
@Composable
fun DialogText(text: String) = Text(text, Modifier.verticalScroll(rememberScrollState()))

/** Asks before something is deleted for good. */
@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, dismiss: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Ic(R.drawable.ic_delete, null) },
        title = { Text(title) },
        text = { DialogText(text) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(confirm, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss) } },
    )
}

/** A long job: what runs, how far it is, and a way out. Editing waits underneath. */
@Composable
fun WorkDialog(work: Work, onCancel: () -> Unit) {
    val title = stringResource(
        when {
            work.cancelling -> R.string.work_stopping
            work.kind == Work.Kind.EXPORT -> R.string.work_export
            work.kind == Work.Kind.READ_TEXT -> R.string.work_read
            else -> R.string.work_import
        },
    )
    val progress by animateFloatAsState(work.done.toFloat() / work.total.coerceAtLeast(1), label = "work")
    // Only the button cancels: a stray back swipe must not end minutes of work.
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.widthIn(min = 280.dp, max = 360.dp).verticalScroll(rememberScrollState()).padding(24.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.page_of, (work.done + 1).coerceAtMost(work.total), work.total),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = Tnum),
                )
                Spacer(Modifier.height(16.dp))
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(8.dp), drawStopIndicator = {})
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(R.string.work_keep_open),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = onCancel, enabled = !work.cancelling, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.cancel))
                }
            }
        }
    }
}
