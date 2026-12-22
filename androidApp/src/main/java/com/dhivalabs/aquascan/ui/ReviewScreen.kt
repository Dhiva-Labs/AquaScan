// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.zIndex
import kotlinx.coroutines.withTimeoutOrNull
import com.dhivalabs.aquascan.PageSizeOption
import com.dhivalabs.aquascan.Quality
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import com.dhivalabs.aquascan.Screen
import com.dhivalabs.aquascan.core.Page
import com.dhivalabs.aquascan.core.ScanFilter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(vm: ScanViewModel) {
    val ctx = LocalContext.current
    @Suppress("UNUSED_VARIABLE") val rev = vm.revision
    val pages = vm.document.pages
    val selected = vm.selection
    var showExport by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        vm.importUris(uris)
    }
    val selecting = selected.isNotEmpty()
    val barColor by animateColorAsState(
        if (selecting) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        tween(220, easing = FastOutSlowInEasing), label = "bar",
    )
    // Back leaves selection first, then the screen.
    DisposableEffect(selecting) {
        vm.consumesBack = selecting
        onDispose { vm.consumesBack = false }
    }
    BackHandler(enabled = selecting) { selected.clear() }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = barColor),
                navigationIcon = {
                    if (selecting) IconAction(R.drawable.ic_close, stringResource(R.string.action_clear_selection)) { selected.clear() }
                    else IconAction(R.drawable.ic_arrow_back, stringResource(R.string.action_back)) { vm.back() }
                },
                title = {
                    if (selecting) Text(stringResource(R.string.selected_count, selected.size))
                    else Column {
                        Text(vm.document.title, maxLines = 1, style = MaterialTheme.typography.titleMedium)
                        Text(
                            pluralStringResource(R.plurals.page_count, pages.size, pages.size),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    IconAction(R.drawable.ic_undo, stringResource(R.string.action_undo), enabled = vm.document.canUndo) {
                        vm.mutate { undo() }
                    }
                    IconAction(R.drawable.ic_redo, stringResource(R.string.action_redo), enabled = vm.document.canRedo) {
                        vm.mutate { redo() }
                    }
                    Box {
                        IconAction(R.drawable.ic_more_vert, stringResource(R.string.action_more)) { menu = true }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(if (selected.size == pages.size) R.string.action_select_none else R.string.action_select_all)) },
                                leadingIcon = { Ic(R.drawable.ic_select_all, null) },
                                onClick = {
                                    menu = false
                                    if (selected.size == pages.size) selected.clear() else {
                                        selected.clear(); selected.addAll(pages.map { it.id })
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_discard)) },
                                leadingIcon = { Ic(R.drawable.ic_delete, null) },
                                onClick = { menu = false; confirmDiscard = true },
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            EditBar(
                vm, pages,
                onAddCamera = { vm.go(Screen.Camera) },
                onImport = { pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onExport = { showExport = true },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            AnimatedVisibility(vm.busyMessage != null) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (!selecting) Text(
                stringResource(R.string.review_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            ReorderableGrid(vm, pages, selected)
        }
    }

    if (showExport) {
        ExportSheet(vm, onDismiss = { showExport = false }) { title, size, quality, searchable ->
            showExport = false
            vm.export(title, size.size, quality, searchable) { out ->
                if (out == null) Toast.makeText(ctx, ctx.getString(R.string.export_failed, ""), Toast.LENGTH_LONG).show()
            }
        }
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            icon = { Ic(R.drawable.ic_delete, null) },
            title = { Text(stringResource(R.string.discard_confirm_title)) },
            text = { Text(stringResource(R.string.discard_confirm_text)) },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; vm.discardScan() }) {
                    Text(stringResource(R.string.action_discard))
                }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/**
 * Page grid. Tap a page to open it; long-press to select; long-press and
 * drag to move it, with the other pages flowing out of the way.
 */
@Composable
private fun ReorderableGrid(vm: ScanViewModel, pages: List<Page>, selected: MutableList<String>) {
    val haptics = LocalHapticFeedback.current
    val grid = rememberLazyGridState()
    val order = remember { mutableStateListOf<String>() }
    var dragging by remember { mutableStateOf<String?>(null) }
    var dragStart by remember { mutableIntStateOf(-1) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    var grab by remember { mutableStateOf(Offset.Zero) }
    if (dragging == null) {
        val ids = pages.map { it.id }
        if (order.toList() != ids) { order.clear(); order.addAll(ids) }
    }
    val byId = pages.associateBy { it.id }
    val longPressMs = LocalViewConfiguration.current.longPressTimeoutMillis

    fun itemAt(pos: Offset) = grid.layoutInfo.visibleItemsInfo.firstOrNull {
        pos.x >= it.offset.x && pos.x < it.offset.x + it.size.width &&
            pos.y >= it.offset.y && pos.y < it.offset.y + it.size.height
    }

    LazyVerticalGrid(
        state = grid,
        columns = GridCells.Adaptive(140.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val early = withTimeoutOrNull(longPressMs) { waitForUpOrCancellation() ?: Unit }
                if (early != null) return@awaitEachGesture  // a tap (handled by the tile) or a scroll
                val hit = itemAt(down.position) ?: return@awaitEachGesture
                val id = hit.key as? String ?: return@awaitEachGesture
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                dragging = id
                dragStart = order.indexOf(id)
                finger = down.position
                grab = down.position - Offset(hit.offset.x.toFloat(), hit.offset.y.toFloat())
                var moved = false
                while (true) {
                    // Initial pass: the tile underneath must not see this as a tap.
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) { c.consume(); break }
                    val d = c.positionChange()
                    c.consume()
                    if (d == Offset.Zero) continue
                    finger += d
                    if (!moved && (finger - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                    val over = itemAt(finger)?.key as? String
                    val from = order.indexOf(id)
                    val to = over?.let { order.indexOf(it) } ?: -1
                    if (to >= 0 && to != from) {
                        order.add(to, order.removeAt(from))
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    }
                }
                val end = order.indexOf(id)
                if (!moved) {
                    vm.toggleSelect(id)
                } else if (end != dragStart && end >= 0) {
                    vm.movePage(dragStart, end)
                }
                dragging = null
            }
        },
    ) {
        itemsIndexed(order.toList(), key = { _, id -> id }) { index, id ->
            val page = byId[id] ?: return@itemsIndexed
            val isDragged = dragging == id
            val mod = if (isDragged) Modifier.zIndex(1f).graphicsLayer {
                // Follow the finger wherever the slot moves to.
                val slot = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id }
                if (slot != null) {
                    translationX = finger.x - grab.x - slot.offset.x
                    translationY = finger.y - grab.y - slot.offset.y
                }
            } else Modifier.animateItem(placementSpec = Motion.reorder)
            PageTile(
                vm, page, index + 1,
                isSelected = id in selected,
                lifted = isDragged,
                selecting = selected.isNotEmpty(),
                onClick = { if (selected.isNotEmpty()) vm.toggleSelect(id) else vm.go(Screen.Page(id)) },
                modifier = mod,
            )
        }
    }
}

@Composable
private fun PageTile(
    vm: ScanViewModel,
    page: Page,
    number: Int,
    isSelected: Boolean,
    lifted: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val scale by animateFloatAsState(if (lifted) 1.04f else 1f, Motion.bouncy(), label = "tileScale")
    val inner by animateFloatAsState(if (isSelected) 0.94f else 1f, Motion.bouncy(), label = "tileInner")
    val ring by animateDpAsState(if (isSelected) 2.5.dp else 1.dp, label = "tileRing")
    val ringColor by animateColorAsState(
        if (isSelected) MaterialTheme.colorScheme.primary else Aqua.colors.paperHairline, label = "tileRingColor",
    )
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.aspectRatio(1f / 1.3f)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                // Only the tile in the hand casts a shadow; resting tiles are flat paper.
                .then(if (lifted) Modifier.shadow(6.dp, PaperShape) else Modifier)
                .background(Aqua.colors.paperSheet, PaperShape)
                .border(ring, ringColor, PaperShape)
                .clip(PaperShape)
                .clickable(onClick = onClick),
        ) {
            PageImage(vm, page, ContentScale.Fit, Modifier.fillMaxSize().graphicsLayer { scaleX = inner; scaleY = inner })
            androidx.compose.animation.AnimatedVisibility(
                selecting,
                enter = scaleIn(Motion.bouncy()) + fadeIn(),
                exit = scaleOut() + fadeOut(),
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
            ) {
                Box(
                    Modifier.size(24.dp)
                        .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.25f), CircleShape)
                        .border(2.dp, Color.White, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isSelected) Ic(R.drawable.ic_check, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }
        Text(
            "%02d".format(number),
            style = MaterialTheme.typography.labelSmall,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun EditBar(
    vm: ScanViewModel,
    pages: List<Page>,
    onAddCamera: () -> Unit,
    onImport: () -> Unit,
    onExport: () -> Unit,
) {
    val ctx = LocalContext.current
    val sel = vm.selection
    // The chip shows the filter shared by the pages being edited, if any.
    val targets = vm.targets()
    val current = pages.filter { it.id in targets }.map { it.edit.filter }.distinct().singleOrNull()
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = TrayShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.navigationBarsPadding().padding(top = 10.dp, bottom = 8.dp)) {
            Text(
                if (sel.isEmpty()) pluralStringResource(R.plurals.applying_all, pages.size, pages.size)
                else pluralStringResource(R.plurals.applying_selected, sel.size, sel.size),
                style = MaterialTheme.typography.labelSmall,
                color = if (sel.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (f in ScanFilter.entries) {
                    FilterChip(
                        selected = current == f,
                        onClick = { vm.mutate { setFilter(vm.targets(), f) } },
                        label = { Text(stringResource(f.label())) },
                        leadingIcon = { Box(Modifier.size(10.dp).background(f.dot(), CircleShape)) },
                        shape = CircleShape,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                        border = null,
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    if (sel.isEmpty()) {
                        ToolButton(R.drawable.ic_camera, stringResource(R.string.action_add_pages), onClick = onAddCamera)
                        ToolButton(R.drawable.ic_photos, stringResource(R.string.action_import_short), onClick = onImport)
                    }
                    ToolButton(R.drawable.ic_rotate, stringResource(R.string.action_rotate), enabled = pages.isNotEmpty()) {
                        vm.mutate { rotate(vm.targets(), 1) }
                    }
                    ToolButton(R.drawable.ic_crop, stringResource(R.string.action_crop), enabled = sel.size == 1 || pages.size == 1) {
                        vm.go(Screen.Crop(sel.firstOrNull() ?: pages.first().id))
                    }
                    if (vm.ocrLanguages.isNotEmpty()) {
                        ToolButton(
                            R.drawable.ic_text, stringResource(R.string.action_read_text),
                            enabled = pages.isNotEmpty() && vm.busyMessage == null,
                        ) {
                            vm.readText { err -> Toast.makeText(ctx, ctx.getString(R.string.read_text_failed, err), Toast.LENGTH_LONG).show() }
                        }
                    }
                    if (sel.isNotEmpty()) {
                        ToolButton(R.drawable.ic_chevron_left, stringResource(R.string.action_move_left)) { vm.moveSelected(-1) }
                        ToolButton(R.drawable.ic_chevron_right, stringResource(R.string.action_move_right)) { vm.moveSelected(1) }
                        ToolButton(R.drawable.ic_copy, stringResource(R.string.action_duplicate)) { vm.duplicateSelected() }
                        ToolButton(R.drawable.ic_delete, stringResource(R.string.action_delete), tint = MaterialTheme.colorScheme.error) { vm.deleteSelected() }
                    }
                }
                Button(
                    onClick = onExport,
                    enabled = pages.isNotEmpty() && vm.busyMessage == null,
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) {
                    Ic(R.drawable.ic_pdf, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_export))
                }
            }
        }
    }
}

/** A tiny swatch of each look, shown inside its chip. */
fun ScanFilter.dot(): Color = when (this) {
    ScanFilter.ORIGINAL -> Color(0xFF9AB0B2)
    ScanFilter.GRAYSCALE -> Color(0xFF767E80)
    ScanFilter.BLACK_WHITE -> Color(0xFF1E2426)
    ScanFilter.ENHANCE -> Color(0xFF008B8F)
    ScanFilter.LIGHTEN -> Color(0xFFD6E3E2)
}

fun ScanFilter.label(): Int = when (this) {
    ScanFilter.ORIGINAL -> R.string.filter_original
    ScanFilter.GRAYSCALE -> R.string.filter_gray
    ScanFilter.BLACK_WHITE -> R.string.filter_bw
    ScanFilter.ENHANCE -> R.string.filter_enhance
    ScanFilter.LIGHTEN -> R.string.filter_lighten
}

fun PageSizeOption.label(): Int = when (this) {
    PageSizeOption.A4 -> R.string.size_a4
    PageSizeOption.LETTER -> R.string.size_letter
    PageSizeOption.FIT -> R.string.size_fit
}

fun Quality.label(): Int = when (this) {
    Quality.SMALL -> R.string.quality_small
    Quality.BALANCED -> R.string.quality_balanced
    Quality.HIGH -> R.string.quality_high
}

/** Segmented single choice over enum values. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Segmented(options: List<T>, selected: T, label: (T) -> Int, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, o ->
            SegmentedButton(
                selected = selected == o,
                onClick = { onSelect(o) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
            ) { Text(stringResource(label(o)), maxLines = 1) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportSheet(
    vm: ScanViewModel,
    onDismiss: () -> Unit,
    onExport: (String, PageSizeOption, Quality, Boolean) -> Unit,
) {
    val s = vm.settings
    var title by remember { mutableStateOf(vm.document.title) }
    var searchable by remember { mutableStateOf(s.searchable && vm.ocrLanguages.isNotEmpty()) }
    var size by remember { mutableStateOf(s.pageSize) }
    var quality by remember { mutableStateOf(s.quality) }
    var keepDefaults by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            // On small screens and with large text the options scroll; the button below always shows.
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(stringResource(R.string.export_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                Text(
                    pluralStringResource(R.plurals.page_count, vm.document.size, vm.document.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text(stringResource(R.string.export_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                trailingIcon = {
                    Text(
                        ".pdf",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(end = 12.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(stringResource(R.string.export_page_size), style = MaterialTheme.typography.labelLarge)
            Segmented(PageSizeOption.entries, size, { it.label() }) { size = it }
            Row {
                Text(stringResource(R.string.export_quality), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                // Rough size from measured averages per scanned page at each quality.
                val perPage = when (quality) {
                    Quality.SMALL -> 120_000L
                    Quality.BALANCED -> 260_000L
                    Quality.HIGH -> 520_000L
                }
                val ctx2 = LocalContext.current
                Text(
                    stringResource(R.string.estimated_size, android.text.format.Formatter.formatShortFileSize(ctx2, perPage * vm.document.size)),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Segmented(Quality.entries, quality, { it.label() }) { quality = it }
            if (vm.ocrLanguages.isNotEmpty()) Column(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh, androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.export_searchable), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.export_searchable_hint, vm.ocrLanguage.displayName),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = searchable, onCheckedChange = { searchable = it })
                }
                AnimatedVisibility(searchable && vm.ocrLanguages.size > 1) { LanguageChips(vm) }
            }
            Row(
                Modifier.fillMaxWidth().height(48.dp).clickable { keepDefaults = !keepDefaults },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = keepDefaults, onCheckedChange = { keepDefaults = it })
                Text(stringResource(R.string.export_remember), style = MaterialTheme.typography.bodyMedium)
            }
        }
        Button(
            onClick = {
                if (keepDefaults) {
                    s.pageSize = size
                    s.quality = quality
                    if (vm.ocrLanguages.isNotEmpty()) s.searchable = searchable
                }
                onExport(title, size, quality, searchable)
            },
            enabled = title.isNotBlank(),
            modifier = Modifier.padding(horizontal = 24.dp).padding(top = 16.dp, bottom = 24.dp).fillMaxWidth().height(52.dp).pressScale(),
        ) {
            Ic(R.drawable.ic_pdf, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.action_export))
        }
    }
}
