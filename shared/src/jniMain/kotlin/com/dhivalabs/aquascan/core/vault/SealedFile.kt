// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core.vault

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AquaScan's encrypted file format.
 *
 *     header   "AQV1" | key id (8 bytes) | salt (16 bytes)
 *     chunks   AES-256-GCM of up to 64 KiB each, followed by its 16-byte tag
 *
 * Every file has its own key, HKDF-SHA256(library key, salt), so a nonce can
 * be a plain chunk counter and never repeats under one key. The nonce also
 * marks the last chunk, and the header is authenticated with every chunk:
 * a changed byte, a missing, swapped or repeated chunk and a file cut short
 * are all refused instead of being read as a damaged document. This is the
 * streaming construction of Google Tink (AES-GCM-HKDF), on the platform's own
 * AES, because the app needs nothing else from such a library.
 *
 * Chunks make reading from any position cheap, which resumable uploads need.
 */
internal object SealedFormat {
    val MAGIC = byteArrayOf('A'.code.toByte(), 'Q'.code.toByte(), 'V'.code.toByte(), '1'.code.toByte())
    const val ID = 8
    const val SALT = 16
    const val HEADER = 4 + ID + SALT
    const val CHUNK = 64 * 1024
    const val TAG = 16
    private val INFO = "AquaScan file v1".toByteArray(Charsets.US_ASCII)

    fun fileKey(secret: ByteArray, salt: ByteArray): SecretKeySpec {
        // RFC 5869 with a 32-byte output, which is one HMAC block.
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(secret)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        mac.update(INFO)
        return SecretKeySpec(mac.doFinal(byteArrayOf(1)), "AES")
    }

    fun nonce(chunk: Long, last: Boolean): GCMParameterSpec {
        val n = ByteBuffer.allocate(12).putInt(4, 0).putInt(7, chunk.toInt()).put(11, if (last) 1 else 0)
        return GCMParameterSpec(TAG * 8, n.array())
    }
}

/** A library key: [secret] is 32 random bytes, [id] names it in file headers. */
class LibraryKey(val id: ByteArray, val secret: ByteArray) {
    init {
        require(id.size == SealedFormat.ID && secret.size == 32)
    }
}

/** Where the keys for sealed files come from. */
interface KeySource {
    /** The key for new files, or null when this device cannot keep one safely. */
    fun current(): LibraryKey?

    /** The key with this [id], or null when it is unknown or cannot be opened now. */
    fun find(id: ByteArray): LibraryKey?
}

/** The file is sealed with a key this device does not have or cannot open now. */
class KeyUnavailableException : IOException("The key for this document is not available")

/** The file was changed or cut short after it was written. */
class DamagedFileException(cause: Throwable? = null) : IOException("The document is damaged", cause)

/**
 * Encrypts everything written to it into [out]. Only [close] writes the last
 * chunk, so write to a temporary file and rename it when all went well: after
 * an error the partial file must be thrown away.
 */
class SealedOutputStream(private val out: OutputStream, key: LibraryKey) : OutputStream() {
    private val header: ByteArray
    private val fileKey: SecretKeySpec
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val buf = ByteArray(SealedFormat.CHUNK)
    private var used = 0
    private var chunk = 0L
    private var closed = false

    init {
        val salt = ByteArray(SealedFormat.SALT).also { SecureRandom().nextBytes(it) }
        header = SealedFormat.MAGIC + key.id + salt
        fileKey = SealedFormat.fileKey(key.secret, salt)
        out.write(header)
    }

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (closed) throw IOException("closed")
        var from = off
        var left = len
        while (left > 0) {
            // A full buffer waits until more data comes: it may be the last chunk.
            if (used == buf.size) seal(last = false)
            val n = minOf(left, buf.size - used)
            System.arraycopy(b, from, buf, used, n)
            used += n
            from += n
            left -= n
        }
    }

    private fun seal(last: Boolean) {
        if (chunk > 0xFFFFFFFFL) throw IOException("file too large")
        cipher.init(Cipher.ENCRYPT_MODE, fileKey, SealedFormat.nonce(chunk++, last))
        cipher.updateAAD(header)
        out.write(cipher.doFinal(buf, 0, used))
        used = 0
    }

    override fun flush() = out.flush()

    override fun close() {
        if (closed) return
        closed = true
        out.use {
            seal(last = true)
            it.flush()
        }
        buf.fill(0)
    }
}

/** The readable bytes of a document, at any position. Not thread-safe. */
interface DocumentSource : AutoCloseable {
    val size: Long

    /** Reads up to [len] bytes at [position]; -1 at the end. */
    fun read(position: Long, dst: ByteArray, off: Int, len: Int): Int

