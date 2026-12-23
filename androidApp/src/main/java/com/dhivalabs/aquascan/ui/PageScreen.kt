// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
        // The last page was deleted: back to the review, where it can be undone.
        LaunchedEffect(Unit) { if (vm.screen is Screen.Page) vm.back() }
        return
    }
    val start = remember { pages.indexOfFirst { it.id == pageId }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = start) { pages.size }
    val current = pages[pager.currentPage.coerceIn(0, pages.size - 1)]
    val readable = current.id !in vm.unreadable
    val short = isShortWindow()

    val header: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_arrow_back, stringResource(R.string.action_back)) { vm.back() }
            Text(
                stringResource(R.string.page_of, pager.currentPage.coerceAtMost(pages.size - 1) + 1, pages.size),
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = Tnum),
                modifier = Modifier.weight(1f),
            )
            IconAction(R.drawable.ic_undo, stringResource(R.string.action_undo), enabled = vm.document.canUndo) { vm.mutate { undo() } }
            IconAction(R.drawable.ic_redo, stringResource(R.string.action_redo), enabled = vm.document.canRedo) { vm.mutate { redo() } }
        }
    }
    val viewer: @Composable (Modifier) -> Unit = { m ->
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = 32.dp),
            pageSpacing = 16.dp,
            key = { pages.getOrNull(it)?.id ?: it },
            modifier = m,
        ) { i ->
            val page = pages.getOrNull(i) ?: return@HorizontalPager
            val label = stringResource(if (page.id in vm.unreadable) R.string.page_unreadable_label else R.string.page_of, i + 1, pages.size)
            val cropLabel = stringResource(R.string.action_crop)
            Box(
                Modifier.fillMaxSize().padding(vertical = if (short) 8.dp else 16.dp).graphicsLayer {
                    // Neighbouring pages sit back a little and come forward as they are swiped in.
                    val distance = (pager.currentPage - i + pager.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
                    val s = lerp(1f, 0.88f, distance)
                    scaleX = s
                    scaleY = s
                    alpha = lerp(1f, 0.45f, distance)
                },
            ) {
                PageImage(
                    vm, page, ContentScale.Fit,
                    Modifier.fillMaxSize().semantics { contentDescription = label }
                        .clickable(interactionSource = null, indication = null, enabled = page.id !in vm.unreadable, onClickLabel = cropLabel) {
                            vm.go(Screen.Crop(page.id))
                        },
                    large = true,
                    framed = true,
                )
            }
        }
    }
    val swatches: List<@Composable () -> Unit> = ScanFilter.entries.map { f ->
        {
            FilterSwatch(vm, current, f, selected = current.edit.filter == f) { vm.mutate { setFilter(setOf(current.id), f) } }
        }
    }
    val tools: @Composable () -> Unit = {
        ToolButton(R.drawable.ic_rotate, stringResource(R.string.action_rotate), enabled = readable) { vm.mutate { rotate(setOf(current.id), 1) } }
        ToolButton(R.drawable.ic_crop, stringResource(R.string.action_crop), enabled = readable) { vm.go(Screen.Crop(current.id)) }
        ToolButton(R.drawable.ic_copy, stringResource(R.string.action_duplicate), enabled = readable) {
            vm.mutate { duplicate(current.id, java.util.UUID.randomUUID().toString()) }
        }
        ToolButton(R.drawable.ic_delete, stringResource(R.string.action_delete), tint = MaterialTheme.colorScheme.error) {
            vm.mutate { remove(setOf(current.id)) }
        }
    }

    // A tone darker than paper, so white pages stand out.
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        val top = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
        if (short) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))) {
                    header()
                    viewer(Modifier.weight(1f).fillMaxWidth())
                }
                SidePanel(248.dp) {
                    // Large looks would push the tools out of sight: then the tools come first.
                    val toolsFirst = isLargeText()
                    val toolRow = @Composable {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { tools() }
                    }
                    if (toolsFirst) toolRow()
                    FlowRow(
                        Modifier.selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) { swatches.forEach { it() } }
                    if (!toolsFirst) toolRow()
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.windowInsetsPadding(top)) { header() }
                viewer(Modifier.weight(1f).fillMaxWidth())
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = TrayShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                            .padding(top = 16.dp, bottom = 10.dp),
                    ) {
                        LazyRow(
                            Modifier.selectableGroup(),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) { items(swatches) { it() } }
                        Spacer(Modifier.height(10.dp))
                        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceAround) { tools() }
                    }
                }
            }
        }
        SnackbarHost(LocalSnackbar.current, Modifier.align(Alignment.TopCenter).windowInsetsPadding(top).padding(top = 48.dp))
    }
}

/** A small live preview of one look, so choosing a filter is seeing it. */
@Composable
private fun FilterSwatch(vm: ScanViewModel, page: Page, filter: ScanFilter, selected: Boolean, onClick: () -> Unit) {
    val sample by produceState<Bitmap?>(null, page.sourceKey, page.edit.crop, page.edit.shape, page.edit.rotation, filter) {
        value = vm.filterSample(page, filter)
    }
    val border by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else Aqua.colors.paperHairline,
        label = "swatchBorder",
    )
    val lift by animateFloatAsState(if (selected) 1f else 0f, Motion.swatchLift(), label = "swatchLift")
    Column(
        Modifier.widthIn(min = 60.dp).pressScale(0.9f).clip(RoundedCornerShape(8.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(top = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(width = 54.dp, height = 68.dp)
                .graphicsLayer { translationY = -4.dp.toPx() * lift }
                .clip(PaperShape)
                .background(Aqua.colors.paperSheet)
                .border((1 + 1.5f * lift).dp, border, PaperShape),
        ) {
            sample?.let { b ->
                val img = remember(b) { b.asImageBitmap() }
                Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(filter.label()),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (selected) FontWeight.SemiBold else null),
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
    }
}
