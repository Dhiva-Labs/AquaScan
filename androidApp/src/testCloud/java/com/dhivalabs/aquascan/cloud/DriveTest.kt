// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.cloud

import com.dhivalabs.aquascan.BuildConfig
import com.dhivalabs.aquascan.core.vault.KeySource
import com.dhivalabs.aquascan.core.vault.LibraryKey
import com.dhivalabs.aquascan.core.vault.Vault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Drive code against a local stand-in for Google. */
class DriveTest {
    private val dir = File.createTempFile("drive", "").apply { delete(); mkdirs() }
    private val docs = File(dir, "documents").apply { mkdirs() }
    private val records = File(dir, "cloud/uploads.json")
    private val prefs = FakePreferences()
    private val google = FakeGoogle()
    private val scopes = mutableListOf<CoroutineScope>()
    private val key = LibraryKey(ByteArray(8) { 1 }, ByteArray(32) { 2 })
    private val otherKey = LibraryKey(ByteArray(8) { 3 }, ByteArray(32) { 4 })

    /** What the phone's secure storage still has; new files use the last one. */
    @Volatile private var keys = listOf(key)
    @Volatile private var storageWorks = true
    @Volatile private var sealerWorks = true
    @Volatile private var sealerSeals = true
    @Volatile private var sealerTakes = 0L

    /** The attempt numbers a pause was asked for. */
    private val pauses = CopyOnWriteArrayList<Int>()
    @Volatile private var pause = 50L
    private val vault = Vault(
        object : KeySource {
            override fun current() = keys.last()
            override fun find(id: ByteArray) = keys.firstOrNull { it.id.contentEquals(id) }.takeIf { storageWorks }
        },
        File(dir, "scratch"),
    )
    private val sealer = object : TextSealer {
        override fun seal(key: String, plain: String): String {
            Thread.sleep(sealerTakes)
            return if (!sealerSeals) throw TransientException("busy") else "$key:" + plain.reversed()
        }
        override fun open(key: String, sealed: String) =
            if (!sealerWorks) throw TransientException("busy") else sealed.takeIf { it.startsWith("$key:") }?.removePrefix("$key:")?.reversed()
    }

    @AfterTest
    fun clean() {
        scopes.forEach { it.cancel() }
        google.close()
        dir.deleteRecursively()
    }

    /** The app starts (again). */
    private fun start(): DriveSync {
        scopes.forEach { it.cancel() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val auth = DriveAuth(prefs, OAuthClient("built-in", "public"), sealer, google.google)
        return DriveSync(prefs, docs, records, vault, auth, DriveApi(auth, google.google), { pauses += it; pause }, scope)
    }

    private var clock = 1_700_000_000_000

    private fun document(name: String, content: ByteArray): File {
        val f = File(docs, name)
        assertTrue(vault.seal { content.inputStream() }.renameTo(f))
        clock += 60_000
        f.setLastModified(clock)
        return f
    }

    private fun bytes(size: Int, seed: Int = size) = Random(seed).nextBytes(size)

    private fun until(what: String, seconds: Int = 10, condition: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!condition()) {
            if (System.nanoTime() > end) throw AssertionError("waited in vain: $what; requests: ${google.requests.takeLast(12)}")
            Thread.sleep(5)
        }
    }

    private fun never(what: String, condition: () -> Boolean) {
        repeat(40) {
            assertFalse(condition(), what)
            Thread.sleep(10)
        }
    }

    private fun DriveSync.state(f: File) = states.value[f.name]

    private fun parameter(url: String, name: String) =
        URLDecoder.decode(url.substringAfter("$name=").substringBefore('&'), "UTF-8")!!

    private fun browse(url: String): Int = (URL(url).openConnection() as HttpURLConnection).responseCode

    /** The user signs in; the browser comes back with a code. */
    private fun DriveSync.signIn(before: (redirect: String, state: String) -> Unit = { _, _ -> }) {
        connect { url ->
            thread {
                val redirect = parameter(url, "redirect_uri")
                val state = parameter(url, "state")
                before(redirect, state)
                browse("$redirect/?state=$state&code=the-code")
            }
            true
        }
        until("sign-in: ${lastError.value}", 20) { !signingIn.value }
    }

    private fun DriveSync.signOut() {
        disconnect()
        until("disconnected") { !signingOut.value }
    }

    /** Holds every request that [which] picks until the returned function is called. */
    private fun hold(which: (Request) -> Boolean): () -> Unit {
        val gate = CountDownLatch(1)
        held = 0
        google.before = { if (which(it)) { held++; gate.await(30, TimeUnit.SECONDS) } }
        return { google.before = {}; gate.countDown() }
    }
    @Volatile private var held = 0

    // Accounts ---------------------------------------------------------------------

    @Test
    fun whatWaitsCanStayOnThePhone() {
        var sync = start()
        val sent = document("Sent.pdf", bytes(500))
        val mistake = document("Mistake.pdf", bytes(600))
        sync.signIn()
        sync.upload(sent)
        until("upload") { sync.state(sent) == UploadState.Uploaded }
        until("written") { stored(sent.name).getString("state") == "Uploaded" }
        google.intercept = { r -> if (r.path == "/token") Reply(400, """{"error":"invalid_grant"}""") else if (r.path.startsWith("/drive")) Reply(401) else null }
        sync = start()
        sync.upload(sent)
        until("lost sign-in") { !sync.connected.value }
        google.intercept = { null }

        // One taken back by itself, and then all that is left.
        val private = document("Private.pdf", bytes(700))
        sync.documentSaved(private)
        sync.upload(mistake)
        until("waiting") { sync.state(private) == UploadState.Queued && sync.state(mistake) == UploadState.Queued }
        sync.cancel(mistake)
        until("cancelled") { sync.state(mistake) == null }
        assertEquals(UploadState.Queued, sync.state(private))
        sync.cancelWaiting()
        until("nothing waits") { sync.state(private) == null && sync.state(sent) == UploadState.Uploaded }
        until("written") { listOf(private, mistake).all { stored(it.name).getBoolean("cancelled") } }
        sync = start()
        sync.signIn()
        sync.resumed()
        never("uploaded after all") { google.namesOf("alice") != listOf("Sent.pdf") }
        // Until the user asks for it again.
        sync.upload(mistake)
        until("upload") { sync.state(mistake) == UploadState.Uploaded }
        assertEquals(listOf("Mistake.pdf", "Sent.pdf"), google.namesOf("alice").sorted())
    }

