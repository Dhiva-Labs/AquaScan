// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.nativeClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel
import com.dhivalabs.aquascan.core.ocr.OcrLanguage

/** The most text other apps can be handed directly; Android refuses much more than this at once. */
private const val MAX_HANDOVER = 100_000

/** Shows the recognised text page by page: edit it, copy it, share it or save it as a .txt file. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextScreen(vm: ScanViewModel) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboard.current.let { remember(it) { PrivateClipboard(it) } }
    val saveTxt = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) vm.saveTextToUri(vm.recognizedText, uri) { ok -> vm.say(if (ok) R.string.saved_to_device else R.string.save_failed) }
    }
    LifecycleStartEffect(Unit) { onStopOrDispose { vm.keepText() } }
    val pages = vm.recognizedPages
    val hasText by remember { derivedStateOf { pages.any { it.isNotBlank() } } }
    /** Runs [use] with the whole text, unless there is more of it than the phone can pass on. */
    fun handOver(use: (String) -> Unit) {
        val text = vm.recognizedText
        // Some phones refuse even less.
        val ok = text.length <= MAX_HANDOVER && runCatching { use(text) }.isSuccess
        if (!ok) vm.say(R.string.text_too_long)
    }
    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbar.current) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.text_title)) },
                navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.action_back)) { vm.back() } },
                expandedHeight = if (isShortWindow()) 48.dp else 64.dp,
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                FlowRow(
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = {
                        handOver { text ->
                            val cm = ctx.getSystemService(ClipboardManager::class.java)
                            cm.setPrimaryClip(ClipData.newPlainText(ctx.getString(R.string.text_title), text).markPrivate())
                            // From Android 13 on, the system shows what was copied.
                            if (Build.VERSION.SDK_INT < 33) vm.say(R.string.copied)
                        }
                    }, enabled = hasText) { Text(stringResource(R.string.action_copy)) }
                    OutlinedButton(onClick = {
                        handOver { text ->
                            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                            ctx.startActivity(Intent.createChooser(send, null))
                        }
                    }, enabled = hasText) { Text(stringResource(R.string.action_share)) }
                    OutlinedButton(onClick = { saveTxt.open(vm.document.title + ".txt", vm) }, enabled = hasText) {
                        Text(stringResource(R.string.action_save_txt))
                    }
                }
            }
        },
    ) { pad ->
        // One field per page: only the pages in view are laid out, however long the scan is.
        LazyColumn(
            Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (vm.ocrLanguages.size > 1) item {
                Text(stringResource(R.string.ocr_language), style = MaterialTheme.typography.labelLarge)
                LanguageChips(vm, reread = true)
            }
            if (!hasText && !vm.textEdited) item {
                Text(
                    stringResource(R.string.text_none_found),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
            else itemsIndexed(pages) { i, text ->
                // For the Copy and Cut of the field's own menu.
                CompositionLocalProvider(LocalClipboard provides clipboard) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { vm.editText(i, it) },
                        label = { Text(stringResource(R.string.page_of, i + 1, pages.size)) },
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
    }
}

/** Picks the text recognition language; with [reread] the pages are read again in the new language. */
@Composable
fun LanguageChips(vm: ScanViewModel, reread: Boolean = false) {
    val chosen = if (reread) vm.textLanguage else vm.ocrLanguage
    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (lang in vm.ocrLanguages) {
            ChoiceChip(lang.nativeName(), chosen == lang) {
                if (chosen != lang) if (reread) vm.readAgain(lang) else vm.chooseOcrLanguage(lang)
            }
        }
    }
}

/** Asks before a new reading replaces what the user wrote. [onOpen] shows that text instead; null when it is on screen already. */
@Composable
fun RereadDialog(onAnswer: (Boolean) -> Unit, onOpen: (() -> Unit)?) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = { Text(stringResource(R.string.reread_title)) },
        text = { DialogText(stringResource(R.string.reread_text)) },
        confirmButton = { TextButton(onClick = { onAnswer(true) }) { Text(stringResource(R.string.reread_confirm)) } },
        dismissButton = {
            if (onOpen != null) TextButton(onClick = onOpen) { Text(stringResource(R.string.reread_open)) }
            TextButton(onClick = { onAnswer(false) }) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/**
 * A clipboard that keeps what is copied out of the preview Android shows on
 * top of the app, and out of keyboards that remember what they see there.
 */
@SuppressLint("VisibleForTests") // text fields accept no other kind of clipboard
private class PrivateClipboard(private val inner: Clipboard) : AndroidClipboard {
    override val clipboardManager: ClipboardManager get() = inner.nativeClipboardManager
    override suspend fun getClipEntry(): ClipEntry? = inner.getClipEntry()
    override suspend fun setClipEntry(clipEntry: ClipEntry?) = inner.setClipEntry(clipEntry?.apply { clipData.markPrivate() })
}

private fun ClipData.markPrivate() = apply {
    description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
}

/** Short native-script name for chips: English, தமிழ், हिन्दी. */
fun OcrLanguage.nativeName(): String = when (code) {
    "ta" -> "தமிழ்"
    "hi" -> "हिन्दी"
    else -> "English"
}
