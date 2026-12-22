// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.data

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.dhivalabs.aquascan.core.vault.DocumentSource
import com.dhivalabs.aquascan.core.vault.KeyRing
import com.dhivalabs.aquascan.core.vault.Vault
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    val vault = Vault(KeyRing(File(root, "vault"), KeystoreBox("aquascan-library")), File(root, "scratch"))

    /** Photos being taken, imported or processed: not in a scan yet, but not garbage either. */
    private val arriving: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Held while a document gets, changes or loses its name. */
    private val names = Any()

    init {
        // Nothing is being written yet, so this is all left over from a run that was cut short.
        vault.clearScratch()
        context.cacheDir.listFiles { f -> f.name.startsWith("CameraX") }?.forEach { it.delete() }
    }

    /** Gets the key ready and encrypts documents saved by versions without encryption. Slow. */
    fun protectDocuments() {
        if (!vault.encrypts) return
        for (f in listDocuments()) runCatching { vault.sealExisting(f, names) }
    }

    // Photos of the scan in progress --------------------------------------------

    /**
     * A file for a new photo; write it with [vault]. It is safe from
     * [cleanOriginals] until [settled] or [dropOriginal] is called.
     */
    fun newOriginal(): File = File(originals, "${UUID.randomUUID()}.jpg").also { arriving += it.name }

    fun original(key: String): File = File(originals, key)

    /** The photo is now a page of the scan. */
    fun settled(file: File) {
        arriving -= file.name
    }

    /** The photo failed or is not wanted. */
    fun dropOriginal(file: File) {
        file.delete()
        arriving -= file.name
    }

    /**
     * Deletes every photo that is not in [keep], those of removed pages
     * included. Call it when a scan is saved, discarded or restored.
     */
    fun cleanOriginals(keep: Set<String>) {
        originals.listFiles()?.forEach { if (it.name !in keep && it.name !in arriving) it.delete() }
    }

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
     * nothing behind.
     */
    fun saveDocument(title: String, write: (fd: Int) -> Unit): File {
        val sealed = nameless().use { plain ->
            write(plain.writer.fd)
            vault.seal { plain.read() }
        }
        try {
            synchronized(names) {
                val target = freeName(title)
                if (!sealed.renameTo(target)) throw IOException("cannot store the document")
                return target
            }
        } finally {
            sealed.delete()  // gone already when it was moved
        }
    }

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
        if (!DocumentSource.isSealed(f)) return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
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
        /** The file name (without .pdf) a title becomes. */
        fun safeName(title: String): String {
            val s = title.trim().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").ifBlank { "Scan" }.take(80)
            return if (s.last().isHighSurrogate()) s.dropLast(1) else s  // never half an emoji
        }
    }
}
