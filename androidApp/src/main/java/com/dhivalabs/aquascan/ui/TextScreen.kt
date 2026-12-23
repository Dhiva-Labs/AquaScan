// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.ScanViewModel

/** Shows the recognised text: edit it, copy it, share it or save it as a .txt file. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextScreen(vm: ScanViewModel) {
    val ctx = LocalContext.current
    val saveTxt = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) vm.saveTextToUri(vm.recognizedText, uri) { ok ->
            Toast.makeText(ctx, if (ok) R.string.saved_to_device else R.string.save_failed, Toast.LENGTH_SHORT).show()
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.text_title)) },
                navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.action_back)) { vm.back() } },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = {
                        val clip = ClipData.newPlainText(ctx.getString(R.string.text_title), vm.recognizedText)
                        // Keeps the text out of the clipboard preview Android shows on top of the app.
                        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                        val ok = ctx.tryText { ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip) }
                        if (ok) Toast.makeText(ctx, R.string.copied, Toast.LENGTH_SHORT).show()
                    }, enabled = vm.recognizedText.isNotEmpty()) { Text(stringResource(R.string.action_copy)) }
                    OutlinedButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, vm.recognizedText)
                        ctx.tryText { ctx.startActivity(Intent.createChooser(send, null)) }
                    }, enabled = vm.recognizedText.isNotEmpty()) { Text(stringResource(R.string.action_share)) }
                    OutlinedButton(onClick = { saveTxt.launch(vm.document.title + ".txt") }, enabled = vm.recognizedText.isNotEmpty()) {
                        Text(stringResource(R.string.action_save_txt))
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 12.dp)) {
            vm.busyMessage?.let {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
            if (vm.ocrLanguages.size > 1) {
                Text(stringResource(R.string.ocr_language), style = MaterialTheme.typography.labelLarge)
                LanguageChips(vm, rereadOnChange = true)
            }
            if (vm.recognizedText.isEmpty() && vm.busyMessage == null) {
                Text(
                    stringResource(R.string.text_none_found),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
            OutlinedTextField(
                value = vm.recognizedText,
                onValueChange = { vm.recognizedText = it },
                modifier = Modifier.fillMaxWidth().weight(1f).padding(vertical = 8.dp),
                textStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
            )
        }
    }
}

/** Android refuses to pass on very long texts (hundreds of pages): points to "Save .txt" then. */
private inline fun Context.tryText(action: () -> Unit): Boolean = try {
    action()
    true
} catch (_: RuntimeException) {
    Toast.makeText(this, R.string.text_too_long, Toast.LENGTH_LONG).show()
    false
}

/** Picks the OCR language; with [rereadOnChange] the pages are read again in the new language. */
@Composable
fun LanguageChips(vm: ScanViewModel, rereadOnChange: Boolean = false) {
    val ctx = LocalContext.current
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (lang in vm.ocrLanguages) {
            FilterChip(
                selected = vm.ocrLanguage == lang,
                onClick = {
                    if (vm.ocrLanguage != lang) {
                        vm.chooseOcrLanguage(lang)
                        if (rereadOnChange) vm.readText { err ->
                            Toast.makeText(ctx, ctx.getString(R.string.read_text_failed, err), Toast.LENGTH_LONG).show()
                        }
                    }
                },
                label = { Text(lang.nativeName()) },
                shape = androidx.compose.foundation.shape.CircleShape,
            )
        }
    }
}

/** Short native-script name for chips: English, தமிழ், हिन्दी. */
fun com.dhivalabs.aquascan.core.ocr.OcrLanguage.nativeName(): String = when (code) {
    "ta" -> "தமிழ்"
    "hi" -> "हिन्दी"
    else -> "English"
}