    @Test
    fun whatWaitsCanStayOnThePhoneWhileTheSignInIsStored() {
        val sync = start()
        sync.signIn()
        google.intercept = { r -> if (r.path == "/token") Reply(400, """{"error":"invalid_grant"}""") else if (r.path.startsWith("/drive") || r.path.startsWith("/upload")) Reply(401) else null }
        val f = document("A.pdf", bytes(500))
        sync.documentSaved(f)
        until("lost sign-in") { !sync.connected.value && sync.state(f) == UploadState.Queued }
        google.intercept = { null }
        sealerTakes = 400
        val asked = google.requests.count { it.path == "/drive/v3/about" }
        sync.connect { url -> thread { browse(parameter(url, "redirect_uri") + "/?state=" + parameter(url, "state") + "&code=c") }; true }
        until("sign-in") { google.requests.count { it.path == "/drive/v3/about" } > asked }
        sync.cancelWaiting()
        until("connected") { sync.connected.value && !sync.signingIn.value }
        never("uploaded") { google.files.isNotEmpty() }
        until("nothing waits") { sync.state(f) == null }
    }

    @Test
    fun whatWasCancelledStaysCancelledInRecordsThatOpenAgain() {
        val f = document("Private.pdf", bytes(500))
        val sync = startWithALockedRecord(f)
        sync.upload(f)
        until("asked") { sync.state(f) != null }
        sync.cancel(f)
        until("cancelled") { sync.state(f) == null }
        sync.unlock()
        never("uploaded") { google.files.isNotEmpty() || sync.state(f) != null }
    }

    @Test
    fun allThatWaitsStaysOnThePhoneInRecordsThatOpenAgainToo() {
        val f = document("Private.pdf", bytes(500))
        val sync = startWithALockedRecord(f)
        sync.cancelWaiting()
        // Otherwise the record can open before that, and shows for a moment.
        until("marked") { records.parentFile.list()!!.any { it.endsWith("-ended") } }
        sync.unlock()
        never("uploaded") { google.files.isNotEmpty() || sync.state(f) != null }
    }

    @Test
    fun askingAgainAfterACancelSendsNoSecondCopy() {
        val sync = start()
        sync.signIn()
        pause = 60_000
        val lost = AtomicBoolean()
        google.loseAnswer = { r -> r.method == "PUT" && lost.compareAndSet(false, true) }
        val f = document("A.pdf", bytes(5000))
        sync.upload(f)
        until("failure") { sync.state(f) == UploadState.Failed }
        sync.cancel(f)
        until("cancelled") { sync.state(f) == null }
        assertEquals(listOf("A.pdf"), google.namesOf("alice"))
        sync.upload(f)
        until("upload") { sync.state(f) == UploadState.Uploaded }
        assertEquals(listOf("A.pdf"), google.namesOf("alice"))
    }

    @Test
    fun aRunningUploadCanBeCancelled() {
        val sync = start()
        sync.signIn()
        val f = document("A.pdf", bytes(500))
        val go = hold { it.path.startsWith("/upload") }
        sync.upload(f)
        until("a request") { held > 0 }
        sync.cancel(f)
        until("cancelled") { sync.state(f) == null }
        go()
        never("back again") { sync.state(f) != null }
        // One that is in Drive already is only not checked again.
        val g = document("B.pdf", bytes(600))
        sync.upload(g)
        until("upload") { sync.state(g) == UploadState.Uploaded }
        val on = hold { it.path.startsWith("/drive") }
        sync.upload(g)
        until("a request") { held > 0 }
        sync.cancel(g)
        until("still known") { sync.state(g) == UploadState.Uploaded }
        on()
        never("lost") { sync.state(g) != UploadState.Uploaded }
        assertEquals(1, google.namesOf("alice").count { it == "B.pdf" })
    }

    @Test
    fun whatWasAskedForBeforeConnectingIsSent() {
        val sync = start()
        val f = document("A.pdf", bytes(500))
        sync.upload(f)
        until("waiting") { sync.state(f) == UploadState.Queued }
        sync.signIn()
        until("upload") { sync.state(f) == UploadState.Uploaded }

        // Asked for again while no account is connected: whoever connects next gets it.
        sync.signOut()
        assertEquals(UploadState.Uploaded, sync.state(f))
        sync.upload(f)
        until("waiting") { sync.state(f) == UploadState.Queued }
        google.account = "bob"
        sync.signIn()
        until("upload to the new account") { google.namesOf("bob") == listOf("A.pdf") && sync.state(f) == UploadState.Uploaded }
    }

    @Test
    fun whatWaitedForOneAccountDoesNotGoToAnother() {
        val sync = start()
        sync.signIn()
        google.intercept = { r -> if (r.path == "/token") Reply(400, """{"error":"invalid_grant"}""") else if (r.path.startsWith("/drive")) Reply(401) else null }
        val f = document("A.pdf", bytes(500))
        val g = document("B.pdf", bytes(500))
        sync.documentSaved(f)
        until("signed out") { !sync.connected.value }
        sync.upload(g)
        until("waiting") { sync.state(f) == UploadState.Queued && sync.state(g) == UploadState.Queued }
        google.intercept = { null }
        google.account = "bob"
        sync.signIn()
        assertTrue(sync.connected.value)
        never("sent to another account") { google.files.isNotEmpty() }
        assertTrue(sync.states.value.isEmpty())
    }

    @Test
    fun anAccountFromAnOlderVersionIsLearned() {
        start().signIn()
        prefs.map.remove("account")
        val sync = start()
        until("the account") { prefs.getString("account", null) == "id-alice" }
        // The sign-in ends, and scans wait for the same account to come back.
        google.intercept = { r -> if (r.path == "/token") Reply(400, """{"error":"invalid_grant"}""") else if (r.path.startsWith("/drive")) Reply(401) else null }
        val f = document("A.pdf", bytes(500))
        sync.documentSaved(f)
        until("signed out") { !sync.connected.value }
        google.intercept = { null }
        sync.signIn()
        until("upload") { sync.state(f) == UploadState.Uploaded }

        // One that had ended already is noticed, too.
        google.intercept = { r -> if (r.path == "/token") Reply(400, """{"error":"invalid_grant"}""") else if (r.path.startsWith("/drive")) Reply(401) else null }
        prefs.map.remove("account")
        val again = start()
        until("signed out") { !again.connected.value }
        assertEquals("Google Drive access has ended. Connect again to go on.", again.lastError.value)
    }

    @Test
    fun anOldUploadCannotUseTheNextSignIn() {
        val sync = start()
        sync.signIn()
        val release = hold { r -> r.method == "POST" && r.path == "/upload/drive/v3/files" }
        google.intercept = { r -> if ("access-alice" in r.headers["authorization"].orEmpty() && r.path.startsWith("/upload")) Reply(401) else null }
        sync.documentSaved(document("Alice only.pdf", bytes(500)))
        until("the upload starts") { held > 0 }
        sync.signOut()
        google.account = "bob"
        sync.signIn()
        release()
        never("sent with the next sign-in") {
            google.requests.any { it.path.startsWith("/upload") && "bob" in it.headers["authorization"].orEmpty() }
        }
        val b = document("Bob.pdf", bytes(500))
        sync.documentSaved(b)
        until("the next upload") { sync.state(b) == UploadState.Uploaded }
        assertEquals(listOf("Bob.pdf"), google.namesOf("bob"))
    }

