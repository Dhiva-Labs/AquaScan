// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.data

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.dhivalabs.aquascan.core.Draft
import com.dhivalabs.aquascan.core.vault.DamagedFileException
import com.dhivalabs.aquascan.core.vault.DocumentSource
import com.dhivalabs.aquascan.core.vault.KeyRing
import com.dhivalabs.aquascan.core.vault.Vault
import com.dhivalabs.aquascan.core.vault.moveSafely
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * App-private folders, encrypted by [vault]. Originals are the photos of the
 * scan in progress; documents are finished PDFs. Nothing is written to shared
 * storage unless the user picks "Save to device". One per process.
 */
class Storage(context: Context) {
    private val root = context.filesDir
    val originals = File(root, "originals").apply { mkdirs() }
    val documents = File(root, "documents").apply { mkdirs() }

    /** Reads and writes originals, documents and anything else worth protecting. */
    val vault = Vault(KeyRing(File(root, "vault"), KeystoreBox("aquascan-library-")), File(root, "scratch"))

    /** Where the camera library writes a photo, readable, before it hands it over. */
    private val camera = File(context.cacheDir, "camera")

    /** Photos being taken, imported or processed: not in a scan yet, but not garbage either. */
    private val arriving: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Held while a document gets, changes or loses its name. */
    private val names = Any()

    init {
        // Nothing is being written yet, so this is all left over from a run that was cut short.
        vault.clearScratch()
        // Its files have several names, and earlier versions had them next to the folder.
        System.setProperty("java.io.tmpdir", camera.path)
        clearCamera()
        context.cacheDir.listFiles { f -> f.name.startsWith("CameraX") || f.name.startsWith("temp") }?.forEach { it.delete() }
    }

    /** Deletes what the camera library left behind, which it does when it fails. Not while a photo is being taken. */
    fun clearCamera() {
        camera.mkdirs()
        camera.listFiles()?.forEach { it.delete() }
    }

    /** Whether a document may be waiting on the phone without encryption. */
    @Volatile private var plainLeft = true

    /**
     * Gets the key ready and encrypts documents that are not: those from
     * versions without encryption, and those saved while the secure storage
     * did not work. Slow.
     */
    @Synchronized
    fun protectDocuments() {
        if (!plainLeft || !vault.encrypts) return
        plainLeft = false
        for (f in listDocuments()) runCatching { vault.sealExisting(f, names) }.onFailure { plainLeft = true }
    }

    /** False for a document that was saved while the phone's secure storage did not work. */
    fun isEncrypted(f: File): Boolean = runCatching { DocumentSource.isSealed(f) }.getOrDefault(true)

    // Photos of the scan in progress --------------------------------------------

    /**
     * A file for a new photo; write it with [vault]. It is safe from
     * [cleanLeftovers] until [settled] or [dropOriginal] is called.
     */
    fun newOriginal(): File {
        camera.mkdirs()  // "Clear cache" in the system's settings takes it away
        return File(originals, "${UUID.randomUUID()}.jpg").also { arriving += it.name }
    }

    fun original(key: String): File = File(originals, key)

    /** Makes sure a new photo is on the disk itself, so that a power cut cannot take it from a scan that names it. Slow. */
    fun sync(file: File) {
        runCatching { FileOutputStream(file, true).use { it.fd.sync() } }
    }

    /** The photo is now a page of the scan. */
    fun settled(file: File) {
        arriving -= file.name
    }

    /** The photo failed or is not wanted. */
    fun dropOriginal(file: File) {
        dropOriginals(listOf(file.name))
        arriving -= file.name
    }

    /**
     * Set once a scan is open. From then on a photo can belong to one in
     * another window or to one still being saved, so nothing is cleaned up
     * until the app starts again.
     */
    @Volatile var inUse = false

    /** The photos an earlier run of the app left behind, oldest first, except those in [known]. */
    fun leftovers(known: Set<String>): List<File> =
        originals.listFiles { f -> f.name !in known && f.name !in arriving }.orEmpty().sortedBy { it.lastModified() }

    /** Deletes the photos of a scan that was saved or discarded. */
    fun dropOriginals(names: Collection<String>) = synchronized(this.names) { names.forEach { File(originals, it).delete() } }

    /** Encrypts a photo that was stored while the secure storage did not work. Slow. */
    fun protectOriginal(name: String) {
        runCatching { vault.sealExisting(original(name), names) }
    }

