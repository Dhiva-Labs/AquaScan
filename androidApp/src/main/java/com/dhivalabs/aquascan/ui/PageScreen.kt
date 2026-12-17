// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import com.dhivalabs.aquascan.Screen
import com.dhivalabs.aquascan.core.Page
import com.dhivalabs.aquascan.core.ScanFilter
import kotlin.math.absoluteValue

/**
 * One page at a time, full screen. Swipe between pages; the look, rotation,
 * corners and delete apply to the page in view.
 */
@Composable
fun PageScreen(vm: ScanViewModel, pageId: String) {
    @Suppress("UNUSED_VARIABLE") val rev = vm.revision
    val pages = vm.document.pages
    if (pages.isEmpty()) {
        LaunchedEffect(Unit) { vm.back() }
        return
    }
    val start = remember(pageId) { pages.indexOfFirst { it.id == pageId }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = start) { pages.size }
    val current = pages[pager.currentPage.coerceIn(0, pages.size - 1)]

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconAction(R.drawable.ic_arrow_back, stringResource(R.string.action_back)) { vm.back() }
            Text(
                stringResource(R.string.page_of, pager.currentPage + 1, pages.size),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            IconAction(R.drawable.ic_undo, stringResource(R.string.action_undo), enabled = vm.document.canUndo) { vm.mutate { undo() } }
            IconAction(R.drawable.ic_redo, stringResource(R.string.action_redo), enabled = vm.document.canRedo) { vm.mutate { redo() } }
        }

        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = 28.dp),
            pageSpacing = 16.dp,
            key = { pages.getOrNull(it)?.id ?: it },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { i ->
            val page = pages.getOrNull(i) ?: return@HorizontalPager
            // Neighbouring pages sit back a little and come forward as they are swiped in.
            val distance = (pager.currentPage - i + pager.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
            Box(
                Modifier.fillMaxSize().padding(vertical = 16.dp).graphicsLayer {
                    val s = lerp(1f, 0.9f, distance)
                    scaleX = s
                    scaleY = s
                    alpha = lerp(1f, 0.55f, distance)
                },
                contentAlignment = Alignment.Center,
            ) {
                PageImage(
                    vm, page, ContentScale.Fit,
                    Modifier.fillMaxSize().clickable(interactionSource = null, indication = null) { vm.go(Screen.Crop(page.id)) },
                    large = true,
                )
            }
        }

        Column(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)
                .navigationBarsPadding().padding(top = 14.dp, bottom = 10.dp),
        ) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(ScanFilter.entries, key = { it.name }) { f ->
                    FilterSwatch(vm, current, f, selected = current.edit.filter == f) {
                        vm.mutate { setFilter(setOf(current.id), f) }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceAround) {
                ToolButton(R.drawable.ic_rotate, stringResource(R.string.action_rotate)) { vm.mutate { rotate(setOf(current.id), 1) } }
                ToolButton(R.drawable.ic_crop, stringResource(R.string.action_crop)) { vm.go(Screen.Crop(current.id)) }
                ToolButton(R.drawable.ic_copy, stringResource(R.string.action_duplicate)) {
                    vm.mutate { duplicate(current.id, java.util.UUID.randomUUID().toString()) }
                }
                ToolButton(R.drawable.ic_delete, stringResource(R.string.action_delete)) {
                    val last = pages.size == 1
                    vm.mutate { remove(setOf(current.id)) }
                    if (last) vm.back()
                }
            }
        }
    }
}

/** A small live preview of one look, so choosing a filter is seeing it. */
@Composable
private fun FilterSwatch(vm: ScanViewModel, page: Page, filter: ScanFilter, selected: Boolean, onClick: () -> Unit) {
    val sample by produceState<android.graphics.Bitmap?>(null, page.sourceKey, page.edit.crop, page.edit.rotation, filter) {
        value = vm.filterSample(page, filter)
    }
    val border by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        label = "swatchBorder",
    )
    val lift by animateFloatAsState(if (selected) 1f else 0f, Motion.bouncy(), label = "swatchLift")
    Column(
        Modifier.width(64.dp).pressScale(0.9f).clickable(interactionSource = null, indication = null, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(width = 56.dp, height = 72.dp)
                .graphicsLayer { translationY = -4.dp.toPx() * lift }
                .shadow((2 + 4 * lift).dp, PaperShape)
                .clip(PaperShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .border((1 + lift).dp, border, PaperShape),
        ) {
            sample?.let { b ->
                val img = remember(b) { b.asImageBitmap() }
                Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(filter.label()),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}
