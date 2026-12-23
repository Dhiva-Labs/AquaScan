// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.dhivalabs.aquascan.AppSettings
import com.dhivalabs.aquascan.Doc
import com.dhivalabs.aquascan.PdfInfo
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import com.dhivalabs.aquascan.Screen
import com.dhivalabs.aquascan.SortOrder
import com.dhivalabs.aquascan.cloud.CloudSync
import com.dhivalabs.aquascan.data.DocumentProvider
import java.io.File

/** What the user was about to do when an unfinished scan was found. */
private enum class Start { SCAN, IMPORT }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LibraryScreen(vm: ScanViewModel) {
    val ctx = LocalContext.current
    val settings = vm.settings
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        vm.importUris(uris)
    }
    fun begin(start: Start) = when (start) {
        Start.SCAN -> vm.startScan()
        Start.IMPORT -> pickImages.openPhotos(vm)
    }

    // Kept while the system's file picker is open, which can outlive this activity.
    var saveTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val saveToDevice = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) vm.storage.document(saveTarget)?.let { vm.copyToUri(it, uri) } ?: vm.say(R.string.save_failed)
        saveTarget = null
    }
    var toDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var toRename by rememberSaveable { mutableStateOf<String?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var asking by rememberSaveable { mutableStateOf<Start?>(null) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val stopSearch = { searching = false; query = "" }
    BackHandler(enabled = searching) { stopSearch() }

    val unfinished = vm.unfinishedPages
    fun ask(start: Start) = if (unfinished > 0) asking = start else begin(start)

    val short = isShortWindow()
    val empty = vm.documents.isEmpty()
    val docs = remember(vm.documents, query, settings.sort) { vm.arrange(vm.documents, query, settings.sort) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val large = !searching && !empty && !short
    val grid = rememberLazyGridState()
    // A document just saved comes into view, whatever was searched for or scrolled to before.
    LaunchedEffect(vm.toShow) {
        val saved = vm.toShow ?: return@LaunchedEffect
        vm.toShow = null
        stopSearch()
        val at = vm.arrange(vm.documents, "", settings.sort).indexOfFirst { it.file == saved }
        grid.requestScrollToItem(if (at < 4) 0 else at + 1)
    }
    val expandScan by remember { derivedStateOf { grid.firstVisibleItemIndex == 0 } }

    Scaffold(
        modifier = if (large) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection) else Modifier,
        snackbarHost = { SnackbarHost(LocalSnackbar.current) },
        topBar = {
            val actions: @Composable RowScope.() -> Unit = {
                if (!empty) {
                    if (!searching) IconAction(R.drawable.ic_search, stringResource(R.string.action_search)) { searching = true }
                    SortAction(settings) { grid.requestScrollToItem(0) }
                }
                if (!searching) {
                    vm.cloud?.TopBarAction()
                    IconAction(R.drawable.ic_settings, stringResource(R.string.settings_title)) { vm.go(Screen.Settings) }
                }
            }
            when {
                searching -> TopAppBar(
                    title = { SearchField(query) { query = it; grid.requestScrollToItem(0) } },
                    navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.action_back)) { stopSearch() } },
                    actions = actions,
                )
                large -> LargeTopAppBar(
                    title = { Text(stringResource(R.string.library_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = actions,
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer),
                )
                else -> TopAppBar(
                    title = { Text(stringResource(R.string.library_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = actions,
                    expandedHeight = if (short) 48.dp else 64.dp,
                )
            }
        },
        floatingActionButton = {
            // With nothing saved yet, the same two actions are in the middle of the screen.
            if (!empty && !(searching && WindowInsets.isImeVisible)) {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SmallFloatingActionButton(
                        onClick = { ask(Start.IMPORT) },
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.size(48.dp).pressScale(),
                    ) {
                        Ic(R.drawable.ic_photos, stringResource(R.string.action_import))
                    }
                    ExtendedFloatingActionButton(
                        onClick = { ask(Start.SCAN) },
                        shape = RoundedCornerShape(20.dp),
                        icon = { Ic(R.drawable.ic_camera, stringResource(R.string.action_scan)) },
                        text = { Text(stringResource(R.string.action_scan), Modifier.clearAndSetSemantics { }) },
                        expanded = expandScan,
                        modifier = Modifier.pressScale(),
                    )
                }
            }
        },
    ) { pad ->
        val card: @Composable () -> Unit = {
            DraftCard(vm, unfinished, onContinue = { vm.continueScan() }, onDiscard = { confirmDiscard = true })
        }
        Box(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize()) {
            when {
                empty -> EmptyLibrary(
                    short, offline = vm.cloud == null, draft = if (unfinished > 0) card else null,
                    onScan = { ask(Start.SCAN) }, onImport = { ask(Start.IMPORT) },
                )
                docs.isEmpty() -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.search_none, query.trim()),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                else -> LazyVerticalGrid(
                    state = grid,
                    columns = if (settings.grid) GridCells.Adaptive(152.dp) else GridCells.Adaptive(400.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 136.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(if (settings.grid) 20.dp else 8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (unfinished > 0 && !searching) item(key = "draft", span = { GridItemSpan(maxLineSpan) }) { card() }
                    item(key = "count", span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            pluralStringResource(R.plurals.doc_count, docs.size, docs.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                    items(docs, key = { it.file.path }) { d ->
                        val f = d.file
                        val actions = DocActions(
                            open = { vm.withDocument(f) { doc -> openPdf(ctx, doc) { vm.say(it) } } },
                            share = { vm.withDocument(f) { sharePdf(ctx, it) } },
                            save = { vm.withDocument(f) { saveTarget = it.name; saveToDevice.open(it.name, vm) } },
                            rename = { toRename = f.path },
                            delete = { toDelete = f.path },
                            cloud = vm.cloud,
                            file = f,
                        )
                        if (settings.grid) DocumentCard(vm, d, f == vm.lastExport, actions, Modifier.animateItem())
                        else DocumentRow(vm, d, f == vm.lastExport, actions, Modifier.animateItem())
                    }
                }
            }
        }
    }

    asking?.let { start ->
        UnfinishedDialog(
            unfinished,
            onAdd = { asking = null; begin(start) },
            onNew = { asking = null; vm.startOver(); begin(start) },
            onDismiss = { asking = null },
        )
    }
    if (confirmDiscard) DiscardDialog(vm) { confirmDiscard = false }
    toDelete?.let { path ->
        val f = File(path)
        ConfirmDialog(
            title = stringResource(R.string.delete_confirm_title),
            text = stringResource(R.string.delete_confirm_text, f.nameWithoutExtension),
            confirm = stringResource(R.string.action_delete),
            dismiss = stringResource(R.string.cancel),
            onConfirm = { vm.deleteDocument(f) },
            onDismiss = { toDelete = null },
        )
    }
    toRename?.let { path ->
        val f = File(path)
        NameDialog(f.nameWithoutExtension, onDismiss = { toRename = null }) { vm.renameDocument(f, it) }
    }
}

@Composable
private fun SortAction(settings: AppSettings, onSorted: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconAction(R.drawable.ic_sort, stringResource(R.string.action_sort)) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (o in SortOrder.entries) {
                DropdownMenuItem(
                    text = { Text(stringResource(o.label())) },
                    trailingIcon = { if (settings.sort == o) Ic(R.drawable.ic_check, null) },
                    onClick = { settings.sort = o; onSorted(); open = false },
                    modifier = Modifier.semantics { selected = settings.sort == o },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(if (settings.grid) R.string.view_list else R.string.view_grid)) },
                leadingIcon = { Ic(if (settings.grid) R.drawable.ic_list else R.drawable.ic_grid, null) },
                onClick = { settings.grid = !settings.grid; open = false },
            )
        }
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // Ready to type at once, but not again after a turn of the phone.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!asked) { asked = true; focus.requestFocus() } }
    TextField(
        value = query,
        onValueChange = onChange,
        placeholder = { Text(stringResource(R.string.search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        shape = CircleShape,
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
    )
}

/** The scan in progress, always in sight until it is saved or discarded. */
@Composable
private fun DraftCard(vm: ScanViewModel, pages: Int, onContinue: () -> Unit, onDiscard: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            vm.document.pages.firstOrNull()?.let {
                PageImage(
                    vm, it, ContentScale.Crop,
                    Modifier.size(width = 56.dp, height = 72.dp).border(1.dp, Aqua.colors.paperHairline, PaperShape).clip(PaperShape)
                        .background(Aqua.colors.paperSheet),
                )
            }
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Text(stringResource(R.string.draft_title), style = MaterialTheme.typography.titleMedium)
                Text(pluralStringResource(R.plurals.draft_pages, pages, pages), style = MaterialTheme.typography.bodyMedium)
                FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onContinue) { Text(stringResource(R.string.draft_continue)) }
                    TextButton(onClick = onDiscard, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSecondaryContainer)) {
                        Text(stringResource(R.string.action_discard))
                    }
                }
            }
        }
    }
}

