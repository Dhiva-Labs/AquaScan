// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import com.dhivalabs.aquascan.R
import com.dhivalabs.aquascan.core.vault.DamagedFileException
import com.dhivalabs.aquascan.core.vault.DocumentSource
import com.dhivalabs.aquascan.core.vault.SourceInputStream
import com.dhivalabs.aquascan.core.vault.Vault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/** The upload of one document. */
internal data class Entry(
    /** A new one for every upload: an answer about an older upload finds no entry and is dropped. */
    val id: String,
    val state: UploadState,
    /** When the document was saved. A record counts only for the file it was made for. */
    val modified: Long,
    /** Queued by "Upload new PDFs automatically", not by hand. */
    val auto: Boolean = false,
    val size: Long = 0,
    val md5: String = "",
    val session: String? = null,
    val driveId: String? = null,
    val error: String? = null,
    /** When to try again after a failure; 0 = only when the user asks. */
    val retryAt: Long = 0,
    /** Failures in a row; those without a network count down from zero. */
    val attempts: Int = 0,
    /** The most bytes Google ever confirmed, over all sessions: only more than that counts as getting on. */
    val confirmed: Long = 0,
    /** Taken back by the user, and shown no more. It stays for its session: Google may have the whole file already. */
    val cancelled: Boolean = false,
)

/**
 * Upload-only, CloudDrop style: PDFs go to My Drive/AquaScan; nothing is ever
 * deleted in Drive. Only new PDFs are sent by themselves, and only after the
 * user connected; everything older waits for "Upload". Uploads are resumable
 * (the session is saved, so they continue after a network drop or an app
 * restart), retry with backoff from 5 s to 15 min, and count as done only
 * when Drive's MD5 matches the document.
 *
 * All changes to the records run on [serial], one at a time, in the order
 * they were asked for. None of them waits for the network.
 */