    /** The same for the draft and the text of the unfinished scan, and what is put aside. They must not be written meanwhile. */
    fun protectDrafts() {
        val aside = root.listFiles { f -> f.name.startsWith("draft-") || f.name.startsWith("text-") }.orEmpty()
        for (f in listOf(draft, openText) + aside) runCatching { vault.sealExisting(f, names) }
    }

    // The unfinished scan ---------------------------------------------------------

    private val draft = File(root, "draft")

    /** An unfinished scan as it was stored: its draft (see Draft), and the text read from it if that was open. */
    class Stored(val draft: String, val text: String?)

    /** What was found of unfinished scans, oldest first. */
    class Drafts(
        val scans: List<Stored>,
        /** One has just been put aside because it could not be opened. */
        val putAside: Boolean,
        /** One is still waiting for its key, or a scan is [inUse]: not all photos are known, so none may be cleaned up. */
        val waiting: Boolean,
        /** One was damaged, so nobody can say which pages its photos were. Not reported while another is [waiting]. */
        val damaged: Boolean,
        /** Files that [scans] came from besides the current ones; delete them once their content is stored elsewhere. */
        val old: List<File>,
    )

    /**
     * Reads the unfinished scan, and any from earlier that could not be opened
     * at the time. The phone's secure storage can be out of reach for a while;
     * such a draft is put aside, so that a new scan does not replace it, and
     * tried again at every start for a month. A damaged one is put aside too:
     * the photos it named are looked after once no other draft is waiting. The
     * text read from a scan goes the same way as its draft.
     */
    fun readDrafts(): Drafts {
        val aside = root.listFiles { f -> f.name.startsWith("draft-") }.orEmpty().sortedBy { it.lastModified() }
        // The app may have been closed when a draft had its new name, but its text not yet.
        if (!draft.exists()) aside.lastOrNull { !openTextOf(it).exists() }?.let { openText.renameTo(openTextOf(it)) }
        val scans = ArrayList<Stored>()
        val old = ArrayList<File>()
        val damaged = ArrayList<File>()
        var putAside = false
        var waiting = inUse
        for (f in aside + draft) {
            if (!f.isFile) continue
            try {
                val text = readText(f)
                if (!Draft.isDraft(text)) throw DamagedFileException()
                scans += Stored(text, runCatching { readText(openTextOf(f)) }.getOrNull())
                if (f != draft) old += f
            } catch (_: DamagedFileException) {
                damaged += if (f == draft) setAside(f) else f
            } catch (_: IOException) {
                when {
                    f == draft -> {
                        putAside = setAside(f) != f
                        waiting = true
                    }
                    System.currentTimeMillis() - f.lastModified() > MAX_WAIT_MS -> {
                        f.delete()
                        openTextOf(f).delete()
                    }
                    else -> waiting = true
                }
            }
        }
        if (!waiting) old += damaged - draft
        old += old.map { openTextOf(it) }
        if (!draft.exists()) openText.delete()  // of no scan
        return Drafts(scans, putAside, waiting, damaged.isNotEmpty() && !waiting, old)
    }

    /** Gives the draft and its text other names, so that the next scan does not replace them. The draft's new place, or the old one if that failed. */
    private fun setAside(f: File): File {
        val aside = File(root, "draft-${UUID.randomUUID()}")
        if (!f.renameTo(aside)) return f
        aside.setLastModified(System.currentTimeMillis())  // the wait starts now, not at the last edit
        openText.renameTo(openTextOf(aside))
        return aside
    }

    private fun openTextOf(draft: File) = File(root, draft.name.replaceFirst("draft", "text"))

    private fun readText(f: File) = vault.input(f).use { it.readBytes().toString(Charsets.UTF_8) }

    /** Replaces the saved draft in one step; null deletes it. False when that failed, which keeps the previous one. */
    fun writeDraft(text: String?): Boolean = replace(draft, text)

    /** Text read from the scan and open for editing, kept while the app is in the background. */
    private val openText = File(root, "text")

    fun writeOpenText(text: String?): Boolean = replace(openText, text)

    private fun replace(file: File, text: String?): Boolean {
        if (text == null) return file.delete() || !file.exists()
        val next = vault.scratchFile()
        try {
            vault.output(next).use { it.write(text.toByteArray(Charsets.UTF_8)) }
            FileOutputStream(next, true).use { it.fd.sync() }
            return next.renameTo(file)
        } catch (_: IOException) {
            return false  // the phone is full
        } finally {
            next.delete()  // gone already when it was moved
        }
    }

    /** Too little room left for even a short PDF: the likely reason when a write just failed. */
    fun isAlmostFull(): Boolean = documents.usableSpace < 20L * 1024 * 1024