    @Test
    fun aSignInThatCannotBeStoredChangesNothing() {
        val sync = start()
        sync.signIn()
        val f = document("A.pdf", bytes(500))
        sync.documentSaved(f)
        until("upload") { sync.state(f) == UploadState.Uploaded }
        sync.signOut()
        google.requests.clear()
        google.account = "bob"
        sealerSeals = false
        sync.signIn()
        assertFalse(sync.connected.value)
        assertEquals("busy", sync.lastError.value)
        assertEquals(UploadState.Uploaded, sync.state(f))
        assertEquals("id-alice", prefs.getString("account", null))
        // Neither does an OAuth client whose secret cannot be stored.
        var opened = false
        sync.connect("mine" to "secret") { opened = true; true }
        until("the end") { !sync.signingIn.value }
        assertFalse(opened)
        assertEquals("busy", sync.lastError.value)
        assertEquals("built-in", sync.auth.clientId)
        sealerSeals = true
        sync.connect("mine" to "secret") { url -> assertEquals("mine", parameter(url, "client_id")); false }
        until("the end") { !sync.signingIn.value }
    }

    /** Disconnect also counts for records that did not open then. */
    @Test
    fun lockedRecordsDoNotGoToTheNextAccount() {
        var sync = start()
        sync.signIn()
        google.intercept = { r -> if (r.path.startsWith("/upload")) throw IOException("no network") else null }
        val f = document("Alice only.pdf", bytes(500))
        sync.upload(f)
        until("it waits") { sync.state(f) == UploadState.Failed && runCatching { stored(f.name).getString("state") }.getOrNull() == "Failed" }
        val lost = keys
        keys = listOf(otherKey)
        sync = start()
        sync.signOut()
        keys = lost + keys
        google.intercept = { null }
        google.account = "bob"
        sync.signIn()
        never("sent") { google.files.isNotEmpty() || sync.states.value.isNotEmpty() }
    }

    /** A new scan waits for the network, and at the next start its record does not open. */
    private fun startWithALockedRecord(f: File): DriveSync {
        start().run {
            signIn()
            google.intercept = { r -> if (r.path.startsWith("/upload")) throw IOException("no network") else null }
            documentSaved(f)
            until("it waits") { state(f) == UploadState.Failed && error(f.name) != null && error(f.name) != "" }
        }
        keys = listOf(otherKey)
        return start()
    }

    /** The records open again. */
    private fun DriveSync.unlock() {
        google.intercept = { null }
        keys = listOf(key, otherKey)
        resumed()
    }

    @Test
    fun switchingAutoUploadOffCountsForLockedRecords() {
        val sync = startWithALockedRecord(document("Bank.pdf", bytes(500)))
        sync.setAutoUpload(false)
        never("a record") { sync.states.value.isNotEmpty() }
        sync.unlock()
        never("sent") { google.files.isNotEmpty() || sync.states.value.isNotEmpty() }
    }

    @Test
    fun disconnectCountsForLockedRecords() {
        val sync = startWithALockedRecord(document("Bank.pdf", bytes(500)))
        sync.signOut()
        google.intercept = { null }
        sync.signIn()
        sync.unlock()
        never("sent") { google.files.isNotEmpty() || sync.states.value.isNotEmpty() }
    }

    @Test
    fun aLockedRecordIsUsedOnceItOpens() {
        val f = document("Bank.pdf", bytes(500))
        val sync = startWithALockedRecord(f)
        never("a record") { sync.states.value.isNotEmpty() }
        sync.unlock()
        until("upload") { sync.state(f) == UploadState.Uploaded }
        assertEquals(listOf("uploads.json"), records.parentFile.list()!!.toList())
    }

    /** Also when it takes until after the sign-in to open what the user asked for before, and for another account. */
    @Test
    fun whatWasAskedForBeforeConnectingSurvivesALock() {
        for (account in listOf("alice", "bob")) for (opensLate in listOf(false, true)) {
            val f = document("For $account, late $opensLate.pdf", bytes(500))
            start().upload(f)
            until("it waits") { runCatching { stored(f.name).getString("state") }.getOrNull() == "Queued" }
            keys = listOf(otherKey)
            val sync = start()
            never("a record") { sync.state(f) != null }
            if (!opensLate) sync.unlock()
            google.account = account
            sync.signIn()
            if (opensLate) sync.unlock()
            until("upload to $account") { sync.state(f) == UploadState.Uploaded }
            assertTrue(f.name in google.namesOf(account))
            sync.signOut()
            keys = listOf(key)
            records.parentFile.deleteRecursively()
        }
    }

    // Races ------------------------------------------------------------------------

    @Test
    fun nothingWaitsForARequestThatHangs() {
        val sync = start()
        sync.signIn()
        val b = document("B.pdf", bytes(300))
        sync.documentSaved(b)
        until("B") { sync.state(b) == UploadState.Uploaded }
        val release = hold { r -> r.path == "/upload/drive/v3/files" }
        val a = document("A.pdf", bytes(500))
        val waiting = document("C.pdf", bytes(500))
        sync.documentSaved(a)
        sync.documentSaved(waiting)
        until("the upload starts") { held > 0 }

        // The switch counts at once, also when the app is closed right after it.
        sync.setAutoUpload(false)
        until("nothing waits", 2) { sync.states.value.keys == setOf("B.pdf") }
        until("the end of the upload was not waited for", 2) { stored() == setOf("B.pdf") }

        // Another document goes on, although Google still has not answered the first request.
        google.before = {}
        sync.upload(waiting)
        until("the next upload", 5) { sync.state(waiting) == UploadState.Uploaded }

        // The same for Disconnect.
        val releaseAgain = hold { r -> r.path == "/upload/drive/v3/files" }
        sync.upload(a)
        until("the upload starts") { held > 0 }
        sync.disconnect()
        until("Google is told", 2) { !sync.signingOut.value && google.requests.any { it.path == "/revoke" } }
        assertNull(sync.lastError.value)
        release()
        releaseAgain()
        never("the stopped upload went on") { "A.pdf" in google.namesOf("alice") }
    }

    /** The documents with a record on disk. */
    private fun stored(): Set<String> = JSONObject(String(vault.read(records))).keys().asSequence().toSet()

    private fun stored(name: String): JSONObject = JSONObject(String(vault.read(records))).getJSONObject(name)

    @Test
    fun disconnectingWhileCopiesAreCheckedKeepsTheirRecords() {
        val sync = start()
        sync.signIn()
        val all = (1..3).map { document("$it.pdf", bytes(100 + it)) }
        all.forEach(sync::documentSaved)
        until("uploads") { all.all { sync.state(it) == UploadState.Uploaded } }
        google.intercept = { throw IOException("down") }
        sync.uploadAll()
        until("the check") { all.any { sync.state(it) != UploadState.Uploaded } }
        sync.signOut()
        assertTrue(all.all { sync.state(it) == UploadState.Uploaded })
        google.intercept = { null }
        sync.signIn()
        google.requests.clear()
        sync.uploadAll()
        until("all checked") { google.requests.count { it.path.startsWith("/drive/v3/files/f") } == 3 && all.all { sync.state(it) == UploadState.Uploaded } }
        assertEquals(3, google.files.size)
    }

