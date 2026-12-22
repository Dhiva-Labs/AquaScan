// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import com.dhivalabs.aquascan.AquaScanApp
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.core.vault.DocumentSource
import com.dhivalabs.aquascan.core.vault.SourceInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** One document's record in the upload state file. */
internal data class Entry(
    val state: UploadState,
    val size: Long = 0,
    val md5: String = "",
    val session: String? = null,
    val driveId: String? = null,
    val error: String? = null,
    val retryAt: Long = 0,
    val attempts: Int = 0,
)

/**
 * Upload-only, CloudDrop style: new PDFs go to My Drive/AquaScan; nothing is
 * ever deleted in Drive. Uploads are resumable (the session is saved, so they
 * continue after a network drop or an app restart), retry with backoff from
 * 5 s to 15 min, and count as done only when Drive's MD5 matches the file.
 */
class DriveSync internal constructor(private val app: Application) : CloudSync {
    private val prefs = app.getSharedPreferences("cloud_drive", Context.MODE_PRIVATE)
    internal val auth = DriveAuth(prefs)
    private val api = DriveApi(auth)
    private val docs = File(app.filesDir, "documents")
    private val stateFile = File(File(app.filesDir, "cloud").apply { mkdirs() }, "drive-uploads.json")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val entries = MutableStateFlow(load())
    private val _states = MutableStateFlow(entries.value.mapValues { it.value.state })
    override val states: StateFlow<Map<String, UploadState>> = _states.asStateFlow()

    /** Shown in settings: connected, auto-upload, last error, busy. */
    internal val connected = MutableStateFlow(auth.signedIn)
    internal val autoUpload = MutableStateFlow(prefs.getBoolean("auto_upload", true))
    internal val lastError = MutableStateFlow<String?>(null)
    internal val signingIn = MutableStateFlow(false)

    private val workerLock = Any()
    private var worker: Job? = null
    private val wake = MutableStateFlow(0)

    init {
        // An upload interrupted by the app closing goes back to the queue.
        update { m -> m.mapValues { (_, e) -> if (e.state == UploadState.Uploading) e.copy(state = UploadState.Queued) else e } }
        kick()
    }

    // CloudSync -----------------------------------------------------------------

    override fun documentSaved(file: File) {
        if (connected.value && autoUpload.value) upload(file)
    }

    override fun upload(file: File) {
        update { m ->
            val old = m[file.name]
            if (old?.state == UploadState.Uploading) m
            else m + (file.name to (old ?: Entry(UploadState.Queued)).copy(state = UploadState.Queued, retryAt = 0, attempts = 0, error = null))
        }
        kick()
    }

    override fun forget(file: File) {
        update { it - file.name }
    }

    @Composable
    override fun TopBarAction() = DriveTopBarAction(this)

    @Composable
    override fun statusText(file: File): String? {
        val all by states.collectAsState()
        return uploadLabel(all[file.name])
    }

    @Composable
    override fun uploadActionText(): String = stringResource(R.string.drive_upload)

    // Settings ------------------------------------------------------------------

    internal fun setAutoUpload(on: Boolean) {
        prefs.edit().putBoolean("auto_upload", on).apply()
        autoUpload.value = on
    }

    /** Queues every document that is not in Drive yet. */
    internal fun uploadAll() {
        docs.listFiles { f -> f.isFile && f.name.endsWith(".pdf") }.orEmpty()
            .filter { entries.value[it.name]?.state != UploadState.Uploaded }
            .forEach { upload(it) }
    }

    /** Starts the Google sign-in; [openUrl] shows the consent page in a browser. */
    internal fun connect(openUrl: (String) -> Unit) {
        if (signingIn.value) return
        lastError.value = null
        val pending = runCatching { auth.begin() }.getOrElse {
            lastError.value = it.message
            return
        }
        signingIn.value = true
        scope.launch {
            try {
                pending.finish()
                connected.value = true
                if (autoUpload.value) uploadAll()
                kick()
            } catch (e: Exception) {
                lastError.value = e.message ?: "Sign-in failed"
            } finally {
                signingIn.value = false
            }
        }
        openUrl(pending.url)
    }