/** Scan or import with a scan still open: add to it, or start over. */
@Composable
private fun UnfinishedDialog(pages: Int, onAdd: () -> Unit, onNew: () -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            // Words and buttons scroll together: with large text, what "Start new" deletes must still be readable.
            Column(
                Modifier.widthIn(min = 280.dp, max = 400.dp).verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.draft_ask_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                Text(
                    pluralStringResource(R.plurals.draft_ask_text, pages, pages),
                    Modifier.padding(top = 12.dp, bottom = 20.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onAdd, Modifier.fillMaxWidth()) { Text(stringResource(R.string.draft_add)) }
                TextButton(
                    onClick = onNew, Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.draft_new)) }
                TextButton(onClick = onDismiss, Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel)) }
            }
        }
    }
}

/** Asks for a name, with the current one selected so typing replaces it. */
@Composable
fun NameDialog(current: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(current, TextRange(0, current.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val done = { if (name.text.isNotBlank()) { onDismiss(); onDone(name.text.trim()) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_title)) },
        text = {
            NoAutofill()
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(stringResource(R.string.export_name)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { done() }),
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = { TextButton(enabled = name.text.isNotBlank(), onClick = done) { Text(stringResource(R.string.action_rename)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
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
private fun EmptyLibrary(short: Boolean, offline: Boolean, draft: (@Composable () -> Unit)?, onScan: () -> Unit, onImport: () -> Unit) {
    val words: @Composable () -> Unit = {
        if (draft == null) {
            Box(
                Modifier.size(if (short) 64.dp else 92.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Ic(R.drawable.ic_pdf, null, Modifier.size(if (short) 32.dp else 44.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Spacer(Modifier.height(if (short) 12.dp else 24.dp))
        }
        Text(
            stringResource(if (draft == null) R.string.library_empty_title else R.string.library_none_saved),
            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.library_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
    val actions: @Composable () -> Unit = {
        ScanOrImport(onScan, onImport)
        // The offline promise only holds in the build without cloud upload.
        if (offline) {
            Spacer(Modifier.height(if (short) 16.dp else 32.dp))
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = CircleShape) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Ic(R.drawable.ic_lock, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.privacy_badge), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Centred when there is room, scrolling when there is not.
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            draft?.invoke()
            if (short) {
                Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { words() }
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) { actions() }
                }
            } else {
                // Not one box that takes the space left: that could shrink, and cut off the buttons.
                Spacer(Modifier.height(24.dp).weight(1f))
                words()
                Spacer(Modifier.height(24.dp))
                actions()
                Spacer(Modifier.height(24.dp).weight(1f))
            }
        }
    }
}

/** The two ways to get pages in: side by side, or stacked when the text is large. */
@Composable
fun ScanOrImport(onScan: () -> Unit, onImport: () -> Unit) {
    val each = if (isLargeText()) Modifier.widthIn(max = 320.dp).fillMaxWidth() else Modifier
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(onClick = onScan, modifier = each.heightIn(min = 52.dp).pressScale()) {
            Ic(R.drawable.ic_camera, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.action_scan))
        }
        FilledTonalButton(onClick = onImport, modifier = each.heightIn(min = 52.dp).pressScale()) {
            Ic(R.drawable.ic_photos, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.action_import))
        }
    }
}

/** What is inside a saved PDF; null until it has been read. */
@Composable
private fun pdfInfo(vm: ScanViewModel, d: Doc): PdfInfo? {
    val info by produceState(vm.cachedPdfInfo(d), d.key) { value = vm.pdfInfo(d) }
    return info
}

@Composable
private fun PdfThumb(info: PdfInfo?, modifier: Modifier) {
    Box(modifier.background(Aqua.colors.paperSheet), contentAlignment = Alignment.Center) {
        val b = info?.thumb
        if (b != null) {
            val img = remember(b) { b.asImageBitmap() }
            Image(img, null, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
        } else {
            val damaged = info != null && info.pages == 0
            Ic(if (damaged) R.drawable.ic_warning else R.drawable.ic_pdf, null, Modifier.size(32.dp), tint = Color(0xFF5B6B6D))
        }
    }
}

@Composable
private fun detailsText(d: Doc, info: PdfInfo?): String {
    val ctx = LocalContext.current
    val size = remember(d) { Formatter.formatShortFileSize(ctx, d.size).replace(' ', '\u00a0') }
    val date = if (System.currentTimeMillis() - d.modified in 0 until DateUtils.MINUTE_IN_MILLIS) stringResource(R.string.just_now)
    else DateUtils.getRelativeTimeSpanString(d.modified).toString()
    return when {
        info == null -> stringResource(R.string.doc_details, date, size)
        info.pages == 0 -> stringResource(R.string.doc_unreadable, date)
        else -> pluralStringResource(R.plurals.doc_details_pages, info.pages, info.pages, date, size)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DocumentCard(vm: ScanViewModel, d: Doc, highlighted: Boolean, a: DocActions, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    val info = pdfInfo(vm, d)
    val hairline = Aqua.colors.paperHairline
    val sheet = Aqua.colors.paperSheet
    // A document is shown as its first page: flat cut paper with a hairline
    // (no shadows while scrolling). Several pages show a second sheet's edge.
    Column(
        modifier.fillMaxWidth().pressScale(0.96f).clip(RoundedCornerShape(8.dp))
            .combinedClickable(
                onClickLabel = stringResource(R.string.action_open), onClick = a.open,
                onLongClickLabel = stringResource(R.string.action_more), onLongClick = { menu = true },
            ),
    ) {
        Box(
            Modifier.fillMaxWidth().padding(top = 4.dp).drawBehind {
                if ((info?.pages ?: 0) > 1) {
                    val inset = 5.dp.toPx()
                    val top = -3.dp.toPx()
                    drawRoundRect(sheet.copy(alpha = 0.85f), Offset(inset, top), Size(size.width - 2 * inset, 4.dp.toPx()), CornerRadius(2.dp.toPx()))
                    drawRoundRect(hairline, Offset(inset, top), Size(size.width - 2 * inset, 4.dp.toPx()), CornerRadius(2.dp.toPx()), style = Stroke(1.dp.toPx()))
                }
            },
        ) {
            PdfThumb(
                info,
                Modifier.fillMaxWidth().aspectRatio(1f / 1.28f)
                    .border(if (highlighted) 2.dp else 1.dp, if (highlighted) MaterialTheme.colorScheme.primary else hairline, PaperShape)
                    .clip(PaperShape),
            )
            if (highlighted) NewBadge(Modifier.align(Alignment.TopStart).padding(8.dp))
            a.cloud?.statusText(a.file)?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                        .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
        Row(Modifier.padding(start = 4.dp, top = 10.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 2.dp, bottom = 4.dp)) {
                Text(
                    d.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    detailsText(d, info),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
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

@Composable
private fun NewBadge(modifier: Modifier) {
    Text(
        stringResource(R.string.badge_new),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onPrimary,
        modifier = modifier.background(MaterialTheme.colorScheme.primary, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DocumentRow(vm: ScanViewModel, d: Doc, highlighted: Boolean, a: DocActions, modifier: Modifier) {
    var menu by remember { mutableStateOf(false) }
    val info = pdfInfo(vm, d)
    val container = if (highlighted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
    val quiet = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = container, contentColor = contentColorFor(container)),
    ) {
        Row(
            Modifier.pressScale(0.98f)
                .combinedClickable(
                    onClickLabel = stringResource(R.string.action_open), onClick = a.open,
                    onLongClickLabel = stringResource(R.string.action_more), onLongClick = { menu = true },
                ).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PdfThumb(info, Modifier.size(width = 44.dp, height = 56.dp).border(1.dp, Aqua.colors.paperHairline, PaperShape).clip(PaperShape))
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(d.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(detailsText(d, info), style = MaterialTheme.typography.bodySmall, color = quiet)
                a.cloud?.statusText(a.file)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quiet) }
                if (highlighted) NewBadge(Modifier.padding(top = 4.dp))
            }
            if (!isLargeText()) IconAction(R.drawable.ic_share, stringResource(R.string.action_share), onClick = a.share)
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
        // As they were when the menu opened: rows that move under the finger are easily mistaken.
        val upload = a.cloud?.menu(a.file).orEmpty()
        remember { upload }.forEach { (label, action) ->
            DropdownMenuItem(
                text = { Text(label) },
                leadingIcon = { Ic(R.drawable.ic_open, null) },
                onClick = { dismiss(); action() },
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

fun sharePdf(ctx: Context, f: File) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uriFor(ctx, f))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, f.nameWithoutExtension))
}

private fun openPdf(ctx: Context, f: File, say: (Int) -> Unit) {
    val view = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uriFor(ctx, f), "application/pdf")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        ctx.startActivity(view)
    } catch (_: ActivityNotFoundException) {
        say(R.string.no_pdf_viewer)
    }
}
