// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core.vault

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.UUID

/**
 * Reads and writes the app's private files with the keys from [keys].
 *
 * New files are sealed. When the device cannot keep a key they are written
 * as they are, because losing a scan is worse, and [sealExisting] picks them up
 * once a key works again. Reading accepts both.
 *
 * [scratch] holds files that are still being written. It must be on the same
 * volume as the documents, so that a finished file is moved, not copied.
 */
class Vault(private val keys: KeySource, private val scratch: File) {
    /** Whether new files are encrypted. The first call may wait for the secure storage. */
    val encrypts: Boolean get() = keys.current() != null

    /** Random access; close it after use. */
    fun open(file: File): DocumentSource = DocumentSource.open(file, keys)

    fun input(file: File): InputStream = SourceInputStream(open(file))

    /** The whole file, held in memory only once. */
    fun read(file: File): ByteArray = open(file).use { source ->
        val all = ByteArray(Math.toIntExact(source.size))
        var at = 0
        while (at < all.size) {
            val n = source.read(at.toLong(), all, at, all.size - at)
            if (n < 0) throw DamagedFileException()
            at += n
        }
        all
    }

    /** Writes a new [file]. After an error, delete it: closing the stream makes even a partial file readable. */
    fun output(file: File): OutputStream {
        val out = FileOutputStream(file)
        return try {
            keys.current()?.let { SealedOutputStream(out, it) } ?: out.buffered()
        } catch (t: Throwable) {
            out.close()
            throw t
        }
    }

    /**
     * Like [output], but does nothing before the first byte is written: for
     * handing to someone who writes on a thread that may wait.
     */
    fun outputLater(file: File): OutputStream = object : OutputStream() {
        private var out: OutputStream? = null
        private fun out() = out ?: output(file).also { out = it }
        override fun write(b: Int) = out().write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = out().write(b, off, len)
        override fun flush() {
            out?.flush()
        }
        override fun close() {
            out?.close()
        }
    }

    /** A new file name in the scratch folder. */
    fun scratchFile(): File {
        scratch.mkdirs()
        return File(scratch, UUID.randomUUID().toString())
    }

    /** Deletes what an earlier run left behind. Only call it before anything is being written. */
    fun clearScratch() {
        scratch.listFiles()?.forEach { it.delete() }
    }

    /**
     * Writes everything from [source] to a new scratch file, makes sure it is
     * on disk and reads it back against a second pass of [source]. The caller
     * moves the result to its place, so a crash, a full disk or a failing key
     * can never leave a half-written document or cost the only copy.
     */
    fun seal(source: () -> InputStream): File {
        val file = scratchFile()
        try {
            output(file).use { out -> source().use { it.copyTo(out, BUFFER) } }
            // Closing wrote the last chunk; now push it to the disk itself.
            FileOutputStream(file, true).use { it.fd.sync() }
            val same = source().use { a -> input(file).use { b -> sameBytes(a, b) } }
            if (!same) throw IOException("the document did not read back correctly")
            return file
        } catch (t: Throwable) {
            file.delete()
            throw t
        }
    }

    /**
     * Seals a document written before encryption, or while no key worked.
     * [lock] is held while the file is swapped. False when there is nothing
     * to do or it was changed, renamed or deleted meanwhile.
     */
    fun sealExisting(file: File, lock: Any): Boolean {
        if (!file.isFile || !encrypts || DocumentSource.isSealed(file)) return false
        val length = file.length()
        val modified = file.lastModified()
        val sealed = seal { file.inputStream() }
        try {
            if (!DocumentSource.isSealed(sealed)) return false
            sealed.setLastModified(modified)
            synchronized(lock) {
                return file.isFile && file.length() == length && file.lastModified() == modified && moveSafely(sealed, file)
            }
        } finally {
            sealed.delete()  // gone already when it was moved
        }
    }

    private fun sameBytes(a: InputStream, b: InputStream): Boolean {
        val x = ByteArray(BUFFER)
        val y = ByteArray(BUFFER)
        while (true) {
            val n = readFully(a, x)
            if (n != readFully(b, y)) return false
            for (i in 0 until n) if (x[i] != y[i]) return false
            if (n < BUFFER) return true
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var n = 0
        while (n < buf.size) {
            val r = input.read(buf, n, buf.size - n)
            if (r < 0) break
            n += r
        }
        return n
    }

    private companion object {
        const val BUFFER = 64 * 1024
    }
}

/**
 * Renames a finished file to its place and makes sure that this, too, is on
 * the disk: without it, a power cut seconds later can undo the rename, and by
 * then the photos a document was made from are gone.
 */
fun moveSafely(from: File, to: File): Boolean {
    if (!from.renameTo(to)) return false
    syncFolder(to.absoluteFile.parentFile)
    return true
}

/** Where a system does not allow it (Windows), the file system takes care of it. */
internal fun syncFolder(dir: File?) {
    if (dir != null) runCatching { FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } }
}
