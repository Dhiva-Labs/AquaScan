// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core.vault

import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Protects a library key with a key that never leaves the device's secure
 * storage (the Android Keystore). Every [id] has a storage key of its own, so
 * nothing done for one library key can touch another. Both calls may throw
 * when the storage is not working.
 */
interface KeyWrapper {
    fun wrap(id: String, secret: ByteArray): ByteArray
    fun unwrap(id: String, wrapped: ByteArray): ByteArray

    /** Removes the storage key for [id]. Whatever it protects is lost for good. */
    fun delete(id: String)
}

/**
 * The library keys, each in its own wrapped file `<id>.key` in [dir].
 *
 * Documents matter more than tidiness here, so a key that was ever used is
 * never deleted or replaced. If the secure storage cannot open an existing key (some phones
 * lose keys in a system update, others fail for a moment), old documents stay
 * sealed and are tried again later, and new ones get a new key.
 */
class KeyRing(
    private val dir: File,
    private val wrapper: KeyWrapper,
    private val nanoTime: () -> Long = System::nanoTime,
) : KeySource {
    // Keys in use are found without waiting for anything.
    private val open = ConcurrentHashMap<String, LibraryKey>()
    @Volatile private var current: LibraryKey? = null

    /** When a key that did not open, or could not be made, was last tried. */
    private val failed = HashMap<String, Long>()

    override fun current(): LibraryKey? = current ?: synchronized(this) { current ?: choose().also { current = it } }

    /** The newest key that opens; otherwise a new one. */
    private fun choose(): LibraryKey? {
        keyFiles().asReversed().forEach { f -> key(f)?.let { return it } }
        if (justFailed(NEW)) return null
        return runCatching { create() }.getOrElse {
            failed[NEW] = nanoTime()
            null
        }
    }

    override fun find(id: ByteArray): LibraryKey? {
        val name = hex(id)
        return open[name] ?: synchronized(this) { File(dir, "$name$SUFFIX").takeIf { it.isFile }?.let { key(it) } }
    }

    private fun keyFiles(): List<File> =
        dir.listFiles { f -> f.name.matches(NAME) }.orEmpty().sortedWith(compareBy({ it.lastModified() }, { it.name }))

    /** Secure storage that fails is slow, too, and a library asks for every document. */
    private fun justFailed(name: String) = failed[name]?.let { nanoTime() - it < PAUSE_NS } == true

    private fun key(file: File): LibraryKey? {
        val name = file.nameWithoutExtension
        open[name]?.let { return it }
        if (justFailed(name)) return null
        repeat(TRIES) { attempt ->
            runCatching { LibraryKey(unhex(name), wrapper.unwrap(name, file.readBytes())) }.getOrNull()?.let {
                open[name] = it
                return it
            }
            if (attempt < TRIES - 1) Thread.sleep(50L shl attempt)
        }
        failed[name] = nanoTime()
        return null
    }

    private fun create(): LibraryKey {
        val random = SecureRandom()
        val key = LibraryKey(
            ByteArray(SealedFormat.ID).also { random.nextBytes(it) },
            ByteArray(32).also { random.nextBytes(it) },
        )
        val name = hex(key.id)
        val tmp = File(dir, "$name.tmp")
        val file = File(dir, "$name$SUFFIX")
        try {
            val wrapped = wrapper.wrap(name, key.secret)
            // Use a key only after proving that it can be read back from disk.
            check(wrapper.unwrap(name, wrapped).contentEquals(key.secret)) { "the key does not open again" }
            if (dir.mkdirs()) syncFolder(dir.absoluteFile.parentFile)
            FileOutputStream(tmp).use {
                it.write(wrapped)
                it.fd.sync()
            }
            check(moveSafely(tmp, file) && file.readBytes().contentEquals(wrapped)) { "cannot store the key" }
        } catch (t: Throwable) {
            // Nothing was encrypted with it: leave nothing behind.
            tmp.delete()
            file.delete()
            runCatching { wrapper.delete(name) }
            throw t
        }
        open[name] = key
        return key
    }

    private companion object {
        const val SUFFIX = ".key"
        const val TRIES = 4
        const val NEW = ""
        const val PAUSE_NS = 10_000_000_000L
        val NAME = Regex("[0-9a-f]{${2 * SealedFormat.ID}}\\.key")

        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}