    @Test
    fun disconnectingInTheMiddleOfAnUploadIsNotALostSignIn() {
        val sync = start()
        sync.signIn()
        var once = true
        google.intercept = { r ->
            // Between two calls of the same upload.
            if (once && r.method == "GET" && r.path == "/drive/v3/files") {
                once = false
                sync.disconnect()
                until("the sign-in is gone") { !prefs.contains("refresh_token") }
                Thread.sleep(30)
            }
            null
        }
        sync.documentSaved(document("A.pdf", bytes(1000)))
        until("disconnected") { !once && !sync.signingOut.value }
        assertNull(sync.lastError.value)
        // What is scanned now stays here, also after connecting again.
        val b = document("B.pdf", bytes(2000))
        sync.documentSaved(b)
        never("queued") { sync.state(b) != null }
        google.intercept = { null }
        sync.signIn()
        never("sent") { google.files.isNotEmpty() || sync.states.value.isNotEmpty() }
    }

    @Test
    fun cancelCountsUntilTheVeryEnd() {
        for (last in listOf("/token", "/drive/v3/about")) {
            val sync = start()
            google.requests.clear()
            google.intercept = { r ->
                if (r.path == last) {
                    sync.cancelSignIn()
                    assertFalse(sync.signingIn.value)
                }
                null
            }
            sync.signIn()
            never("connected") { sync.connected.value || prefs.contains("refresh_token") }
            // That would end the access of the user's other devices, too.
            assertTrue(google.requests.none { it.path == "/revoke" })
            assertNull(sync.lastError.value)
            // It can be started again right away.
            google.intercept = { null }
            sync.signIn()
            assertTrue(sync.connected.value)
            sync.disconnect()
            until("disconnected") { !sync.signingOut.value }
        }
    }

    @Test
    fun aRenameWhileAnUploadIsStoppedKeepsItsRecord() {
        val sync = start()
        sync.signIn()
        val b = document("B.pdf", bytes(3000))
        sync.documentSaved(b)
        until("B") { sync.state(b) == UploadState.Uploaded }
        var held = false
        var hold = true
        google.intercept = { r ->
            if (r.method == "POST" && r.path == "/upload/drive/v3/files") {
                held = true
                until("released", 20) { !hold }
            }
            null
        }
        val a = document("A.pdf", bytes(4000))
        sync.documentSaved(a)
        until("A started") { held }
        assertTrue(a.delete())
        sync.forget(a)
        Thread.sleep(50)
        assertTrue(b.renameTo(a))
        sync.renamed(b, a)
        Thread.sleep(50)
        hold = false
        until("the upload ended") { google.requests.isNotEmpty() && sync.state(a) == UploadState.Uploaded }
        never("the record was dropped") { sync.state(a) != UploadState.Uploaded }
    }

    @Test
    fun recordsThatDoNotOpenForAMomentAreNotReplaced() {
        start().apply {
            signIn()
            val b = document("B.pdf", bytes(3000))
            documentSaved(b)
            until("B") { state(b) == UploadState.Uploaded }
        }
        val c = document("C.pdf", bytes(100))
        storageWorks = false
        val sync = start()
        sync.documentSaved(c)
        until("C waits") { sync.state(c) == UploadState.Failed }
        storageWorks = true
        until("C") { sync.state(c) == UploadState.Uploaded }
        sync.uploadAll()
        until("all") { sync.states.value.values.all { it == UploadState.Uploaded } && sync.states.value.size == 2 }
        assertEquals(listOf("B.pdf", "C.pdf"), google.namesOf("alice"), "requests: ${google.requests}")
        until("written") { start().run { until("read") { states.value.isNotEmpty() }; states.value.size } == 2 }
    }

    @Test
    fun aRecordThatCouldNotBeWrittenDoesNotLeadToASecondCopy() {
        var sync = start()
        sync.signIn()
        google.before = { r -> if (r.method == "PUT") storageWorks = false }
        val f = document("A.pdf", bytes(3000))
        sync.documentSaved(f)
        until("upload") { sync.state(f) == UploadState.Uploaded }
        sync = start()
        google.before = {}
        storageWorks = true
        sync.uploadAll()
        until("the check") { sync.state(f) == UploadState.Uploaded }
        assertEquals(1, google.files.size, "requests: ${google.requests}")

        // The app stays open this time: it is written as soon as that works again.
        google.before = { r -> if (r.method == "PUT") storageWorks = false }
        val g = document("B.pdf", bytes(3000))
        sync.documentSaved(g)
        until("upload") { sync.state(g) == UploadState.Uploaded }
        google.before = {}
        storageWorks = true
        until("written") { runCatching { stored(g.name).getString("state") }.getOrNull() == "Uploaded" }
    }

    /** Some phones lose a key in a system update; the vault then makes a new one. */
    @Test
    fun recordsStartAnewWhenTheirKeyIsLost() {
        var sync = start()
        sync.signIn()
        val a = document("A.pdf", bytes(500))
        sync.documentSaved(a)
        until("A") { sync.state(a) == UploadState.Uploaded }
        until("written") { runCatching { stored("A.pdf").getString("state") }.getOrNull() == "Uploaded" }

        keys = listOf(otherKey)
        google.intercept = { throw IOException("no network") }
        sync = start()
        val b = document("B.pdf", bytes(600))
        sync.documentSaved(b)
        until("B waits") { sync.state(b) == UploadState.Failed && runCatching { stored("B.pdf").getString("state") }.getOrNull() == "Failed" }
        google.intercept = { null }
        sync = start()
        until("B") { sync.state(b) == UploadState.Uploaded && runCatching { stored("B.pdf").getString("state") }.getOrNull() == "Uploaded" }

        // It was only gone for a while.
        keys = listOf(key) + keys
        sync = start()
        until("both") { sync.state(a) == UploadState.Uploaded && sync.state(b) == UploadState.Uploaded }
        sync.uploadAll()
        never("sent again") { google.files.size != 2 }
        until("written") { stored() == setOf("A.pdf", "B.pdf") }
        assertEquals(listOf(records.name), records.parentFile.list()!!.toList())
    }

    @Test
    fun aBusySecureStorageDoesNotEndTheSignIn() {
        start().signIn()
        sealerWorks = false
        val sync = start()
        val f = document("A.pdf", bytes(100))
        sync.documentSaved(f)
        until("the reason") { error(f.name) == "busy" }
        assertTrue(sync.connected.value)
        sealerWorks = true
        until("upload") { sync.state(f) == UploadState.Uploaded }
    }

