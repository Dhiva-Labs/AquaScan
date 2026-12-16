// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.dhivalabs.aquascan.Quality
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import com.dhivalabs.aquascan.Screen
import com.dhivalabs.aquascan.core.Page
import com.dhivalabs.aquascan.core.PageSize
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
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        vm.importUris(uris)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.review_title, pages.size)) },
                actions = {
                    TextButton(onClick = { vm.mutate { undo() } }, enabled = vm.document.canUndo) {
                        Text(stringResource(R.string.action_undo))
                    }
                    TextButton(onClick = { vm.mutate { redo() } }, enabled = vm.document.canRedo) {
                        Text(stringResource(R.string.action_redo))
                    }
                },
            )
        },
        bottomBar = { EditBar(vm, pages, onExport = { showExport = true }) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            vm.busyMessage?.let { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = { vm.go(Screen.Camera) }) { Text(stringResource(R.string.action_add_pages)) }
                OutlinedButton(onClick = {
                    pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Text(stringResource(R.string.action_import)) }
                OutlinedButton(onClick = {
                    if (selected.size == pages.size) selected.clear() else {
                        selected.clear(); selected.addAll(pages.map { it.id })
                    }
                }) { Text(stringResource(R.string.action_select_all)) }
                OutlinedButton(onClick = { confirmDiscard = true }) { Text(stringResource(R.string.action_discard)) }
            }
            Text(
                stringResource(R.string.review_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LazyVerticalGrid(
                columns = GridCells.Adaptive(140.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(pages, key = { _, p -> p.id }) { index, page ->
                    PageTile(vm, page, index + 1, page.id in selected) { vm.toggleSelect(page.id) }
                }
            }
        }
    }

    if (showExport) {
        ExportDialog(vm, onDismiss = { showExport = false }) { title, size, quality, searchable ->
            showExport = false
            vm.export(title, size, quality, searchable) { out ->
                val msg = if (out != null) ctx.getString(R.string.export_done, out.nameWithoutExtension)
                else ctx.getString(R.string.export_failed, "")
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
            }
        }
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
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

@Composable
private fun PageTile(vm: ScanViewModel, page: Page, number: Int, isSelected: Boolean, onClick: () -> Unit) {
    val key = vm.thumbKey(page)
    val bmp by produceState(vm.cachedThumb(page), key) { value = vm.thumbnail(page) }
    val border = if (isSelected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary)
    else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    Box(
        Modifier.aspectRatio(0.72f).border(border, MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
            .clickable(onClick = onClick).padding(4.dp),
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b == null) CircularProgressIndicator() else Image(
            b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
        )
        Surface(
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
            shape = MaterialTheme.shapes.extraSmall,
            modifier = Modifier.align(Alignment.TopStart),
        ) { Text("$number", Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium) }
    }
}

@Composable
private fun EditBar(vm: ScanViewModel, pages: List<Page>, onExport: () -> Unit) {
    val sel = vm.selection
    // The chip shows the filter shared by the pages being edited, if any.
    val targets = vm.targets()
    val current = pages.filter { it.id in targets }.map { it.edit.filter }.distinct().singleOrNull()
    Surface(tonalElevation = 3.dp) {
        Column(Modifier.navigationBarsPadding().padding(vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (f in ScanFilter.entries) {
                    FilterChip(
                        selected = current == f,
                        onClick = { vm.mutate { setFilter(vm.targets(), f) } },
                        label = { Text(stringResource(f.label())) },
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { vm.mutate { rotate(vm.targets(), 1) } }, enabled = pages.isNotEmpty()) {
                    Text(stringResource(R.string.action_rotate))
                }
                TextButton(onClick = { vm.go(Screen.Crop(sel.first())) }, enabled = sel.size == 1) {
                    Text(stringResource(R.string.action_crop))
                }
                TextButton(onClick = { vm.moveSelected(-1) }, enabled = sel.isNotEmpty()) {
                    Text(stringResource(R.string.action_move_left))
                }
                TextButton(onClick = { vm.moveSelected(1) }, enabled = sel.isNotEmpty()) {
                    Text(stringResource(R.string.action_move_right))
                }
                TextButton(onClick = { vm.duplicateSelected() }, enabled = sel.isNotEmpty()) {
                    Text(stringResource(R.string.action_duplicate))
                }
                TextButton(onClick = { vm.deleteSelected() }, enabled = sel.isNotEmpty()) {
                    Text(stringResource(R.string.action_delete))
                }
                if (vm.ocrLanguages.isNotEmpty()) {
                    val ctx = LocalContext.current
                    TextButton(onClick = {
                        vm.readText { err -> Toast.makeText(ctx, ctx.getString(R.string.read_text_failed, err), Toast.LENGTH_LONG).show() }
                    }, enabled = pages.isNotEmpty() && vm.busyMessage == null) {
                        Text(stringResource(R.string.action_read_text))
                    }
                }
                Button(onClick = onExport, enabled = pages.isNotEmpty(), modifier = Modifier.padding(horizontal = 8.dp)) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportDialog(
    vm: ScanViewModel,
    onDismiss: () -> Unit,
    onExport: (String, PageSize, Quality, Boolean) -> Unit,
) {
    var title by remember { mutableStateOf(vm.document.title) }
    var searchable by remember { mutableStateOf(vm.ocrLanguages.isNotEmpty()) }
    var sizeIndex by remember { mutableStateOf(0) }
    var quality by remember { mutableStateOf(Quality.BALANCED) }
    val sizes = listOf(
        R.string.size_a4 to PageSize.A4,
        R.string.size_letter to PageSize.LETTER,
        R.string.size_fit to PageSize.fromImage(200f),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.export_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.export_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
                Text(stringResource(R.string.export_page_size), style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow {
                    sizes.forEachIndexed { i, (label, _) ->
                        SegmentedButton(
                            selected = sizeIndex == i,
                            onClick = { sizeIndex = i },
                            shape = SegmentedButtonDefaults.itemShape(i, sizes.size),
                        ) { Text(stringResource(label)) }
                    }
                }
                Text(stringResource(R.string.export_quality), style = MaterialTheme.typography.labelLarge)
                val qualities = listOf(
                    Quality.SMALL to R.string.quality_small,
                    Quality.BALANCED to R.string.quality_balanced,
                    Quality.HIGH to R.string.quality_high,
                )
                SingleChoiceSegmentedButtonRow {
                    qualities.forEachIndexed { i, (q, label) ->
                        SegmentedButton(
                            selected = quality == q,
                            onClick = { quality = q },
                            shape = SegmentedButtonDefaults.itemShape(i, qualities.size),
                        ) { Text(stringResource(label)) }
                    }
                }
                if (vm.ocrLanguages.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = searchable, onCheckedChange = { searchable = it })
                        Column {
                            Text(stringResource(R.string.export_searchable))
                            Text(
                                stringResource(R.string.export_searchable_hint, vm.ocrLanguage.displayName),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (searchable) LanguageChips(vm)
                }
            }
        },
        confirmButton = {
            Button(onClick = { onExport(title, sizes[sizeIndex].second, quality, searchable) }, enabled = title.isNotBlank()) {
                Text(stringResource(R.string.action_export))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