    internal fun disconnect() {
        scope.launch {
            auth.signOut()
            connected.value = false
            // Uploaded files stay in Drive; local records of them stay too,
            // so connecting the same account again does not upload twice.
            update { m -> m.filterValues { it.state == UploadState.Uploaded } }
        }
    }

    internal fun setOwnClient(id: String, secret: String) = auth.setOwnClient(id, secret)

    // The worker ----------------------------------------------------------------

    private fun kick() {
        synchronized(workerLock) {
            wake.value++
            if (worker == null) worker = scope.launch { drain() }
        }
    }

    /** Uploads queued documents one at a time until none is left. */
    private suspend fun drain() {
        while (true) {
            val seen = wake.value
            val now = System.currentTimeMillis()
            val queued = if (!auth.signedIn) {
                connected.value = false
                emptyMap()
            } else {
                entries.value.filter { (_, e) -> e.state == UploadState.Queued || (e.state == UploadState.Failed && e.retryAt > 0) }
            }
            if (queued.isEmpty()) {
                synchronized(workerLock) {
                    if (wake.value == seen) {
                        worker = null
                        return
                    }
                }
                continue
            }
            val ready = queued.entries.filter { it.value.retryAt <= now }.minByOrNull { it.value.retryAt }
            if (ready == null) {
                // Sleep until the next retry, or until the user does something.
                val until = queued.values.minOf { it.retryAt }
                while (System.currentTimeMillis() < until && wake.value == seen) delay(1000)
                if (wake.value != seen) {
                    update { m -> m.mapValues { (_, e) -> if (e.state == UploadState.Failed && e.retryAt > 0) e.copy(retryAt = 1) else e } }
                }
                continue
            }
            uploadOne(ready.key)
        }
    }

    private suspend fun uploadOne(name: String) {
        val file = File(docs, name)
        if (!file.isFile) {
            update { it - name }
            return
        }
        set(name) { it.copy(state = UploadState.Uploading, error = null) }
        try {
            AquaScanApp.storage.vault.open(file).use { send(name, it) }
        } catch (e: SignInNeededException) {
            // Paused until the user connects again (no retry loop on a dead sign-in).
            auth.signOutLocally()
            connected.value = false
            lastError.value = e.message
            set(name) { it.copy(state = UploadState.Queued, error = e.message) }
        } catch (e: Exception) {
            Log.w("AquaScan", "Drive upload of a document failed: ${e.message}")
            set(name) {
                val n = it.attempts + 1
                it.copy(state = UploadState.Failed, error = e.message, attempts = n, retryAt = retryTime(n))
            }
        }
    }

    private suspend fun send(name: String, doc: DocumentSource) {
        val size = doc.size
        val md5 = md5Of(SourceInputStream(doc))
        var e = entries.value[name] ?: return
        // Already in Drive with this content? Then there is nothing to do.
        if (e.driveId != null && e.md5.equals(md5, true) && api.stillThere(e.driveId!!, md5)) {
            set(name) { it.copy(state = UploadState.Uploaded) }
            return
        }
        if (e.size != size || !e.md5.equals(md5, true)) {
            e = set(name) { it.copy(size = size, md5 = md5, session = null, driveId = null) }
        }
        var sent: Long = 0
        var session: String? = null
        val saved = e.session
        if (saved != null) {
            when (val p = api.query(saved, size)) {
                is DriveApi.Progress.Partial -> {
                    session = saved
                    sent = p.received
                }
                is DriveApi.Progress.Done -> return finished(name, md5, p.file)
                DriveApi.Progress.Expired -> session = null
            }
        }
        val url: String = session ?: openSession(name, size).also { opened -> set(name) { it.copy(session = opened) } }
        while (true) {
            when (val p = api.sendChunk(url, doc, sent)) {
                is DriveApi.Progress.Partial -> sent = p.received
                is DriveApi.Progress.Done -> return finished(name, md5, p.file)
                DriveApi.Progress.Expired -> {
                    set(name) { it.copy(session = null) }
                    throw TransientException("The upload session expired")
                }
            }
        }
    }