    // Documents -------------------------------------------------------------------

    fun listDocuments(): List<File> =
        documents.listFiles { f -> f.isFile && f.name.endsWith(".pdf") }.orEmpty().sortedByDescending { it.lastModified() }

    /** The document with this file name, or null. */
    fun document(name: String?): File? = listDocuments().firstOrNull { it.name == name }

    /**
     * Saves a new PDF: [write] puts it into the file descriptor it is given.
     * That file has no name, so the unencrypted PDF is gone the moment it is
     * closed, whatever happens. The document appears only when it is complete,
     * encrypted and checked. Slow; throws when anything goes wrong, leaving
     * nothing behind. [ensureWanted] is called on the way and may throw, too,
     * up to the moment the document gets its name.
     */
    fun saveDocument(title: String, ensureWanted: () -> Unit = {}, write: (fd: Int) -> Unit): File {
        val sealed = nameless().use { plain ->
            write(plain.writer.fd)
            vault.seal {
                ensureWanted()
                plain.read()
            }
        }
        try {
            ensureWanted()
            val saved = synchronized(names) {
                freeName(title).also { if (!moveSafely(sealed, it)) throw IOException("cannot store the document") }
            }
            if (!isEncrypted(saved)) plainLeft = true
            if (plainLeft) thread(name = "protect documents", priority = Thread.MIN_PRIORITY) { protectDocuments() }
            return saved
        } finally {
            sealed.delete()  // gone already when it was moved
        }
    }

    /** False when the document is damaged at its start or its key is out of reach. Slow. */
    fun canOpen(f: File): Boolean = runCatching { vault.input(f).use { it.read() } >= 0 }.getOrDefault(false)

    /** Renames a document (a taken name gets a number added); null when that failed. */
    fun renameDocument(f: File, title: String): File? = synchronized(names) {
        if (safeName(title) == f.nameWithoutExtension) return f
        val target = freeName(title)
        if (f.renameTo(target)) target else null
    }

    fun deleteDocument(f: File): Boolean = synchronized(names) { f.delete() }

    /**
     * A document as a plain, seekable PDF for readers that need a file
     * descriptor, here or in another app. It is decrypted into a file without
     * a name: no other process can open it, and it is gone when the last
     * reader closes it. Slow for large documents, so open once and reuse.
     */
    fun openPlain(f: File): ParcelFileDescriptor {
        // Looks at the file it hands out: another one may be taking its place right now.
        val file = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        if (!DocumentSource.isSealed { b -> Os.pread(file.fileDescriptor, b, 0, b.size, 0) }) return file
        file.close()
        return nameless().use { plain ->
            ParcelFileDescriptor.AutoCloseOutputStream(plain.writer.dup()).use { out ->
                vault.input(f).use { it.copyTo(out, 64 * 1024) }
            }
            plain.reader.dup()
        }
    }

    /** Two views of a file that is deleted before anything is written to it. */
    private class Nameless(val writer: ParcelFileDescriptor, val reader: ParcelFileDescriptor) : AutoCloseable {
        fun read(): ParcelFileDescriptor.AutoCloseInputStream {
            Os.lseek(reader.fileDescriptor, 0, OsConstants.SEEK_SET)
            return ParcelFileDescriptor.AutoCloseInputStream(reader.dup())
        }

        override fun close() {
            writer.close()
            reader.close()
        }
    }

    private fun nameless(): Nameless {
        val file = vault.scratchFile()
        val writer = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE)
        try {
            // Opened separately, so that readers can neither write nor move the writer's position.
            val reader = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            if (file.delete()) return Nameless(writer, reader)
            reader.close()
            throw IOException("cannot prepare a temporary file")
        } catch (t: Throwable) {
            writer.close()
            file.delete()
            throw t
        }
    }

    private fun freeName(title: String): File {
        val base = safeName(title)
        var f = File(documents, "$base.pdf")
        var i = 2
        while (f.exists()) f = File(documents, "$base ($i).pdf").also { i++ }
        return f
    }

    companion object {
        /** How long a draft that cannot be opened is kept: 30 days. */
        private const val MAX_WAIT_MS = 30L * 24 * 3600 * 1000

        /** The file name (without .pdf) a title becomes. */
        fun safeName(title: String): String {
            val s = title.trim().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").ifBlank { "Scan" }.take(80)
            return if (s.last().isHighSurrogate()) s.dropLast(1) else s  // never half an emoji
        }
    }
}
