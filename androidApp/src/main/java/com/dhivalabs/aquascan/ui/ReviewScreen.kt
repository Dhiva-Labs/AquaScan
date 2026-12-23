// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.dhivalabs.aquascan.PageSizeOption
import com.dhivalabs.aquascan.Quality
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import com.dhivalabs.aquascan.Screen
import com.dhivalabs.aquascan.core.Page
import com.dhivalabs.aquascan.core.ScanFilter
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(vm: ScanViewModel) {
    @Suppress("UNUSED_VARIABLE") val rev = vm.revision
    val pages = vm.document.pages
    val selected = vm.selection
    var showExport by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var broken by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        vm.importUris(uris)
    }
    val import = { pickImages.openPhotos(vm) }
    val selecting = selected.isNotEmpty()
    val short = isShortWindow()
    val largeText = isLargeText()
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
        snackbarHost = { SnackbarHost(LocalSnackbar.current) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = barColor),
                expandedHeight = if (short) 48.dp else 64.dp,
                navigationIcon = {
                    if (selecting) IconAction(R.drawable.ic_close, stringResource(R.string.action_clear_selection)) { selected.clear() }
                    else IconAction(R.drawable.ic_arrow_back, stringResource(R.string.action_back)) { vm.back() }
                },
                title = {
                    // Fixed-width digits: this font's own 1 swallows the space after it.
                    if (selecting) Text(
                        stringResource(R.string.selected_count, selected.size),
                        style = LocalTextStyle.current.copy(fontFeatureSettings = Tnum),
                    )
                    else Column(
                        Modifier.clip(MaterialTheme.shapes.small)
                            .clickable(onClickLabel = stringResource(R.string.action_rename)) { renaming = true }
                            .padding(horizontal = 4.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                vm.document.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(6.dp))
                            Ic(R.drawable.ic_edit, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!short && !largeText) Text(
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
                            val all = selected.size == pages.size
                            DropdownMenuItem(
                                text = { Text(stringResource(if (all && selecting) R.string.action_select_none else R.string.action_select_all)) },
                                leadingIcon = { Ic(R.drawable.ic_select_all, null) },
                                enabled = pages.isNotEmpty(),
                                onClick = {
                                    menu = false
                                    selected.clear()
                                    if (!all) selected.addAll(pages.map { it.id })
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
        bottomBar = { if (!short) EditBar(vm, pages, onImport = import, onExport = { showExport = true }) },
    ) { pad ->
        val content: @Composable (Modifier) -> Unit = { m ->
            Column(m) {
                if (vm.settings.moveHint && !selecting && !short && pages.size > 1) Text(
                    stringResource(R.string.review_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                when {
                    pages.isNotEmpty() -> ReorderableGrid(vm, pages, selected, onBroken = { broken = it })
                    vm.pendingAdds > 0 -> FirstPageComing()
                    // Not while the saved scan slides away: its pages are not gone.
                    vm.screen == Screen.Review && vm.work == null -> NoPages(onScan = { vm.go(Screen.Camera) }, onImport = import)
                }
            }
        }
        if (short) {
            Row(Modifier.padding(top = pad.calculateTopPadding()).consumeWindowInsets(pad).fillMaxSize()) {
                content(Modifier.weight(1f).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)))
                SidePanel(
                    272.dp,
                    pinned = if (selecting) null else ({ SaveButton(vm, pages) { showExport = true } }),
                ) {
                    ScopeText(vm, pages)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { FilterChips(vm, pages) }
                    FlowRow { EditTools(vm, pages, import) }
                }
            }
        } else content(Modifier.padding(pad).fillMaxSize())
    }

    if (showExport && pages.isNotEmpty()) {
        ExportSheet(vm, onDismiss = { showExport = false }) { title, size, quality, searchable ->
            showExport = false
            vm.export(title, size.size, quality, searchable)
        }
    }
    if (confirmDiscard) DiscardDialog(vm) { confirmDiscard = false }
    if (renaming) {
        NameDialog(vm.document.title, onDismiss = { renaming = false }) { name -> vm.mutate { rename(name) } }
    }
    broken?.let { id ->
        ConfirmDialog(
            title = stringResource(R.string.unreadable_title),
            text = stringResource(R.string.unreadable_text),
            confirm = stringResource(R.string.remove_page),
            dismiss = stringResource(R.string.cancel),
            onConfirm = { vm.mutate { remove(setOf(id)) } },
            onDismiss = { broken = null },
        )
    }
}

@Composable
fun DiscardDialog(vm: ScanViewModel, onDismiss: () -> Unit) {
    val n = vm.unfinishedPages
    ConfirmDialog(
        title = stringResource(R.string.discard_confirm_title),
        text = pluralStringResource(R.plurals.discard_confirm_text, n, n),
        confirm = stringResource(R.string.action_discard),
        dismiss = stringResource(R.string.keep),
        onConfirm = { vm.discardScan() },
        onDismiss = onDismiss,
    )
}

/** Shown when the camera was closed before its first photo became a page. */
@Composable
private fun FirstPageComing() {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        CircularProgressIndicator()
        Text(stringResource(R.string.adding_photo), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
    }
}

/** Shown after the last page is removed, so there is always a next step. */
@Composable
private fun NoPages(onScan: () -> Unit, onImport: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Text(stringResource(R.string.review_empty), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.review_empty_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        ScanOrImport(onScan, onImport)
    }
}

private val GRID_SIDE = 16.dp
private val GRID_TOP = 8.dp

/**
 * Page grid. Tap a page to open it; long-press to select; long-press and
 * drag to move it, with the other pages flowing out of the way.
 */
@Composable
private fun ReorderableGrid(vm: ScanViewModel, pages: List<Page>, selected: MutableList<String>, onBroken: (String) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val grid = rememberLazyGridState()
    val order = remember { mutableStateListOf<String>() }
    var dragging by remember { mutableStateOf<String?>(null) }
    var dragStart by remember { mutableIntStateOf(-1) }
    var moved by remember { mutableStateOf(false) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    var grab by remember { mutableStateOf(Offset.Zero) }
    if (dragging == null) {
        val ids = pages.map { it.id }
        if (order.toList() != ids) { order.clear(); order.addAll(ids) }
    }
    val byId = pages.associateBy { it.id }
    val longPressMs = LocalViewConfiguration.current.longPressTimeoutMillis
    val inset = with(LocalDensity.current) { Offset(GRID_SIDE.toPx(), GRID_TOP.toPx()) }

    /** The page at [pos] in the grid. The places of the pages are counted from inside its padding. */
    fun itemAt(pos: Offset): LazyGridItemInfo? {
        val p = pos - inset
        return grid.layoutInfo.visibleItemsInfo.firstOrNull {
            p.x >= it.offset.x && p.x < it.offset.x + it.size.width && p.y >= it.offset.y && p.y < it.offset.y + it.size.height
        }
    }

    /** Puts the dragged page into the slot under the finger. */
    fun follow(id: String) {
        val over = itemAt(finger)?.key as? String ?: return
        val from = order.indexOf(id)
        val to = order.indexOf(over)
        if (from < 0 || to < 0 || to == from) return
        // Keep the view where it is when the first visible page changes places.
        if (from == grid.firstVisibleItemIndex || to == grid.firstVisibleItemIndex) {
            grid.requestScrollToItem(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
        }
        order.add(to, order.removeAt(from))
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
    }

    // Near the top or bottom edge the grid scrolls on, to reach pages further away.
    val edge = with(LocalDensity.current) { 72.dp.toPx() }
    LaunchedEffect(dragging) {
        val id = dragging ?: return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            if (!moved) continue  // only held, to select it
            val view = grid.layoutInfo.viewportSize.height
            val push = when {
                finger.y < edge -> finger.y - edge
                finger.y > view - edge -> finger.y - (view - edge)
                else -> 0f
            }
            if (push != 0f && grid.scrollBy(push.coerceIn(-edge, edge) * 0.18f) != 0f) follow(id)
        }
    }

    LazyVerticalGrid(
        state = grid,
        columns = GridCells.Adaptive(140.dp),
        contentPadding = PaddingValues(start = GRID_SIDE, end = GRID_SIDE, top = GRID_TOP, bottom = 24.dp),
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
                moved = false
                dragging = id
                dragStart = order.indexOf(id)
                finger = down.position
                grab = down.position - Offset(hit.offset.x.toFloat(), hit.offset.y.toFloat())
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
                    if (moved) follow(id)
                }
                vm.settings.moveHint = false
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
                vm, page, index, order.size,
                isSelected = id in selected,
                lifted = isDragged,
                selecting = selected.isNotEmpty(),
                onClick = {
                    when {
                        selected.isNotEmpty() -> vm.toggleSelect(id)
                        id in vm.unreadable -> onBroken(id)
                        else -> vm.go(Screen.Page(id))
                    }
                },
                modifier = mod,
            )
        }
    }
}

@Composable
private fun PageTile(
    vm: ScanViewModel,
    page: Page,
    index: Int,
    total: Int,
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
    val label = stringResource(if (page.id in vm.unreadable) R.string.page_unreadable_label else R.string.page_of, index + 1, total)
    val selectLabel = stringResource(R.string.action_select)
    val earlier = stringResource(R.string.action_move_left)
    val later = stringResource(R.string.action_move_right)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.aspectRatio(1f / 1.3f)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                // Only the tile in the hand casts a shadow; resting tiles are flat paper.
                .then(if (lifted) Modifier.shadow(6.dp, PaperShape) else Modifier)
                .background(Aqua.colors.paperSheet, PaperShape)
                .border(ring, ringColor, PaperShape)
                .clip(PaperShape)
                .clickable(onClick = onClick)
                // Holding and dragging also work without a touch screen.
                .semantics {
                    contentDescription = label
                    if (selecting) {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(isSelected)
                    }
                    onLongClick(selectLabel) { vm.toggleSelect(page.id); true }
                    customActions = buildList {
                        if (index > 0) add(CustomAccessibilityAction(earlier) { vm.movePage(index, index - 1); true })
                        if (index < total - 1) add(CustomAccessibilityAction(later) { vm.movePage(index, index + 1); true })
                    }
                },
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
            "%02d".format(index + 1),
            style = MaterialTheme.typography.labelSmall,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp).clearAndSetSemantics { },
        )
    }
}

