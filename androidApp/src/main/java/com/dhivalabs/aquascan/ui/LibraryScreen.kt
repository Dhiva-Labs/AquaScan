// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import com.dhivalabs.aquascan.Screen
import com.dhivalabs.aquascan.SortOrder
import com.dhivalabs.aquascan.cloud.CloudSync
import com.dhivalabs.aquascan.data.DocumentProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(vm: ScanViewModel) {
    val ctx = LocalContext.current
    val settings = vm.settings
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        vm.importUris(uris)
    }
    fun importPhotos() = pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    // Kept while the system's file picker is open, which can outlive this activity.
    var saveTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val saveToDevice = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        fun done(ok: Boolean) =
            Toast.makeText(ctx, if (ok) R.string.saved_to_device else R.string.save_failed, Toast.LENGTH_SHORT).show()
        if (uri != null) vm.storage.document(saveTarget)?.let { vm.copyToUri(it, uri, ::done) } ?: done(false)
        saveTarget = null
    }
    var toDelete by remember { mutableStateOf<File?>(null) }
    var toRename by remember { mutableStateOf<File?>(null) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var sortMenu by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    BackHandler(enabled = searching) { searching = false; query = "" }

    // Announce a freshly saved PDF once, with a shortcut to share it.
    val notice = vm.exportNotice
    LaunchedEffect(notice) {
        if (notice != null) {
            vm.exportNotice = null
            val encrypted = withContext(Dispatchers.IO) { vm.storage.isEncrypted(notice) }
            val r = snackbar.showSnackbar(
                ctx.getString(if (encrypted) R.string.export_done else R.string.export_done_plain, notice.nameWithoutExtension),
                actionLabel = ctx.getString(R.string.action_share),
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            if (r == SnackbarResult.ActionPerformed) sharePdf(ctx, notice)
        }
    }

    @Suppress("UNUSED_VARIABLE") val count = vm.documents.size  // recompose on library changes
    val docs = vm.visibleDocuments(query)

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            LargeTopAppBar(
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer),
                title = {
                    if (searching) {
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text(stringResource(R.string.search_hint)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                                unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                            ),
                            shape = CircleShape,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(stringResource(R.string.library_title))
                    }
                },
                navigationIcon = {
                    if (searching) IconAction(R.drawable.ic_arrow_back, stringResource(R.string.action_back)) {
                        searching = false
                        query = ""
                    }
                },
                actions = {
                    if (!searching && vm.documents.isNotEmpty()) {
                        IconAction(R.drawable.ic_search, stringResource(R.string.action_search)) { searching = true }
                    }
                    if (vm.documents.isNotEmpty()) {
                        Box {
                            IconAction(R.drawable.ic_sort, stringResource(R.string.action_sort)) { sortMenu = true }
                            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                for (o in SortOrder.entries) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(o.label())) },
                                        trailingIcon = { if (settings.sort == o) Ic(R.drawable.ic_check, null) },
                                        onClick = { settings.sort = o; sortMenu = false },
                                    )
                                }
                            }
                        }
                        IconAction(
                            if (settings.grid) R.drawable.ic_list else R.drawable.ic_grid,
                            stringResource(if (settings.grid) R.string.view_list else R.string.view_grid),
                        ) { settings.grid = !settings.grid }
                    }
                    vm.cloud?.TopBarAction()
                    IconAction(R.drawable.ic_settings, stringResource(R.string.settings_title)) { vm.go(Screen.Settings) }
                },
            )
        },
        floatingActionButton = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (vm.documents.isNotEmpty()) {
                    SmallFloatingActionButton(
                        onClick = { importPhotos() },
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.size(48.dp).pressScale(),
                    ) {
                        Ic(R.drawable.ic_photos, stringResource(R.string.action_import))
                    }
                }
                ExtendedFloatingActionButton(
                    onClick = { vm.startScan() },
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                    // The button hides its text from screen readers, so the icon has to speak.
                    icon = { Ic(R.drawable.ic_camera, stringResource(R.string.action_scan)) },
                    text = { Text(stringResource(R.string.action_scan)) },
                    expanded = docs.size < 4 || scrollBehavior.state.collapsedFraction < 0.5f,
                    modifier = Modifier.pressScale(),
                )
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            AnimatedVisibility(vm.busyMessage != null) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            when {
                vm.documents.isEmpty() -> EmptyLibrary(onScan = { vm.startScan() }, onImport = { importPhotos() })
                docs.isEmpty() -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.search_none, query), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                else -> LazyVerticalGrid(
                    columns = if (settings.grid) GridCells.Adaptive(152.dp) else GridCells.Fixed(1),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 120.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(if (settings.grid) 20.dp else 8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            pluralStringResource(R.plurals.doc_count, docs.size, docs.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                    items(docs, key = { it.path }) { f ->
                        val actions = DocActions(
                            open = { openPdf(ctx, f) },
                            share = { sharePdf(ctx, f) },
                            save = { saveTarget = f.name; saveToDevice.launch(f.name) },
                            rename = { toRename = f },
                            delete = { toDelete = f },
                            cloud = vm.cloud,
                            file = f,
                        )
                        if (settings.grid) DocumentCard(vm, f, f == vm.lastExport, actions, Modifier.animateItem())
                        else DocumentRow(vm, f, f == vm.lastExport, actions, Modifier.animateItem())
                    }
                }
            }
        }
    }

    toDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            icon = { Ic(R.drawable.ic_delete, null) },
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = { Text(stringResource(R.string.delete_confirm_text, f.nameWithoutExtension)) },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteDocument(f)
                    toDelete = null
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    toRename?.let { f ->
        var name by remember(f) { mutableStateOf(f.nameWithoutExtension) }
        AlertDialog(
            onDismissRequest = { toRename = null },
            title = { Text(stringResource(R.string.rename_title)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.export_name)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    if (!vm.renameDocument(f, name)) Toast.makeText(ctx, R.string.rename_failed, Toast.LENGTH_SHORT).show()
                    toRename = null
                }) { Text(stringResource(R.string.action_rename)) }
            },
            dismissButton = { TextButton(onClick = { toRename = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private class DocActions(
    val open: () -> Unit,
    val share: () -> Unit,
    val save: () -> Unit,
    val rename: () -> Unit,
    val delete: () -> Unit,
    val cloud: CloudSync?,
    val file: File,
)

@Composable
private fun EmptyLibrary(onScan: () -> Unit, onImport: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(92.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Ic(R.drawable.ic_pdf, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.library_empty_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.library_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onScan, modifier = Modifier.height(52.dp).pressScale()) {
                Ic(R.drawable.ic_camera, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.action_scan))
            }
            FilledTonalButton(onClick = onImport, modifier = Modifier.height(52.dp).pressScale()) {
                Ic(R.drawable.ic_photos, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.action_import))
            }
        }
        Spacer(Modifier.height(32.dp))
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = CircleShape) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Ic(R.drawable.ic_lock, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.privacy_badge), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun PdfThumb(vm: ScanViewModel, f: File, modifier: Modifier) {
    val bmp by produceState(vm.cachedPdfThumb(f), vm.pdfThumbKey(f)) { value = vm.pdfThumbnail(f) }
    Box(modifier.background(Aqua.colors.paperSheet), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) {
            Image(b.asImageBitmap(), null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
        } else {
            Ic(R.drawable.ic_pdf, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun detailsText(vm: ScanViewModel, f: File): String {
    val ctx = LocalContext.current
    val pages by produceState(0, vm.pdfThumbKey(f)) { value = vm.pdfPageCount(f) }
    val size = Formatter.formatShortFileSize(ctx, f.length())
    val date = DateUtils.getRelativeTimeSpanString(f.lastModified()).toString()
    return if (pages > 0) pluralStringResource(R.plurals.doc_details_pages, pages, pages, size, date)
    else stringResource(R.string.doc_details, date, size)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DocumentCard(vm: ScanViewModel, f: File, highlighted: Boolean, a: DocActions, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    val pages by produceState(0, vm.pdfThumbKey(f)) { value = vm.pdfPageCount(f) }
    val hairline = Aqua.colors.paperHairline
    val sheet = Aqua.colors.paperSheet
    // A document is shown as its first page: flat cut paper with a hairline
    // (no shadows while scrolling). Several pages show a second sheet's edge.
    Column(modifier.fillMaxWidth().pressScale(0.96f).combinedClickable(interactionSource = null, indication = null, onClick = a.open, onLongClick = { menu = true })) {
        Box(
            Modifier.fillMaxWidth().padding(top = 4.dp).drawBehind {
                if (pages > 1) {
                    val inset = 5.dp.toPx()
                    val top = -3.dp.toPx()
                    drawRoundRect(sheet.copy(alpha = 0.85f), Offset(inset, top), Size(size.width - 2 * inset, 4.dp.toPx()), CornerRadius(2.dp.toPx()))
                    drawRoundRect(hairline, Offset(inset, top), Size(size.width - 2 * inset, 4.dp.toPx()), CornerRadius(2.dp.toPx()), style = Stroke(1.dp.toPx()))
                }
            },
        ) {
            PdfThumb(
                vm, f,
                Modifier.fillMaxWidth().aspectRatio(1f / 1.28f)
                    .border(if (highlighted) 2.dp else 1.dp, if (highlighted) MaterialTheme.colorScheme.primary else hairline, PaperShape)
                    .clip(PaperShape),
            )
            if (highlighted) Text(
                stringResource(R.string.badge_new),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
            )
            a.cloud?.statusText(f)?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                        .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        Row(Modifier.padding(start = 2.dp, top = 10.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 2.dp)) {
                Text(
                    f.nameWithoutExtension,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    detailsText(vm, f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconAction(R.drawable.ic_more_vert, stringResource(R.string.action_more)) { menu = true }
                DocMenu(menu, { menu = false }, a)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DocumentRow(vm: ScanViewModel, f: File, highlighted: Boolean, a: DocActions, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    Card(
        modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (highlighted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Row(
            Modifier.pressScale(0.98f).combinedClickable(onClick = a.open, onLongClick = { menu = true }).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PdfThumb(vm, f, Modifier.size(width = 44.dp, height = 56.dp).border(1.dp, Aqua.colors.paperHairline, PaperShape).clip(PaperShape))
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(f.nameWithoutExtension, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    detailsText(vm, f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                a.cloud?.statusText(f)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            IconAction(R.drawable.ic_share, stringResource(R.string.action_share), onClick = a.share)
            Box {
                IconAction(R.drawable.ic_more_vert, stringResource(R.string.action_more)) { menu = true }
                DocMenu(menu, { menu = false }, a)
            }
        }
    }
}

@Composable
private fun DocMenu(expanded: Boolean, dismiss: () -> Unit, a: DocActions) {
    DropdownMenu(expanded = expanded, onDismissRequest = dismiss) {
        @Composable
        fun item(icon: Int, label: Int, action: () -> Unit) = DropdownMenuItem(
            text = { Text(stringResource(label)) },
            leadingIcon = { Ic(icon, null) },
            onClick = { dismiss(); action() },
        )
        item(R.drawable.ic_open, R.string.action_open, a.open)
        item(R.drawable.ic_share, R.string.action_share, a.share)
        item(R.drawable.ic_edit, R.string.action_rename, a.rename)
        item(R.drawable.ic_download, R.string.action_save_to_device, a.save)
        a.cloud?.let { c ->
            DropdownMenuItem(
                text = { Text(c.uploadActionText()) },
                leadingIcon = { Ic(R.drawable.ic_open, null) },
                onClick = { dismiss(); c.upload(a.file) },
            )
        }
        item(R.drawable.ic_delete, R.string.action_delete, a.delete)
    }
}

fun SortOrder.label(): Int = when (this) {
    SortOrder.NEWEST -> R.string.sort_newest
    SortOrder.OLDEST -> R.string.sort_oldest
    SortOrder.NAME -> R.string.sort_name
    SortOrder.SIZE -> R.string.sort_size
}

private fun uriFor(ctx: Context, f: File) = DocumentProvider.uri(ctx, f)

private fun sharePdf(ctx: Context, f: File) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uriFor(ctx, f))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, f.nameWithoutExtension))
}

private fun openPdf(ctx: Context, f: File) {
    val view = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uriFor(ctx, f), "application/pdf")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        ctx.startActivity(view)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(ctx, R.string.no_pdf_viewer, Toast.LENGTH_SHORT).show()
    }
}
