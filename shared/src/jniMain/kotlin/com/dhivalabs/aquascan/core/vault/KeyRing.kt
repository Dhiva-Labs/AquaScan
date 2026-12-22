// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core.vault

import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom

/**
 * Protects a library key with a key that never leaves the device's secure
 * storage (the Android Keystore). Both calls may throw when it is not working.
 */
interface KeyWrapper {
    fun wrap(secret: ByteArray): ByteArray
    fun unwrap(wrapped: ByteArray): ByteArray
}

/**
 * The library keys, each in its own wrapped file `<id>.key` in [dir].
 *
 * Documents matter more than tidiness here, so a key file is never deleted or
 * replaced. If the secure storage cannot open an existing key (some phones
 * lose keys in a system update, others fail for a moment), old documents stay
 * sealed and are tried again next time, and new ones get a new key.
 */
class KeyRing(private val dir: File, private val wrapper: KeyWrapper) : KeySource {
    private val open = LinkedHashMap<String, LibraryKey>()
    private var current: LibraryKey? = null
    private var tried = false

    @Synchronized
    override fun current(): LibraryKey? {
        current?.let { return it }
        if (!tried) {
            tried = true
            keyFiles().forEach { load(it) }
        }
        // The newest key that opens; otherwise a new one.
        current = keyFiles().asReversed().firstNotNullOfOrNull { open[it.nameWithoutExtension] } ?: runCatching { create() }.getOrNull()
        return current
    }

    @Synchronized
    override fun find(id: ByteArray): LibraryKey? {
        val name = hex(id)
        open[name]?.let { return it }
        val file = File(dir, "$name$SUFFIX")
        return if (file.isFile) load(file) else null
    }

    private fun keyFiles(): List<File> =
        dir.listFiles { f -> f.name.matches(NAME) }.orEmpty().sortedWith(compareBy({ it.lastModified() }, { it.name }))

    private fun load(file: File): LibraryKey? {
        repeat(TRIES) { attempt ->
            runCatching { LibraryKey(unhex(file.nameWithoutExtension), wrapper.unwrap(file.readBytes())) }.getOrNull()?.let {
                open[file.nameWithoutExtension] = it
                return it
            }
            if (attempt < TRIES - 1) Thread.sleep(50L shl attempt)
        }
        return null
    }

    private fun create(): LibraryKey {
        val random = SecureRandom()
        val key = LibraryKey(
            ByteArray(SealedFormat.ID).also { random.nextBytes(it) },
            ByteArray(32).also { random.nextBytes(it) },
        )
        val wrapped = wrapper.wrap(key.secret)
        // Use a key only after proving that it can be read back from disk.
        check(wrapper.unwrap(wrapped).contentEquals(key.secret)) { "the key does not open again" }
        dir.mkdirs()
        val name = hex(key.id)
        val tmp = File(dir, "$name.tmp")
        FileOutputStream(tmp).use {
            it.write(wrapped)
            it.fd.sync()
        }
        val file = File(dir, "$name$SUFFIX")
        check(tmp.renameTo(file) && file.readBytes().contentEquals(wrapped)) { "cannot store the key" }
        open[name] = key
        return key
    }

    private companion object {
        const val SUFFIX = ".key"
        const val TRIES = 4
        val NAME = Regex("[0-9a-f]{${2 * SealedFormat.ID}}\\.key")

        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}