    companion object {
        /** Opens [file], sealed or (from before encryption) plain. */
        fun open(file: File, keys: KeySource): DocumentSource {
            val raf = RandomAccessFile(file, "r")
            try {
                val magic = ByteArray(SealedFormat.MAGIC.size)
                val sealed = raf.length() >= magic.size &&
                    raf.readFully(magic).let { magic.contentEquals(SealedFormat.MAGIC) }
                return if (sealed) SealedSource(raf, keys) else PlainSource(raf)
            } catch (t: Throwable) {
                raf.close()
                throw t
            }
        }

        fun isSealed(file: File): Boolean = file.inputStream().use { input -> isSealed { input.read(it) } }

        /** [read] fills the array it gets with the start of the file and returns how much there was. */
        fun isSealed(read: (ByteArray) -> Int): Boolean {
            val start = ByteArray(SealedFormat.MAGIC.size)
            return read(start) == start.size && start.contentEquals(SealedFormat.MAGIC)
        }
    }
}

private class PlainSource(private val raf: RandomAccessFile) : DocumentSource {
    override val size: Long = raf.length()

    override fun read(position: Long, dst: ByteArray, off: Int, len: Int): Int {
        raf.seek(position)
        return raf.read(dst, off, len)
    }

    override fun close() = raf.close()
}

private class SealedSource(private val raf: RandomAccessFile, keys: KeySource) : DocumentSource {
    private val header = ByteArray(SealedFormat.HEADER)
    private val fileKey: SecretKeySpec
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val chunks: Long
    override val size: Long

    // The last chunk that was opened: reads are mostly sequential.
    private var cachedIndex = -1L
    private var cached = ByteArray(0)

    init {
        if (raf.length() < SealedFormat.HEADER) throw DamagedFileException()
        raf.seek(0)
        raf.readFully(header)
        val id = header.copyOfRange(4, 4 + SealedFormat.ID)
        val key = keys.find(id) ?: throw KeyUnavailableException()
        fileKey = SealedFormat.fileKey(key.secret, header.copyOfRange(4 + SealedFormat.ID, SealedFormat.HEADER))
        val body = raf.length() - SealedFormat.HEADER
        val full = (SealedFormat.CHUNK + SealedFormat.TAG).toLong()
        chunks = (body + full - 1) / full
        size = body - chunks * SealedFormat.TAG
        if (chunks < 1 || size < 0) throw DamagedFileException()
        // Opening the last chunk proves the file was not cut short, so [size] is right.
        chunk(chunks - 1)
    }

    private fun chunk(index: Long): ByteArray {
        if (index == cachedIndex) return cached
        val start = SealedFormat.HEADER + index * (SealedFormat.CHUNK + SealedFormat.TAG)
        val sealed = ByteArray(minOf(raf.length() - start, (SealedFormat.CHUNK + SealedFormat.TAG).toLong()).toInt())
        try {
            raf.seek(start)
            raf.readFully(sealed)
            cipher.init(Cipher.DECRYPT_MODE, fileKey, SealedFormat.nonce(index, last = index == chunks - 1))
            cipher.updateAAD(header)
            cached = cipher.doFinal(sealed)
        } catch (e: GeneralSecurityException) {
            throw DamagedFileException(e)
        } catch (e: EOFException) {
            throw DamagedFileException(e)
        }
        cachedIndex = index
        return cached
    }

    override fun read(position: Long, dst: ByteArray, off: Int, len: Int): Int {
        if (position >= size) return -1
        if (len == 0) return 0
        val data = chunk(position / SealedFormat.CHUNK)
        val at = (position % SealedFormat.CHUNK).toInt()
        val n = minOf(len, data.size - at)
        System.arraycopy(data, at, dst, off, n)
        return n
    }

    override fun close() {
        cached.fill(0)
        raf.close()
    }
}

/** Reads a [DocumentSource] from [from] on, up to [limit] bytes; closing it closes the source. */
class SourceInputStream(
    private val source: DocumentSource,
    from: Long = 0,
    limit: Long = Long.MAX_VALUE,
) : InputStream() {
    private var pos = from
    private val end = if (limit >= source.size - from) source.size else from + limit

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (pos >= end) return -1
        val n = source.read(pos, b, off, minOf(len.toLong(), end - pos).toInt())
        if (n > 0) pos += n
        return n
    }

    override fun skip(n: Long): Long {
        val s = n.coerceIn(0, maxOf(0, end - pos))
        pos += s
        return s
    }

    override fun available(): Int = (end - pos).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()

    override fun close() = source.close()
}