class DriveSync internal constructor(
    private val prefs: SharedPreferences,
    private val docs: File,
    private val stateFile: File,
    private val vault: Vault,
    internal val auth: DriveAuth,
    private val api: DriveApi,
    private val backoff: (Int) -> Long = ::backoffMs,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : CloudSync {
    private val serial = Dispatchers.IO.limitedParallelism(1)
    private val entries = MutableStateFlow<Map<String, Entry>>(emptyMap())
    override val states: StateFlow<Map<String, UploadState>> =
        entries.map { m -> m.filterValues { !it.cancelled }.mapValues { it.value.state } }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** Shown in settings. */
    internal val connected = MutableStateFlow(auth.signedIn)
    internal val autoUpload = MutableStateFlow(prefs.getBoolean("auto_upload", true))
    internal val lastError = MutableStateFlow(if (signInLost) SIGN_IN_LOST else null)
    internal val signingIn = MutableStateFlow(false)
    internal val signingOut = MutableStateFlow(false)

    /** The sign-in ended without the user: new scans wait for the same account to come back. */
    private var signInLost: Boolean
        get() = prefs.getBoolean("sign_in_lost", false)
        set(v) = prefs.edit().putBoolean("sign_in_lost", v).apply()

    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** The upload that is running; only touched on [serial]. */
    private var running: Pair<String, Job>? = null

    /** The records on disk cannot be opened right now and must not be replaced. Only touched on [serial]. */
    private var unread = true

    /** Uploads whose document was not found once. Only touched on [serial]. */
    private val missed = HashSet<String>()

    /** How often in a row the records could not be written. Only touched on [serial]. */
    private var saveFailures = 0

    /** The sign-in the user is waiting for. Whoever takes it away under [signIn] decides how it ends. */
    private var attempt: Attempt? = null
    private val signIn = Any()

    private class Attempt {
        @Volatile var pending: DriveAuth.Pending? = null
    }

    init {
        scope.launch(serial) { readRecords() }
        scope.launch { work() }
    }

    // CloudSync -----------------------------------------------------------------

    override fun documentSaved(file: File) {
        val upload = (connected.value || signInLost) && autoUpload.value
        val modified = file.lastModified()
        later {
            // An older record under this name was about another document.
            drop(file.name)
            if (upload) change { m -> m + (file.name to newEntry(modified, auto = true)) }
        }
    }

    override fun upload(file: File) {
        val modified = file.lastModified()
        later { change { m -> m + (file.name to queued(m[file.name], modified)) } }
    }

    override fun cancel(file: File) = later {
        val e = entries.value[file.name] ?: return@later
        stop(e.id)
        change { m -> m + (file.name to cancelled(e)) }
    }

    private fun queued(old: Entry?, modified: Long): Entry = when {
        old == null || !sameSave(old.modified, modified) -> newEntry(modified, auto = false)
        old.state == UploadState.Uploading -> old.copy(auto = false)
        // The Drive id and the session stay: a copy that is there already, or partly, is not sent again.
        else -> old.copy(state = UploadState.Queued, auto = false, error = null, retryAt = 0, attempts = 0, cancelled = false)
    }

    private fun newEntry(modified: Long, auto: Boolean) = Entry(UUID.randomUUID().toString(), UploadState.Queued, modified, auto)

    /**
     * The app is in front again. Android keeps apps in the background off the
     * network, so what failed for that reason need not wait any longer.
     */
    internal fun resumed() = later {
        change { m -> m.mapValues { (_, e) -> if (e.state == UploadState.Failed && e.error == NetworkException.TEXT) e.copy(retryAt = 1) else e } }
    }

    override fun forget(file: File) = later { drop(file.name) }

    /** On [serial]. */
    private fun drop(name: String) {
        stop(entries.value[name]?.id ?: return)
        change { m -> m - name }
    }

    override fun renamed(from: File, to: File) = later {
        entries.value[from.name]?.let { missed -= it.id }
        change { m -> m[from.name]?.let { m - from.name + (to.name to it) } ?: (m - to.name) }
    }

    @Composable
    override fun TopBarAction() = DriveTopBarAction(this)

    @Composable
    private fun entryOf(file: File): Entry? {
        val all by entries.collectAsState()
        return all[file.name]?.takeIf { !it.cancelled && sameSave(it.modified, file.lastModified()) }
    }

    @Composable
    override fun statusText(file: File): String? {
        val on by connected.collectAsState()
        val e = entryOf(file)
        return uploadLabel(e?.state, e?.error, on)
    }

    @Composable
    override fun menu(file: File): List<CloudMenuItem> {
        val state = entryOf(file)?.state
        val upload = CloudMenuItem(stringResource(R.string.drive_upload), R.drawable.ic_upload) { upload(file) }
        val cancel = CloudMenuItem(stringResource(R.string.drive_cancel_upload), R.drawable.ic_close) { cancel(file) }
        return when (state) {
            null, UploadState.Uploaded -> listOf(upload)
            UploadState.Queued, UploadState.Uploading -> listOf(cancel)
            UploadState.Failed -> listOf(upload, cancel)
        }
    }

    // Settings ------------------------------------------------------------------

    internal fun setAutoUpload(on: Boolean) {
        prefs.edit().putBoolean("auto_upload", on).apply()
        autoUpload.value = on
        if (!on) later {
            // Whatever was queued by itself stays on the phone.
            val drop = entries.value.values.filter { it.auto && it.state != UploadState.Uploaded }.map { it.id }.toSet()
            drop.forEach { stop(it) }
            change { m -> m.filterValues { it.id !in drop } }
        }
    }

    /** Nothing that waits for a sign-in is uploaded after it. */
    internal fun cancelWaiting() = later {
        // The sign-in can have come back since the tap.
        stop(running?.first)
        change { m -> m.mapValues { (_, e) -> cancelled(e) } }
        endLocked()
    }

    /** What waits in records that do not open now is not uploaded either. */
    private fun endLocked() = lockedFiles().forEach { if (it.name.endsWith(ASKED) || !it.mark(ENDED)) it.delete() }

    /** Queues every document; those that are in Drive already are only checked. */
    internal fun uploadAll() = later {
        val all = docs.listFiles { f -> f.isFile && f.name.endsWith(".pdf") }.orEmpty().associate { it.name to it.lastModified() }
        change { m -> m + all.mapValues { (name, modified) -> queued(m[name], modified) } }
    }

    /**
     * Starts the Google sign-in, with the user's [own] OAuth client (id and
     * secret) when they entered one. [openUrl] shows the consent page in a
     * browser and says whether it could.
     */
    internal fun connect(own: Pair<String, String>? = null, openUrl: suspend (String) -> Boolean) {
        if (signingIn.value || signingOut.value || connected.value) return
        val a = Attempt()
        synchronized(signIn) {
            attempt = a
            signingIn.value = true
        }
        lastError.value = null
        scope.launch {
            var mine = false
            // A sign-in that is not used is only forgotten. Ending it at Google would also end
            // the access of the user's other devices.
            try {
                val store = own?.let { (id, secret) -> auth.ownClient(id, secret) }
                if (!wanted(a) { store?.invoke() }) return@launch
                val p = auth.begin()
                a.pending = p
                if (!wanted(a)) return@launch
                if (!openUrl(p.url)) cancelSignIn()
                val t = p.finish()
                val account = p.whenOnline { api.account(t) }
                // From here on "Cancel" comes too late.
                mine = take(a)
                if (mine) {
                    withContext(serial) {
                        readRecords()
                        auth.accept(t) { adopt(account) }
                        signInLost = false
                        connected.value = true
                    }
                    wake.trySend(Unit)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One that was cancelled has no error to report.
                mine = mine || take(a)
                if (mine) lastError.value = describe(e, "Google sign-in failed")
            } finally {
                a.pending?.cancel()
                if (mine) signingIn.value = false
            }
        }
    }

    /** Records, the folder and open uploads belong to one Google account; [account] is the one from now on. On [serial]. */
    private fun adopt(account: String) {
        if (account.isNotEmpty() && account == prefs.getString("account", null)) return
        if (unread) unread = !stateFile.delete() && stateFile.exists()
        // What waits after a lost sign-in was meant for the other account. Otherwise the
        // user asked for it while none was connected, so it goes to this one.
        val lost = signInLost
        change { m -> if (lost) emptyMap() else asked(m) }
        lockedFiles().forEach { if (lost || it.name.endsWith(ENDED) || !it.mark(ASKED)) it.delete() }
        prefs.edit().remove("folder_id").putString("account", account).apply()
    }

    /** Whether the user still waits for this sign-in; if so, [then] runs before anyone can cancel it. */
    private fun wanted(a: Attempt, then: () -> Unit = {}): Boolean = synchronized(signIn) {
        (attempt === a).also { if (it) then() }
    }

    /** True for the one who ends this sign-in: its own result or "Cancel", whichever comes first. */
    private fun take(a: Attempt): Boolean = synchronized(signIn) {
        (attempt === a).also { if (it) attempt = null }
    }

    internal fun cancelSignIn() {
        val a = synchronized(signIn) {
            attempt?.also {
                attempt = null
                signingIn.value = false
            }
        }
        a?.pending?.cancel()
    }

    internal fun disconnect() {
        if (signingOut.value) return
        signingOut.value = true
        lastError.value = null
        scope.launch {
            try {
                // First here, whatever the network does; then at Google. An upload that
                // notices finds [connected] false and does not call it a lost sign-in.
                connected.value = false
                val refresh = auth.forget()
                withContext(serial) {
                    stop(running?.first)
                    signInLost = false
                    lastError.value = null
                    // Uploaded files stay in Drive; local records of them stay too, also when
                    // they were about to be checked, so connecting the same account again
                    // does not upload twice.
                    change(::inDrive)
                    endLocked()
                }
                if (refresh == null || !auth.revoke(refresh)) {
                    lastError.value = "Disconnected on this phone, but Google could not be told. " +
                        "Remove AquaScan at myaccount.google.com/permissions too."
                }
            } finally {
                signingOut.value = false
            }
        }
    }

    private fun inDrive(m: Map<String, Entry>): Map<String, Entry> =
        m.filterValues { it.state == UploadState.Uploaded || it.driveId != null }.mapValues { (_, e) -> uploaded(e) }

    private fun uploaded(e: Entry) = e.copy(state = UploadState.Uploaded, session = null, error = null, retryAt = 0, attempts = 0)

    /** With a new id, so that nothing under way can take it up again. */
    private fun cancelled(e: Entry) =
        if (e.state == UploadState.Uploaded || e.driveId != null) uploaded(e)
        else e.copy(id = UUID.randomUUID().toString(), state = UploadState.Failed, error = null, retryAt = 0, attempts = 0, cancelled = true)

    /** What the user picked and is not in Drive yet, without anything that belongs to an account. */
    private fun asked(m: Map<String, Entry>): Map<String, Entry> =
        m.filterValues { !it.auto && !it.cancelled && it.state != UploadState.Uploaded }.mapValues { (_, e) ->
            e.copy(state = UploadState.Queued, session = null, driveId = null, error = null, retryAt = 0, attempts = 0, confirmed = 0)
        }

    // The worker ----------------------------------------------------------------

    private suspend fun work() {
        while (true) {
            learnAccount()
            val now = System.currentTimeMillis()
            val waiting = withContext(serial) { entries.value.values.toList() }
                .filter { it.state == UploadState.Queued || (it.state == UploadState.Failed && it.retryAt > 0) }
                .takeIf { auth.signedIn }.orEmpty()
            val next = waiting.filter { it.retryAt <= now }.minByOrNull { it.retryAt }
            if (next == null) {
                val pause = waiting.minOfOrNull { it.retryAt }?.let { (it - now).coerceAtLeast(1) }
                if (pause == null) wake.receive() else withTimeoutOrNull(pause) { wake.receive() }
                continue
            }
            val job = withContext(serial) {
                // Gone, disconnected or already checked meanwhile?
                if (!connected.value || entry(next.id)?.state != next.state) null
                else scope.launch(start = CoroutineStart.LAZY) { uploadOne(next.id) }.also { running = next.id to it }
            } ?: continue
            job.join()
            withContext(serial) { running = null }
        }
    }

    /** Google took the sign-in back, unless the user did it ("Disconnect" clears [connected] first). */
    private fun signInEnded() {
        if (!auth.signedIn && connected.compareAndSet(expect = true, update = false)) {
            signInLost = true
            lastError.value = SIGN_IN_LOST
        }
    }

    /** Versions before this one did not write down whose sign-in it is. */
    private suspend fun learnAccount() {
        if (!connected.value || prefs.contains("account")) return
        try {
            val account = api.account()
            withContext(serial) {
                if (connected.value && !prefs.contains("account")) prefs.edit().putString("account", account).apply()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SignInNeededException) {
            signInEnded()
        } catch (_: Exception) {
            // Next time.
        }
    }

    private fun entry(id: String): Entry? = entries.value.values.firstOrNull { it.id == id }
    private fun nameOf(id: String): String? = entries.value.entries.firstOrNull { it.value.id == id }?.key

    private suspend fun uploadOne(id: String) {
        try {
            set(id) { it.copy(state = UploadState.Uploading, error = null) } ?: return
            val file = File(docs, nameOf(id) ?: return)
            if (!file.isFile) return missing(id)
            vault.open(file).use { send(id, it) }
        } catch (e: CancellationException) {
            throw e  // whoever stopped it has dealt with the record
        } catch (e: SignInNeededException) {
            // Paused until the user connects again (no retry loop on a dead sign-in).
            signInEnded()
            set(id) { it.copy(state = UploadState.Queued, error = null, retryAt = 0) }
        } catch (e: Exception) {
            failed(id, e)
        }
    }

    /** The file was deleted or renamed; [forget] or [renamed] is on its way. */
    private suspend fun missing(id: String) = withContext(serial) {
        val again = missed.add(id)
        if (!again) missed -= id
        change { m ->
            if (again) m.mapValues { (_, e) -> if (e.id == id) e.copy(state = UploadState.Queued, retryAt = System.currentTimeMillis() + 1_000) else e }
            else m.filterValues { it.id != id }
        }
    }

    private suspend fun failed(id: String, e: Exception) {
        set(id) {
            // Without a network (counted below zero), go on for as long as it takes;
            // otherwise stop after 10 tries.
            val n = if (e is NetworkException) minOf(it.attempts, 0) - 1 else maxOf(it.attempts, 0) + 1
            it.copy(
                state = UploadState.Failed, error = describe(e, "This document cannot be read"), attempts = n,
                retryAt = if (n >= 10) 0 else System.currentTimeMillis() + backoff(kotlin.math.abs(n)),
                // If the user asks again after that, it starts over.
                session = if (n >= 10) null else it.session,
            )
        }
    }

    private suspend fun send(id: String, doc: DocumentSource) {
        val size = doc.size
        var e = entry(id) ?: return
        val md5 = if (e.md5.isNotEmpty() && e.size == size) e.md5 else md5Of(SourceInputStream(doc))
        if (e.md5 != md5 || e.size != size) {
            e = set(id) { it.copy(size = size, md5 = md5, session = null, driveId = null, confirmed = 0) } ?: return
        }
        // Already in Drive with this content? Then there is nothing to do.
        e.driveId?.let { driveId ->
            if (api.stillThere(driveId, md5)) {
                set(id) { it.copy(state = UploadState.Uploaded, session = null, error = null, attempts = 0, retryAt = 0) }
                return
            }
            set(id) { it.copy(driveId = null) } ?: return
        }
        var url = e.session?.takeIf { api.trusted(it) }
        var step: DriveApi.Progress = if (url == null) DriveApi.Progress.Expired else api.query(url, size)
        if (step == DriveApi.Progress.Expired) {
            url = openSession(nameOf(id) ?: return, size)
            set(id) { it.copy(session = url) } ?: return
            step = DriveApi.Progress.Partial(0)
        }
        var sent = -1L
        var stuck = 0
        while (true) {
            when (val p = step) {
                is DriveApi.Progress.Done -> return finished(id, md5, p.file)
                DriveApi.Progress.Expired -> {
                    set(id) { it.copy(session = null) }
                    throw TransientException("Google Drive ended the upload")
                }
                is DriveApi.Progress.Partial -> {
                    if (p.received > size) throw TransientException("Google Drive's answer was not valid")
                    stuck = if (p.received > sent) 0 else stuck + 1
                    if (stuck > 3) throw TransientException("The upload did not get on")
                    sent = p.received
                    // Each try got further than any before it: not a row of failures.
                    set(id) { if (sent > it.confirmed) it.copy(attempts = 0, confirmed = sent) else it } ?: return
                    step = if (sent == size) api.query(url!!, size) else api.sendChunk(url!!, doc, sent)
                }
            }
        }
    }

    /** A new resumable session in My Drive/AquaScan (folder made or found again if needed). */
    private suspend fun openSession(name: String, size: Long): String {
        suspend fun open(cached: String?): String {
            val folder = api.folder(cached)
            prefs.edit().putString("folder_id", folder).apply()
            return api.startUpload(name, folder, size)
        }
        return try {
            open(prefs.getString("folder_id", null))
        } catch (_: FolderGoneException) {
            open(null)
        }
    }

    /** Done only when Drive holds exactly our bytes. */
    private suspend fun finished(id: String, md5: String, f: DriveApi.Uploaded) {
        if (f.id.isNotEmpty() && f.md5.equals(md5, ignoreCase = true)) {
            set(id) { it.copy(state = UploadState.Uploaded, driveId = f.id, session = null, error = null, attempts = 0, retryAt = 0, confirmed = 0) }
        } else {
            // Corrupted on the way: upload again from scratch.
            set(id) { it.copy(session = null) }
            throw TransientException("The copy in Google Drive was not complete")
        }
    }

    // Records -------------------------------------------------------------------

    private fun later(block: () -> Unit) {
        scope.launch(serial) {
            readRecords()
            block()
            wake.trySend(Unit)
        }
    }

    /** Reads the stored records as soon as they open. On [serial]. */
    private fun readRecords() {
        if (unread) {
            // Their key can be gone for a moment or, on some phones, for good. New records must not
            // wait for that, so the old ones are put aside.
            val stored = load(stateFile)
                ?: if (stateFile.renameTo(File(stateFile.path + LOCKED + System.currentTimeMillis()))) emptyMap() else return
            unread = false
            val new = entries.value
            entries.value = stored + new
            if (new.isNotEmpty()) save(entries.value)
        }
        for (file in lockedFiles()) {
            val old = load(file) ?: continue
            // What the user did since then counts for these too.
            val back = when {
                file.name.endsWith(ENDED) -> inDrive(old)
                file.name.endsWith(ASKED) -> asked(old)
                else -> old
            }.filterValues { autoUpload.value || !it.auto || it.state == UploadState.Uploaded }
            change { m -> back.filter { (name, e) -> name !in m && sameSave(File(docs, name).lastModified(), e.modified) } + m }
            if (saveFailures == 0) file.delete()
        }
    }

    /** Records that did not open when they were needed, the newest first. Their names say what happened since. */
    private fun lockedFiles(): List<File> =
        stateFile.parentFile?.listFiles { f -> f.name.startsWith(stateFile.name + LOCKED) }.orEmpty().sortedByDescending { it.name }

    private fun File.mark(what: String): Boolean = name.endsWith(what) || renameTo(File(path + what))

    /**
     * Stops the running upload if it is this one, without waiting for it to
     * end: from now on it cannot change a record or send anything. On [serial].
     */
    private fun stop(id: String?) {
        val (current, job) = running ?: return
        if (current == id) job.cancel()
    }

    /** Changes the entry with this [id]; null when it is gone. */
    private suspend fun set(id: String, change: (Entry) -> Entry): Entry? = withContext(serial) {
        currentCoroutineContext().ensureActive()
        var result: Entry? = null
        change { m -> m.mapValues { (_, e) -> if (e.id == id) change(e).also { result = it } else e } }
        result
    }

    /** On [serial]. */
    private fun change(f: (Map<String, Entry>) -> Map<String, Entry>) {
        val next = f(entries.value)
        if (next == entries.value) return
        entries.value = next
        if (!unread) save(next)
    }

    /** The records in [file], or null when they cannot be opened right now. */
    private fun load(file: File): Map<String, Entry>? {
        if (!file.exists()) return emptyMap()
        val text = try {
            vault.read(file).toString(Charsets.UTF_8)
        } catch (_: DamagedFileException) {
            return emptyMap()
        } catch (_: IOException) {
            return null
        }
        return runCatching { parse(JSONObject(text)) }.getOrDefault(emptyMap())
    }

    private fun parse(j: JSONObject): Map<String, Entry> =
        j.keys().asSequence().associateWith { k ->
            val o = j.getJSONObject(k)
            fun text(name: String) = o.optString(name).ifEmpty { null }
            val state = UploadState.valueOf(o.optString("state", "Queued"))
            val e = Entry(
                id = text("id") ?: UUID.randomUUID().toString(),
                state = state,
                modified = if (o.has("modified")) o.optLong("modified") else File(docs, k).lastModified(),
                auto = o.optBoolean("auto"),
                size = o.optLong("size"),
                md5 = o.optString("md5"),
                session = text("session"),
                driveId = text("driveId"),
                error = text("error"),
                retryAt = o.optLong("retryAt"),
                attempts = o.optInt("attempts"),
                confirmed = o.optLong("confirmed"),
                cancelled = o.optBoolean("cancelled"),
            )
            when (state) {
                UploadState.Uploaded, UploadState.Queued -> e
                // Interrupted by the app closing: goes on where it was.
                UploadState.Uploading -> e.copy(state = UploadState.Queued, retryAt = 0)
                // A new start is a new chance.
                UploadState.Failed -> if (e.cancelled) e else e.copy(attempts = 0, retryAt = 1)
            }
        }

    /**
     * Encrypted like the documents: the records hold their names and the
     * addresses of open uploads. When it cannot be written (a full disk, busy
     * secure storage), it is tried again later.
     */
    private fun save(m: Map<String, Entry>) {
        val j = JSONObject()
        m.forEach { (k, e) ->
            j.put(
                k,
                JSONObject().put("id", e.id).put("state", e.state.name).put("modified", e.modified).put("auto", e.auto)
                    .put("size", e.size).put("md5", e.md5).put("session", e.session ?: "").put("driveId", e.driveId ?: "")
                    .put("error", e.error ?: "").put("retryAt", e.retryAt).put("attempts", e.attempts)
                    .put("confirmed", e.confirmed).put("cancelled", e.cancelled),
            )
        }
        val saved = runCatching {
            stateFile.parentFile?.mkdirs()
            val tmp = vault.seal { j.toString().byteInputStream() }
            tmp.renameTo(stateFile).also { if (!it) tmp.delete() }
        }.getOrDefault(false)
        if (saved) {
            saveFailures = 0
            return
        }
        val n = ++saveFailures
        scope.launch {
            delay(backoff(n))
            withContext(serial) { if (n == saveFailures) save(entries.value) }
        }
    }
}

private const val LOCKED = ".locked-"

/** Put aside before "Disconnect". */
private const val ENDED = "-ended"

/** Put aside while no account was connected, before another one was. */
private const val ASKED = "-asked"

/** Android 13 and older give the time of a file in whole seconds, newer ones do not: an update must not change what matches. */
private fun sameSave(a: Long, b: Long) = a / 1000 == b / 1000

private const val SIGN_IN_LOST = "Google Drive access has ended. Connect again to go on."

/** What to tell the user. Other exceptions can hold file names, so their text is not used. */
private fun describe(e: Exception, otherwise: String): String = (e as? DriveException)?.message ?: otherwise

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