    // Answers that get lost --------------------------------------------------------

    @Test
    fun askingAgainAfterALostAnswerSendsNoSecondCopy() {
        val sync = start()
        sync.signIn()
        val lost = AtomicBoolean()
        // Google has the whole file, and the app does not know. "Upload" is tapped at once.
        google.loseAnswer = { r -> r.method == "PUT" && lost.compareAndSet(false, true) }
        pause = 60_000
        val f = document("Passport.pdf", bytes(5000))
        sync.documentSaved(f)
        until("it looks failed") { sync.state(f) == UploadState.Failed }
        sync.upload(f)
        until("upload") { sync.state(f) == UploadState.Uploaded }
        assertEquals(1, google.files.size)

        // The sign-in ends in the middle, and the same account comes back.
        val g = document("Visa.pdf", bytes(5000))
        lost.set(false)
        sync.documentSaved(g)
        until("it looks failed") { sync.state(g) == UploadState.Failed }
        google.intercept = { r -> if (r.path == "/token") Reply(400, """{"error":"invalid_grant"}""") else if (r.path.startsWith("/upload")) Reply(401) else null }
        sync.upload(g)
        until("the end of the sign-in") { !sync.connected.value }
        google.intercept = { null }
        sync.signIn()
        until("upload") { sync.state(g) == UploadState.Uploaded }
        assertEquals(2, google.files.size)
    }

    /** Saves, deletes, renames, uploads and restarts in any order, while requests fail and answers get lost. */
    @Test
    fun whateverHappensEveryDocumentArrivesOnce() = repeat(3) { round ->
        val random = Random(round)
        google.account = "user$round"
        var sync = start()
        sync.signIn()
        val answers = Random(round + 100)
        google.loseAnswer = { r -> r.method == "PUT" && synchronized(answers) { answers.nextInt(4) == 0 } }
        val there = mutableListOf<File>()
        var n = 0
        repeat(60) {
            when (random.nextInt(12)) {
                in 0..3 -> there += document("$round-${n++}.pdf", bytes(random.nextInt(1, 200_000), 1000 * round + n)).also(sync::documentSaved)
                4 -> there.randomOrNull(random)?.let { there -= it; it.delete(); sync.forget(it) }
                5, 6 -> there.randomOrNull(random)?.let { f ->
                    val to = File(docs, "$round-${n++}.pdf")
                    f.renameTo(to)
                    there[there.indexOf(f)] = to
                    sync.renamed(f, to)
                }
                7 -> there.randomOrNull(random)?.let(sync::upload)
                8 -> google.intercept = { synchronized(answers) { answers.nextInt(6) }.let { if (it == 0) throw IOException("down") else if (it == 1) Reply(503) else null } }
                9 -> google.intercept = { null }
                10 -> if (random.nextInt(3) == 0) { Thread.sleep(30); sync = start() } else sync.resumed()
                11 -> sync.uploadAll()
            }
            Thread.sleep(random.nextLong(12))
        }
        google.intercept = { null }
        google.loseAnswer = { false }
        sync.uploadAll()
        until("all in round $round: ${sync.states.value}", 20) { there.all { sync.state(it) == UploadState.Uploaded } }
        val sent = google.files.values.filter { it.account == google.account }.map { md5Of(it.content.inputStream()) }
        assertEquals(sent.size, sent.toSet().size, "copies in round $round")
        assertTrue(sent.containsAll(there.map { md5Of(vault.input(it)) }))
        sync.signOut()
        docs.listFiles()!!.forEach { it.delete() }
    }

    @Test
    fun aDeadConnectionDoesNotHoldUpTheUploads(): Unit = runBlocking {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { silent ->
            // Takes what fits into the buffers, and nothing more.
            val endless = object : java.io.InputStream() {
                override fun read() = 0
                override fun read(b: ByteArray, off: Int, len: Int) = len
            }
            withTimeout(15_000) {
                assertFailsWith<NetworkException> {
                    Http.request("PUT", "http://127.0.0.1:${silent.localPort}/", bodyStream = endless to (1L shl 30), timeoutMs = 1_000)
                }
            }
        }
    }

    @Test
    fun aRequestEndsWheneverItIsCancelled() = runBlocking {
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { silent ->
            // Takes every connection and never answers.
            val taken = mutableListOf<Socket>()
            thread { runCatching { while (true) taken += silent.accept() } }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
            var slow = 0
            repeat(100) {
                val job = scope.launch { Http.request("POST", "http://127.0.0.1:${silent.localPort}/", body = ByteArray(10), timeoutMs = 3_000) }
                val at = System.nanoTime() + Random.nextInt(1_000) * 1000L
                while (System.nanoTime() < at) Thread.onSpinWait()
                val cancelled = System.nanoTime()
                withTimeout(10_000) { job.cancelAndJoin() }
                if (System.nanoTime() - cancelled > 2_000_000_000L) slow++
            }
            // Once in thousands of times, Java's own HTTP client (not Android's) opens a second
            // connection while it is told to stop, and forgets it. Then the time limit ends it.
            assertTrue(slow <= 2, "$slow of 100 went on until their time limit")
        }
    }

    // What is sent -----------------------------------------------------------------

    @Test
    fun connectingSendsNothingByItself() {
        val old = document("Old.pdf", bytes(1000))
        val sync = start()
        sync.signIn()
        assertTrue(sync.connected.value)
        never("an old document was sent") { google.files.isNotEmpty() || sync.state(old) != null }

        val content = bytes(200_000)
        val new = document("New.pdf", content)
        sync.documentSaved(new)
        until("upload") { sync.state(new) == UploadState.Uploaded }
        assertEquals(listOf("New.pdf"), google.namesOf("alice"))
        assertContentEquals(content, google.files.values.single().content)

        sync.uploadAll()
        until("upload all") { sync.state(old) == UploadState.Uploaded }
        assertEquals(listOf("New.pdf", "Old.pdf"), google.namesOf("alice"))
    }

    @Test
    fun nothingIsSentBeforeConnecting() {
        val sync = start()
        sync.documentSaved(document("A.pdf", bytes(10)))
        never("a request was made") { google.requests.isNotEmpty() || sync.states.value.isNotEmpty() }
    }

    @Test
    fun switchingAutoUploadOffStopsWhatItQueued() {
        val sync = start()
        sync.signIn()
        google.slowMs = 100
        val auto = document("Auto.pdf", bytes(3_000_000))
        val auto2 = document("Auto 2.pdf", bytes(100))
        sync.documentSaved(auto)
        sync.documentSaved(auto2)
        until("start") { sync.state(auto) == UploadState.Uploading }
        sync.setAutoUpload(false)
        val byHand = document("By hand.pdf", bytes(100))
        sync.upload(byHand)
        until("the one asked for") { sync.state(byHand) == UploadState.Uploaded }
        never("an automatic upload went on") { google.files.size > 1 || sync.state(auto) != null || sync.state(auto2) != null }
    }