    /** A new resumable session in My Drive/AquaScan (folder made or found again if needed). */
    private suspend fun openSession(name: String, size: Long): String {
        val cached = prefs.getString("folder_id", null)
        val folder = api.folder(cached)
        prefs.edit().putString("folder_id", folder).apply()
        return try {
            api.startUpload(name, folder, size)
        } catch (_: FolderGoneException) {
            val fresh = api.folder(null)
            prefs.edit().putString("folder_id", fresh).apply()
            api.startUpload(name, fresh, size)
        }
    }

    /** Done only when Drive holds exactly our bytes. */
    private fun finished(name: String, md5: String, f: DriveApi.Uploaded) {
        if (f.md5.equals(md5, ignoreCase = true)) {
            set(name) { it.copy(state = UploadState.Uploaded, driveId = f.id, session = null, error = null, attempts = 0, retryAt = 0) }
        } else {
            // Corrupted on the way: upload again from scratch.
            set(name) {
                val n = it.attempts + 1
                it.copy(
                    state = UploadState.Failed, session = null, error = "Checksum did not match; uploading again",
                    attempts = n, retryAt = retryTime(n),
                )
            }
        }
    }

    // State file ----------------------------------------------------------------

    private fun set(name: String, change: (Entry) -> Entry): Entry {
        var result: Entry? = null
        update { m ->
            val e = m[name] ?: return@update m
            m + (name to change(e).also { result = it })
        }
        return result ?: Entry(UploadState.Queued)
    }

    @Synchronized
    private fun update(change: (Map<String, Entry>) -> Map<String, Entry>) {
        val next = change(entries.value)
        if (next == entries.value) return
        entries.value = next
        _states.value = next.mapValues { it.value.state }
        save(next)
    }

    private fun load(): Map<String, Entry> = runCatching {
        val j = JSONObject(stateFile.readText())
        j.keys().asSequence().associateWith { k ->
            val o = j.getJSONObject(k)
            Entry(
                state = UploadState.valueOf(o.optString("state", "Queued")),
                size = o.optLong("size"),
                md5 = o.optString("md5"),
                session = o.optString("session").ifEmpty { null },
                driveId = o.optString("driveId").ifEmpty { null },
                error = o.optString("error").ifEmpty { null },
                retryAt = o.optLong("retryAt"),
                attempts = o.optInt("attempts"),
            )
        }
    }.getOrDefault(emptyMap())

    private fun save(m: Map<String, Entry>) {
        val j = JSONObject()
        m.forEach { (k, e) ->
            j.put(
                k,
                JSONObject().put("state", e.state.name).put("size", e.size).put("md5", e.md5)
                    .put("session", e.session ?: "").put("driveId", e.driveId ?: "").put("error", e.error ?: "")
                    .put("retryAt", e.retryAt).put("attempts", e.attempts),
            )
        }
        val tmp = File(stateFile.path + ".tmp")
        tmp.writeText(j.toString())
        tmp.renameTo(stateFile)
    }
}

/** When to try again; 0 = stop after 10 tries (the user can tap Upload again). */
internal fun retryTime(attempt: Int): Long = if (attempt >= 10) 0 else System.currentTimeMillis() + backoffMs(attempt)

/** 5 s, 10 s, 20 s … up to 15 minutes. */
internal fun backoffMs(attempt: Int): Long = minOf(5_000L shl (attempt - 1).coerceIn(0, 20), 15 * 60_000L)

internal fun md5Of(input: InputStream): String {
    val d = MessageDigest.getInstance("MD5")
    val buf = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        d.update(buf, 0, n)
    }
    return d.digest().joinToString("") { "%02x".format(it) }
}
