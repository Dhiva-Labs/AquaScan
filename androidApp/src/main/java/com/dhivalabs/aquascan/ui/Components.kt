// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import com.dhivalabs.aquascan.ScanViewModel
import com.dhivalabs.aquascan.core.Page
import kotlinx.coroutines.launch

/** A Material icon from res/drawable. */
@Composable
fun Ic(@DrawableRes id: Int, description: String?, modifier: Modifier = Modifier, tint: Color = Color.Unspecified) {
    Icon(
        painterResource(id),
        contentDescription = description,
        modifier = modifier,
        tint = if (tint == Color.Unspecified) androidx.compose.material3.LocalContentColor.current else tint,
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
        Modifier.widthIn(min = 64.dp).heightIn(min = 48.dp).alpha(if (enabled) 1f else 0.38f)
            .pressScale(0.9f)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Ic(id, null, Modifier.size(22.dp), tint = tint)
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (tint == Color.Unspecified) androidx.compose.ui.graphics.Color.Unspecified else tint,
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
    val scale = remember { androidx.compose.animation.core.Animatable(1f) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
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
 */
@Composable
fun PageImage(
    vm: ScanViewModel,
    page: Page,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
    large: Boolean = false,
) {
    val key = vm.thumbKey(page)
    val initial = (if (large) vm.cachedPreview(page) else null) ?: vm.cachedThumb(page)
    val bmp by produceState(initial ?: vm.lastThumb(page.id), key, large) {
        if (initial != null && !large) return@produceState
        (if (large) vm.preview(page) else vm.thumbnail(page))?.let { value = it }
    }
    Crossfade(bmp, modifier, animationSpec = tween(Motion.FilterCrossfadeMs, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "page") { b ->
        if (b == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
            }
        } else {
            val img = remember(b) { b.asImageBitmap() }
            Image(img, null, contentScale = contentScale, modifier = Modifier.fillMaxSize())
        }
    }
}