    // Records match documents -------------------------------------------------------

    @Test
    fun aNewDocumentDoesNotInheritARecord() {
        val sync = start()
        sync.signIn()
        val first = document("Passport.pdf", bytes(500))
        sync.documentSaved(first)
        until("upload") { sync.state(first) == UploadState.Uploaded }

        val renamed = File(docs, "Passport 2019.pdf")
        assertTrue(first.renameTo(renamed))
        sync.renamed(first, renamed)
        until("the record moves") { sync.state(renamed) == UploadState.Uploaded && sync.state(first) == null }

        sync.setAutoUpload(false)
        val second = document("Passport.pdf", bytes(700))
        sync.documentSaved(second)
        never("the new one counts as uploaded") { sync.state(second) != null }
        sync.uploadAll()
        until("upload all") { sync.state(second) == UploadState.Uploaded }
        assertEquals(listOf("Passport.pdf", "Passport.pdf"), google.namesOf("alice"))  // and not the renamed one again
    }

    @Test
    fun aWaitingUploadSurvivesARename() {
        val sync = start()
        sync.signIn()
        google.intercept = { if (it.path.startsWith("/upload")) Reply(503) else null }
        val f = document("Draft.pdf", bytes(500))
        sync.documentSaved(f)
        until("a failure") { sync.state(f) == UploadState.Failed }
        val to = File(docs, "Final.pdf")
        assertTrue(f.renameTo(to))
        Thread.sleep(80)  // the worker may look for the old name first
        sync.renamed(f, to)
        google.intercept = { null }
        until("upload") { sync.state(to) == UploadState.Uploaded }
        assertEquals(listOf("Final.pdf"), google.namesOf("alice"))
    }

    /** Each rename is noticed by the worker before the app reports it. */
    @Test
    fun aWaitingUploadSurvivesTwoRenames() {
        val sync = start()
        sync.signIn()
        google.intercept = { r -> if (r.path.startsWith("/upload")) throw IOException("no network") else null }
        var f = document("A.pdf", bytes(500))
        sync.upload(f)
        for (n in 1..2) {
            until("a failed try") { sync.state(f) == UploadState.Failed }
            val to = File(docs, "Renamed $n.pdf")
            assertTrue(f.renameTo(to))
            until("the worker looks for it") { sync.state(f) == UploadState.Queued }
            sync.renamed(f, to)
            f = to
        }
        google.intercept = { null }
        until("upload") { sync.state(f) == UploadState.Uploaded }
        assertEquals(listOf(f.name), google.namesOf("alice"))
    }

    @Test
    fun scanningAgainDuringAnUploadSendsTheNewScan() {
        val sync = start()
        sync.signIn()
        // Google never gets all of the first one, whatever is still on its way when it is deleted.
        google.slowMs = 60
        google.cutBodyAt = 1_000_000
        val blurry = document("Receipt.pdf", bytes(2_000_000))
        sync.documentSaved(blurry)
        until("start") { sync.state(blurry) == UploadState.Uploading && google.requests.any { it.path.startsWith("/upload") } }
        blurry.delete()
        sync.forget(blurry)
        google.slowMs = 0
        val sharp = bytes(1_000)
        val again = document("Receipt.pdf", sharp)
        sync.documentSaved(again)
        until("upload") { sync.state(again) == UploadState.Uploaded }
        assertContentEquals(sharp, google.files.values.single().content)
    }

    @Test
    fun aCopyDeletedInDriveIsNoticed() {
        val sync = start()
        sync.signIn()
        val f = document("A.pdf", bytes(500))
        sync.documentSaved(f)
        until("upload") { sync.state(f) == UploadState.Uploaded }
        google.files.clear()
        sync.uploadAll()
        until("a second upload") { google.files.size == 1 && sync.state(f) == UploadState.Uploaded }
        // Still there: checked, not sent again.
        sync.uploadAll()
        until("the check") { google.requests.last().path.startsWith("/drive/v3/files/f") && sync.state(f) == UploadState.Uploaded }
        assertEquals(1, google.files.size)
    }

    @Test
    fun recordsBelongToOneAccount() {
        val sync = start()
        sync.signIn()
        val f = document("A.pdf", bytes(500))
        sync.documentSaved(f)
        until("upload") { sync.state(f) == UploadState.Uploaded }

        sync.disconnect()
        until("disconnect") { !sync.signingOut.value }
        sync.signIn()
        assertEquals(UploadState.Uploaded, sync.state(f), "the same account keeps its records")

        sync.disconnect()
        until("disconnect") { !sync.signingOut.value }
        google.account = "bob"
        sync.signIn()
        assertNull(sync.state(f))
        sync.uploadAll()
        until("upload to the new account") { sync.state(f) == UploadState.Uploaded }
        assertEquals(listOf("A.pdf"), google.namesOf("bob"))
    }

    @Test
    fun aCopyFromAnotherClientIsNoReasonToStop() {
        val sync = start()
        sync.signIn()
        val f = document("A.pdf", bytes(500))
        sync.documentSaved(f)
        until("upload") { sync.state(f) == UploadState.Uploaded }
        // "Try later" does not mean that it is gone.
        var answer = Reply(403, """{"error":{"errors":[{"reason":"dailyLimitExceeded"}]}}""")
        google.intercept = { r -> if (r.path.startsWith("/drive/v3/files/f") && r.path != "/drive/v3/files/folder") answer else null }
        sync.upload(f)
        until("a failure") { error(f.name) == "Google Drive is busy" }
        assertEquals(1, google.files.size)
        answer = Reply(403, """{"error":{"errors":[{"reason":"appNotAuthorizedToFile"}]}}""")
        until("a copy of its own") { google.files.size == 2 && sync.state(f) == UploadState.Uploaded }
    }

    // Uploads that do not go smoothly -------------------------------------------------

    @Test
    fun anUploadThatGetsOnIsNotSlowedDown() {
        val sync = start()
        sync.signIn()
        val content = bytes(6 * 1024 * 1024)
        val f = document("Big.pdf", content)
        // The connection drops after every megabyte.
        google.cutBodyAt = 1024 * 1024
        sync.documentSaved(f)
        until("upload", 20) { google.files.isNotEmpty() || pauses.size >= 5 }
        google.cutBodyAt = Int.MAX_VALUE
        until("upload", 20) { sync.state(f) == UploadState.Uploaded }
        assertContentEquals(content, google.files.values.single().content)
        assertTrue(pauses.size >= 5 && pauses.all { it == 1 }, "pauses: $pauses")
    }

