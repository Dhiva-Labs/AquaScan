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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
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

    Scaffold(
        topBar = {
            TopAppBar(
                colors = if (selecting) TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                ) else TopAppBarDefaults.topAppBarColors(),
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
            Text(
                stringResource(if (selecting) R.string.review_hint_selected else R.string.review_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
            LazyVerticalGrid(
                columns = GridCells.Adaptive(140.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(pages, key = { _, p -> p.id }) { index, page ->
                    PageTile(
                        vm, page, index + 1, page.id in selected,
                        onClick = { vm.toggleSelect(page.id) },
                        onLongClick = { vm.go(Screen.Crop(page.id)) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PageTile(
    vm: ScanViewModel,
    page: Page,
    number: Int,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val key = vm.thumbKey(page)
    val bmp by produceState(vm.cachedThumb(page), key) { value = vm.thumbnail(page) }
    val scale by animateFloatAsState(if (isSelected) 0.92f else 1f, label = "tileScale")
    val borderWidth by animateDpAsState(if (isSelected) 3.dp else 1.dp, label = "tileBorder")
    val shape = MaterialTheme.shapes.medium
    Box(
        modifier.aspectRatio(0.72f).scale(scale)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(
                BorderStroke(borderWidth, if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                shape,
            )
            .combinedClickable(onClick = onClick, onLongClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongClick()
            })
            .padding(6.dp),
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b == null) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp) else Image(
            b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().clip(MaterialTheme.shapes.extraSmall),
        )
        Surface(
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            shape = CircleShape,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp),
        ) { Text("$number", Modifier.padding(horizontal = 10.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium) }
        AnimatedVisibility(
            isSelected,
            enter = scaleIn() + fadeIn(),
            exit = scaleOut() + fadeOut(),
            modifier = Modifier.align(Alignment.TopEnd),
        ) {
            Box(Modifier.background(MaterialTheme.colorScheme.surface, CircleShape)) {
                Ic(R.drawable.ic_check_circle, null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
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
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 6.dp) {
        Column(Modifier.navigationBarsPadding().padding(top = 8.dp, bottom = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (f in ScanFilter.entries) {
                    FilterChip(
                        selected = current == f,
                        onClick = { vm.mutate { setFilter(vm.targets(), f) } },
                        label = { Text(stringResource(f.label())) },
                        leadingIcon = if (current == f) {
                            { Ic(R.drawable.ic_check, null, Modifier.size(18.dp)) }
                        } else null,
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
                        ToolButton(R.drawable.ic_delete, stringResource(R.string.action_delete)) { vm.deleteSelected() }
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
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.export_title), style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text(stringResource(R.string.export_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(stringResource(R.string.export_page_size), style = MaterialTheme.typography.labelLarge)
            Segmented(PageSizeOption.entries, size, { it.label() }) { size = it }
            Text(stringResource(R.string.export_quality), style = MaterialTheme.typography.labelLarge)
            Segmented(Quality.entries, quality, { it.label() }) { quality = it }
            if (vm.ocrLanguages.isNotEmpty()) {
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = keepDefaults, onCheckedChange = { keepDefaults = it })
                Text(stringResource(R.string.export_remember), style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(4.dp))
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
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Ic(R.drawable.ic_pdf, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.action_export))
            }
        }
    }
}