/** Which pages the looks and tools below act on. */
@Composable
private fun ScopeText(vm: ScanViewModel, pages: List<Page>) {
    val n = vm.selection.size
    if (pages.isEmpty()) return
    Text(
        if (n == 0) pluralStringResource(R.plurals.applying_all, pages.size, pages.size) else pluralStringResource(R.plurals.applying_selected, n, n),
        style = MaterialTheme.typography.labelMedium,
        color = if (n == 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun FilterChips(vm: ScanViewModel, pages: List<Page>) {
    // The chip shows the filter shared by the pages being edited, if any.
    val targets = vm.targets()
    val current = pages.filter { it.id in targets }.map { it.edit.filter }.distinct().singleOrNull()
    for (f in ScanFilter.entries) {
        ChoiceChip(stringResource(f.label()), current == f, f.dot(), enabled = pages.isNotEmpty()) { vm.mutate { setFilter(vm.targets(), f) } }
    }
}

@Composable
private fun EditTools(vm: ScanViewModel, pages: List<Page>, onImport: () -> Unit) {
    val sel = vm.selection
    if (sel.isEmpty()) {
        ToolButton(R.drawable.ic_camera, stringResource(R.string.action_add_pages)) { vm.go(Screen.Camera) }
        ToolButton(R.drawable.ic_photos, stringResource(R.string.action_import_short), onClick = onImport)
    }
    ToolButton(R.drawable.ic_rotate, stringResource(R.string.action_rotate), enabled = pages.isNotEmpty()) {
        vm.mutate { rotate(vm.targets(), 1) }
    }
    val one = if (sel.size == 1) sel.first() else pages.singleOrNull()?.id
    if (one != null) ToolButton(R.drawable.ic_crop, stringResource(R.string.action_crop), enabled = one !in vm.unreadable) { vm.go(Screen.Crop(one)) }
    if (vm.ocrLanguages.isNotEmpty()) {
        ToolButton(R.drawable.ic_text, stringResource(R.string.action_read_text), enabled = pages.isNotEmpty()) { vm.readText() }
    }
    if (sel.isNotEmpty()) {
        ToolButton(R.drawable.ic_chevron_left, stringResource(R.string.action_move_left)) { vm.moveSelected(-1) }
        ToolButton(R.drawable.ic_chevron_right, stringResource(R.string.action_move_right)) { vm.moveSelected(1) }
        ToolButton(R.drawable.ic_copy, stringResource(R.string.action_duplicate)) { vm.duplicateSelected() }
        ToolButton(R.drawable.ic_delete, stringResource(R.string.action_delete), tint = MaterialTheme.colorScheme.error) { vm.deleteSelected() }
    }
}

@Composable
private fun SaveButton(vm: ScanViewModel, pages: List<Page>, onClick: () -> Unit) {
    // A photo just taken is still finding its outline: wait, so it is part of the PDF.
    val waiting = vm.pendingAdds > 0
    Button(
        onClick = onClick,
        enabled = pages.isNotEmpty() && !waiting,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).pressScale(0.97f),
    ) {
        Ic(R.drawable.ic_pdf, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(if (waiting) R.string.adding_photo else R.string.action_export))
    }
}

@Composable
private fun EditBar(vm: ScanViewModel, pages: List<Page>, onImport: () -> Unit, onExport: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = TrayShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(top = 12.dp, bottom = 12.dp),
        ) {
            Box(Modifier.padding(horizontal = 16.dp)) { ScopeText(vm, pages) }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) { FilterChips(vm, pages) }
            // Spread over the width when they fit, scrolled when they do not.
            BoxWithConstraints {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).widthIn(min = maxWidth).padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) { EditTools(vm, pages, onImport) }
            }
            // While pages are selected the tray is about them; saving is about the whole scan.
            if (vm.selection.isEmpty()) Box(Modifier.padding(horizontal = 16.dp).padding(top = 6.dp)) { SaveButton(vm, pages, onExport) }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportSheet(
    vm: ScanViewModel,
    onDismiss: () -> Unit,
    onExport: (String, PageSizeOption, Quality, Boolean) -> Unit,
) {
    val s = vm.settings
    var title by rememberSaveable { mutableStateOf(vm.document.title) }
    var searchable by rememberSaveable { mutableStateOf(s.searchable && vm.ocrLanguages.isNotEmpty()) }
    var size by rememberSaveable { mutableStateOf(s.pageSize) }
    var quality by rememberSaveable { mutableStateOf(s.quality) }
    var keepDefaults by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        sheetMaxWidth = 560.dp,
    ) {
        NoAutofill()
        // The options scroll; Save stays in reach below them.
        Column(
            // On small screens and with large text the options scroll; the button below always shows.
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                // Before Android 9 a new window gives the focus to the first thing that takes it. That
                // must not be the name, or the keyboard opens by itself and covers half of the options.
                val first = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) Modifier.focusable() else Modifier
                Text(stringResource(R.string.export_title), style = MaterialTheme.typography.headlineSmall, modifier = first.weight(1f))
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
                Text(
                    stringResource(R.string.estimated_size, Formatter.formatShortFileSize(LocalContext.current, vm.estimatedBytes(quality))),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Segmented(Quality.entries, quality, { it.label() }) { quality = it }
            if (vm.ocrLanguages.isNotEmpty()) Column(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(16.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SwitchRow(
                    stringResource(R.string.export_searchable),
                    stringResource(R.string.export_searchable_hint, vm.ocrLanguage.displayName),
                    searchable,
                ) { searchable = it }
                AnimatedVisibility(searchable && vm.ocrLanguages.size > 1) { LanguageChips(vm) }
                if (vm.textEdited) Text(stringResource(R.string.export_text_changes), style = MaterialTheme.typography.bodyMedium)
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(value = keepDefaults, role = Role.Checkbox, onValueChange = { keepDefaults = it }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = keepDefaults, onCheckedChange = null)
                Spacer(Modifier.width(12.dp))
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 12.dp, bottom = 16.dp).heightIn(min = 52.dp).pressScale(),
        ) {
            Ic(R.drawable.ic_pdf, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.action_export))
        }
    }
}