    @Test
    fun aCopyThatIsNeverRightIsNotSentForEver() {
        val sync = start()
        sync.signIn()
        google.intercept = { r ->
            // Two chunks, so that each try gets on before it fails.
            if (r.method == "PUT" && r.headers["content-range"]?.startsWith("bytes 8388608-") == true) Reply(200, """{"id":"f1","md5Checksum":"wrong"}""") else null
        }
        val f = document("Big.pdf", bytes(9 * 1024 * 1024))
        sync.documentSaved(f)
        fun tries() = google.requests.count { it.path == "/upload/drive/v3/files" && it.method == "POST" }
        until("ten tries", 40) { tries() == 10 && sync.state(f) == UploadState.Failed }
        never("an eleventh") { tries() > 10 }
    }

    @Test
    fun anUploadGoesOnAfterADropAndARestart() {
        var sync = start()
        sync.signIn()
        val content = bytes(9 * 1024 * 1024)
        val f = document("Big.pdf", content)
        // The first chunk of 8 MiB arrives; then the connection is gone.
        google.intercept = { r -> if (r.headers["content-range"]?.startsWith("bytes 0-") == false) throw IOException("down") else null }
        sync.documentSaved(f)
        until("a failure") { sync.state(f) == UploadState.Failed }
        until("the reason") { error(f.name) == "No connection to Google" }
        sync = start()
        google.intercept = { null }
        until("upload", 20) { sync.state(f) == UploadState.Uploaded }
        assertContentEquals(content, google.files.values.single().content)
        assertEquals(1, google.requests.count { it.path == "/upload/drive/v3/files" && it.method == "POST" }, "one session")
    }

    /** The reason kept for a failed upload. The next try clears it, so wait for it. */
    private fun error(name: String): String? = runCatching { stored(name).getString("error") }.getOrNull()

    @Test
    fun aDeadSessionIsReplaced() {
        val sync = start()
        sync.signIn()
        var refusals = 0
        val f = document("A.pdf", bytes(500))
        // The session that is opened first is the one that is refused.
        google.intercept = { r -> if (r.method == "PUT" && refusals++ < 2) Reply(403) else null }
        sync.documentSaved(f)
        until("upload") { sync.state(f) == UploadState.Uploaded }
    }

    /** The address was opened with a sign-in that has ended; that must not end the new one. */
    @Test
    fun anAddressThatIsRefusedDoesNotEndTheSignIn() {
        val sync = start()
        sync.signIn()
        google.intercept = { r -> if (r.method == "PUT") throw IOException("drop") else null }
        val f = document("A.pdf", bytes(500))
        sync.documentSaved(f)
        fun session() = runCatching { stored(f.name).getString("session") }.getOrNull().orEmpty().substringAfter("upload_id=")
        until("a session") { session().isNotEmpty() }
        val first = session()
        google.intercept = { r -> if (r.path == "/token") Reply(400, """{"error":"invalid_grant"}""") else Reply(401) }
        until("lost sign-in") { !sync.connected.value }
        google.intercept = { r -> if (r.method == "PUT" && r.query["upload_id"] == first) Reply(401) else null }
        sync.signIn()
        until("upload") { sync.state(f) == UploadState.Uploaded }
        assertTrue(sync.connected.value)
    }

    @Test
    fun withoutANetworkItNeverGivesUp() {
        val sync = start()
        sync.signIn()
        google.intercept = { throw IOException("down") }
        val f = document("A.pdf", bytes(500))
        sync.documentSaved(f)
        until("many tries", 20) { google.requests.size > 25 }
        google.intercept = { null }
        until("upload") { sync.state(f) == UploadState.Uploaded }
    }

    @Test
    fun aRefusalIsRetriedTenTimesAndExplained() {
        val sync = start()
        sync.signIn()
        google.intercept = { r -> if (r.path == "/upload/drive/v3/files" && r.method == "POST") Reply(403, """{"error":{"errors":[{"reason":"storageQuotaExceeded"}]}}""") else null }
        val f = document("Medical report.pdf", bytes(500))
        sync.documentSaved(f)
        fun tries() = google.requests.count { it.path == "/upload/drive/v3/files" && it.method == "POST" }
        until("ten tries") { tries() == 10 && sync.state(f) == UploadState.Failed }
        never("an eleventh") { tries() > 10 }
        assertEquals("Your Google Drive is full", error(f.name))
    }

    @Test
    fun aDamagedDocumentIsNotSentAndNotNamed() {
        val sync = start()
        sync.signIn()
        val f = document("Secret title.pdf", bytes(200_000))
        f.writeBytes(f.readBytes().also { it[1000] = (it[1000] + 1).toByte() })
        sync.upload(f)
        until("the reason") { error(f.name) == "This document cannot be read" }
        assertTrue(google.files.isEmpty())
    }

    @Test
    fun theSignInOnlyGoesToGoogle() {
        val sync = start()
        sync.signIn()
        FakeGoogle().use { stranger ->
            google.intercept = { r ->
                if (r.path == "/upload/drive/v3/files" && r.method == "POST") Reply(200, "", mapOf("Location" to stranger.google.upload + "/files?upload_id=s1")) else null
            }
            val f = document("A.pdf", bytes(500))
            sync.documentSaved(f)
            until("a failure") { sync.state(f) == UploadState.Failed }
            assertTrue(stranger.requests.isEmpty())
        }
    }

    @Test
    fun recordsAreEncryptedAndAFullDiskDoesNotCrash() {
        val sync = start()
        sync.signIn()
        val f = document("Medical report.pdf", bytes(500))
        sync.documentSaved(f)
        until("upload") { sync.state(f) == UploadState.Uploaded }
        // The state shows a moment before it is written.
        until("written") { runCatching { stored(f.name).getString("state") }.getOrNull() == "Uploaded" }
        assertFalse("Medical" in String(records.readBytes(), Charsets.ISO_8859_1))

        // Nothing can be written any more: a folder is in the way.
        assertTrue(records.delete() && File(records, "x").mkdirs())
        val g = document("B.pdf", bytes(500))
        sync.documentSaved(g)
        until("upload") { sync.state(g) == UploadState.Uploaded }
        val again = start()
        never("records from nowhere") { again.states.value.isNotEmpty() }
    }

    // Sign-in ------------------------------------------------------------------------

    @Test
    fun theLastPageOfTheSignInOpensThisVeryApp() {
        val sync = start()
        val page = AtomicReference("")
        sync.connect { url ->
            thread { page.set(URL(parameter(url, "redirect_uri") + "/?state=${parameter(url, "state")}&code=the-code").readText()) }
            true
        }
        until("the page") { page.get().isNotEmpty() }
        assertTrue("href=\"${BuildConfig.APPLICATION_ID}://drive-connected\"" in page.get(), page.get())
        until("sign-in", 20) { sync.connected.value }
    }

