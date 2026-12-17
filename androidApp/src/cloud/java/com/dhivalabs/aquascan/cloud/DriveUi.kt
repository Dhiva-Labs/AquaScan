// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhivalabs.aquascan.R

@Composable
internal fun DriveTopBarAction(sync: DriveSync) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(stringResource(R.string.drive_action)) }
    if (open) DriveDialog(sync) { open = false }
}

@Composable
private fun DriveDialog(sync: DriveSync, close: () -> Unit) {
    val ctx = LocalContext.current
    val connected by sync.connected.collectAsState()
    val auto by sync.autoUpload.collectAsState()
    val error by sync.lastError.collectAsState()
    val signingIn by sync.signingIn.collectAsState()
    val states by sync.states.collectAsState()
    var ownClient by remember { mutableStateOf(!sync.auth.hasClient) }
    var clientId by remember { mutableStateOf(if (sync.auth.usesOwnClient) sync.auth.clientId else "") }
    var clientSecret by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.drive_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!connected) {
                    Text(stringResource(R.string.drive_intro))
                    if (signingIn) {
                        Text(stringResource(R.string.drive_waiting))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    if (ownClient) {
                        Text(
                            stringResource(if (sync.auth.hasClient) R.string.drive_own_client_hint else R.string.drive_no_client),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(clientId, { clientId = it }, label = { Text(stringResource(R.string.drive_client_id)) }, singleLine = true)
                        OutlinedTextField(clientSecret, { clientSecret = it }, label = { Text(stringResource(R.string.drive_client_secret)) }, singleLine = true)
                    } else {
                        TextButton(onClick = { ownClient = true }) { Text(stringResource(R.string.drive_use_own_client)) }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.drive_auto_upload), Modifier.weight(1f))
                        Switch(checked = auto, onCheckedChange = { sync.setAutoUpload(it) })
                    }
                    val done = states.values.count { it == UploadState.Uploaded }
                    val waiting = states.values.count { it == UploadState.Queued || it == UploadState.Uploading }
                    val failed = states.values.count { it == UploadState.Failed }
                    Text(stringResource(R.string.drive_counts, done, waiting, failed))
                    if (waiting > 0) LinearProgressIndicator(Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { sync.uploadAll() }) { Text(stringResource(R.string.drive_upload_all)) }
                    Text(stringResource(R.string.drive_where), style = MaterialTheme.typography.bodySmall)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            if (!connected) {
                Button(
                    enabled = !signingIn && (if (ownClient) clientId.isNotBlank() else sync.auth.hasClient),
                    onClick = {
                        if (ownClient && clientId.isNotBlank()) sync.setOwnClient(clientId, clientSecret)
                        sync.connect { url ->
                            try {
                                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(ctx, R.string.drive_no_browser, Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                ) { Text(stringResource(R.string.drive_connect)) }
            } else {
                TextButton(onClick = close) { Text(stringResource(R.string.drive_close)) }
            }
        },
        dismissButton = {
            if (connected) {
                TextButton(onClick = { sync.disconnect() }) { Text(stringResource(R.string.drive_disconnect)) }
            } else {
                TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

/** Short label for a document row, or null when it has no upload record. */
@Composable
internal fun uploadLabel(state: UploadState?): String? = when (state) {
    UploadState.Queued -> stringResource(R.string.drive_state_queued)
    UploadState.Uploading -> stringResource(R.string.drive_state_uploading)
    UploadState.Uploaded -> stringResource(R.string.drive_state_uploaded)
    UploadState.Failed -> stringResource(R.string.drive_state_failed)
    null -> null
}
