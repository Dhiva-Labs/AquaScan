// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.data

import android.content.ContentProviderClient
import android.content.Context
import android.net.Uri
import android.os.DeadObjectException
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.dhivalabs.aquascan.core.vault.Vault
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A file the user picked, in shared storage or in another app. [vault] keeps its old content while it is replaced. */
class PickedFile(context: Context, private val uri: Uri, private val vault: Vault) {
    private val resolver = context.contentResolver

    /**
     * Replaces what is in the file. When that fails half way, a file made for
     * this is deleted again, and an older one gets its content back. Slow.
     */
    fun replace(content: () -> InputStream) {
        val size = runCatching { size() }.getOrNull()
        val before = vault.scratchFile()
        try {
            // An old file that can be read but not kept, because the phone is full for example, is not replaced.
            val kept = keep(size, before)
            var replacing = false
            try {
                // All of it is read once before anything is replaced: a document can be damaged further in.
                val length = content().use { it.copyTo(NOWHERE) }
                replacing = true
                content().use { write(it, length, SPARE) }
            } catch (t: Throwable) {
                runCatching {
                    if (kept > 0) { if (replacing) vault.input(before).use { write(it, kept, 0) } }
                    else if (size == 0L) DocumentsContract.deleteDocument(resolver, uri)
                }
                throw t
            }
        } finally {
            before.delete()
        }
    }

    /** Hands [use] what is in the file. */
    fun <T> read(use: (InputStream) -> T): T = provider { p ->
        val input = p.openTypedAssetFileDescriptor(uri, "*/*", null)?.createInputStream() ?: throw IOException("cannot open the file")
        input.use(use).also {
            // When that app ends half way, this looks like the end of the file.
            runCatching { p.getType(uri) }.onFailure { if (it is DeadObjectException) throw IOException("only a part of the file came", it) }
        }
    }

    /**
     * Talks to the app that has the file. When that app crashes, Android ends
     * those that opened a file of it in the usual way, too, but not this one.
     */
    private fun <T> provider(use: (ContentProviderClient) -> T): T =
        (resolver.acquireUnstableContentProviderClient(uri) ?: throw IOException("nobody has the file")).use(use)

    /** Null when nobody knows. */
    private fun size(): Long? = provider { p ->
        p.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
    }

    /**
     * Copies the old content into [copy], encrypted, and returns its length.
     * Without any, this needs no room on the phone: it is a new file, maybe on
     * a memory card.
     */
    private fun keep(size: Long?, copy: File): Long = provider { p ->
        val old = runCatching { p.openTypedAssetFileDescriptor(uri, "*/*", null)?.createInputStream() }.getOrNull()
        old?.use { from ->
            val first = try {
                from.read()
            } catch (e: IOException) {
                if (size == 0L) -1 else throw e  // some apps cannot read a file that has no content yet
            }
            if (first < 0) 0 else vault.output(copy).use {
                it.write(first)
                1 + from.copyTo(it)
            }
        } ?: 0
    }

    /** Puts [length] bytes from [content] into the file, if they leave [spare] bytes of room. */
    private fun write(content: InputStream, length: Long, spare: Long) = provider { p ->
        // "wt" empties a file that is replaced; plain "w" may keep the end of
        // a longer old one. A few apps only know "w".
        val out: OutputStream = runCatching { p.openAssetFile(uri, "wt")?.createOutputStream() }.getOrNull()
            ?: p.openFile(uri, "w")?.let {
                runCatching { Os.ftruncate(it.fileDescriptor, 0) }  // impossible, and not needed, for a pipe
                ParcelFileDescriptor.AutoCloseOutputStream(it)
            } ?: throw IOException("cannot open the file")
        val fd = (out as? FileOutputStream)?.fd
        out.use {
            try {
                fd?.let { reserve(it, length, spare) }
                content.copyTo(out)
                fd?.let(::sync)
            } catch (t: Throwable) {
                // The app that has the file notes its size when it is closed, and may need some room for that.
                fd?.let { runCatching { Os.ftruncate(it, 0) } }
                throw t
            }
        }
    }

    /**
     * Throws when [length] bytes do not fit. In shared storage Android accepts
     * more than that and drops it later, sometimes without telling anyone.
     */
    private fun reserve(fd: FileDescriptor, length: Long, spare: Long) {
        val free = runCatching {
            Os.fstatvfs(fd).let { if (it.f_blocks > 0) it.f_bavail * it.f_frsize else null }  // no blocks: a pipe to another app
        }.getOrNull()
        if (free != null && free < length + spare) throw IOException("no room for the file")
        try {
            Os.posix_fallocate(fd, 0, length)
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.ENOSPC) throw e  // any other: nothing can be reserved there
        }
    }

    private fun sync(fd: FileDescriptor) {
        try {
            Os.fsync(fd)
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.EINVAL) throw e  // that one means a pipe to another app
        }
    }

    private companion object {
        /** Room that a new file has to leave: with none, Android's own list of downloads cannot take it up. */
        const val SPARE = 1024L * 1024

        /** Takes everything and keeps nothing. */
        val NOWHERE = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit
        }
    }
}