    @Test
    fun otherConnectionsCannotStopTheSignIn() {
        val sync = start()
        val open = mutableListOf<Socket>()
        sync.signIn { redirect, _ ->
            val port = redirect.substringAfterLast(':').toInt()
            // A browser's spare connection, one that is cut, an endless line, and wrong answers.
            open += Socket("127.0.0.1", port)
            Socket("127.0.0.1", port).apply { setSoLinger(true, 0) }.close()
            open += Socket("127.0.0.1", port).also { s -> thread { runCatching { while (true) s.getOutputStream().write(ByteArray(4096) { 'x'.code.toByte() }) } } }
            assertEquals(404, browse("$redirect/favicon.ico"))
            assertEquals(404, browse("$redirect/?code=stolen&state=guess"))
            assertEquals(404, browse("$redirect/?code=stolen"))
        }
        open.forEach { it.close() }
        assertNull(sync.lastError.value)
        assertTrue(sync.connected.value)
        val exchange = google.requests.single { it.path == "/token" }
        assertEquals("the-code", exchange.form["code"])
        assertEquals("built-in", exchange.form["client_id"])
        assertTrue(exchange.form["code_verifier"]!!.length >= 43)
        assertEquals("token:ecila-hserfer", prefs.getString("refresh_token", null))
    }

    @Test
    fun theSignInFinishesOnceTheNetworkIsBack() {
        var drops = 2
        google.intercept = { r -> if (r.path == "/token" && drops-- > 0) throw IOException("in the background") else null }
        start().apply {
            signIn()
            assertTrue(connected.value)
            signOut()
        }
        // Also when it goes away again in the middle.
        drops = 3
        google.intercept = { r -> if (r.path == "/drive/v3/about" && drops-- > 0) throw IOException("in the background") else null }
        start().apply {
            signIn()
            assertTrue(connected.value)
        }
    }

    /** Android 13 and older give the time of a file in whole seconds. */
    @Test
    fun anAndroidUpdateDoesNotMakeSecondCopies() {
        var sync = start()
        sync.signIn()
        val f = document("A.pdf", bytes(500))
        sync.documentSaved(f)
        until("upload") { sync.state(f) == UploadState.Uploaded && runCatching { stored("A.pdf").getString("state") }.getOrNull() == "Uploaded" }
        val seconds = f.lastModified()
        assertEquals(0, seconds % 1000)
        f.setLastModified(seconds + 123)
        sync = start()
        sync.uploadAll()
        never("sent again") { google.files.size != 1 }
        until("checked") { sync.state(f) == UploadState.Uploaded }
    }

    @Test
    fun aSignInCanBeCancelledAndStartedAgain() {
        val sync = start()
        sync.connect { false }  // no browser
        until("the end") { !sync.signingIn.value }
        sync.connect { true }  // the user closes the browser
        sync.cancelSignIn()
        until("the end") { !sync.signingIn.value }
        assertNull(sync.lastError.value)
        assertFalse(sync.connected.value)
        sync.signIn()
        assertTrue(sync.connected.value)
    }

    @Test
    fun aCancelledSignInDoesNotStoreItsClient() {
        val sync = start()
        sealerTakes = 300
        sync.connect("mine" to "secret") { true }
        sync.cancelSignIn()
        sync.auth.useBuiltInClient()
        sealerTakes = 0
        sync.signIn()
        assertTrue(sync.connected.value)
        never("the other client") { sync.auth.clientId != "built-in" }
    }

    @Test
    fun aRefusalInTheBrowserIsReported() {
        val sync = start()
        sync.connect { url ->
            thread { browse(parameter(url, "redirect_uri") + "/?state=${parameter(url, "state")}&error=access_denied") }
            true
        }
        until("the end") { !sync.signingIn.value }
        assertEquals("Google sign-in was cancelled (access_denied)", sync.lastError.value)
        assertFalse(sync.auth.signedIn)
    }

    @Test
    fun disconnectIsImmediateAndHonest() {
        val sync = start()
        sync.signIn()
        google.intercept = { r -> if (r.path == "/revoke") { Thread.sleep(300); throw IOException("down") } else null }
        sync.disconnect()
        until("signed out here") { !sync.connected.value }
        assertFalse(sync.auth.signedIn)
        assertTrue(sync.signingOut.value)
        sync.connect { throw AssertionError("a sign-in started before the last one ended") }
        until("the end") { !sync.signingOut.value }
        assertTrue("myaccount.google.com/permissions" in assertNotNull(sync.lastError.value))
        assertEquals("refresh-alice", google.requests.last { it.path == "/revoke" }.form["token"])
    }

    @Test
    fun onlyALostSignInSignsOut() {
        val sync = start()
        sync.signIn()
        // The access token is refused, and the sign-in server has a bad moment.
        var answer = Reply(400, """{"error":"temporarily_strange"}""")
        google.intercept = { r -> if (r.path == "/token") answer else if (r.path.startsWith("/drive")) Reply(401) else null }
        val f = document("A.pdf", bytes(500))
        sync.documentSaved(f)
        until("a failure") { sync.state(f) == UploadState.Failed }
        assertTrue(sync.auth.signedIn)
        answer = Reply(400, """{"error":"invalid_grant"}""")
        until("signed out") { !sync.connected.value }
        assertFalse(sync.auth.signedIn)
        assertEquals("Google Drive access has ended. Connect again to go on.", sync.lastError.value)
        // A scan saved meanwhile waits, too. The same account comes back, and both are sent.
        val g = document("B.pdf", bytes(500))
        sync.documentSaved(g)
        until("waiting") { sync.state(g) == UploadState.Queued }
        google.intercept = { null }
        sync.signIn()
        until("upload") { sync.state(f) == UploadState.Uploaded && sync.state(g) == UploadState.Uploaded }
    }

    @Test
    fun theUsersOwnClientSecretIsSealed() {
        prefs.map["client_id"] = "mine"
        prefs.map["client_secret"] = "from an old version"
        val auth = start().auth
        assertFalse(prefs.contains("client_secret"))
        assertFalse(prefs.map.values.any { "from an old version" in it.toString() })
        assertEquals("from an old version", sealer.open("client", prefs.getString("own_secret", null)!!))
        auth.ownClient("mine", "")()
        assertTrue(prefs.contains("own_secret"), "an empty field keeps it")
        auth.ownClient("other", "")()
        assertFalse(prefs.contains("own_secret"), "but not for another client")
        auth.ownClient("other", "new")()
        auth.useBuiltInClient()
        assertEquals("built-in", auth.clientId)
        assertTrue(prefs.map.isEmpty())
    }

    @Test
    fun aClientSecretSealedWithTheKeyOfTheSignInStillWorks() {
        prefs.map["client_id"] = "mine"
        prefs.map["client_secret_sealed"] = sealer.seal("token", "older")
        val sync = start()
        sync.signIn()
        assertEquals("older", google.requests.first { it.path == "/token" }.form["client_secret"])
        sync.auth.ownClient("mine", "newer")()
        assertFalse(prefs.contains("client_secret_sealed"))
        sync.signOut()
        google.requests.clear()
        sync.signIn()
        assertEquals("newer", google.requests.first { it.path == "/token" }.form["client_secret"])
    }
}
