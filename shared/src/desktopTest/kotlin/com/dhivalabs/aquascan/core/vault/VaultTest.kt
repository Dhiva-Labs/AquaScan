// SPDX-License-Identifier: GPL-3.0-or-later
package com.dhivalabs.aquascan.core.vault

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Base64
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

private const val CHUNK = SealedFormat.CHUNK
private const val HEADER = SealedFormat.HEADER
private const val STORED = CHUNK + SealedFormat.TAG

class VaultTest {
    private val dir = File.createTempFile("vault", "").apply { delete(); mkdirs() }
    private val key = LibraryKey(ByteArray(8) { 1 }, ByteArray(32) { it.toByte() })
    private val keys = object : KeySource {
        override fun current() = key
        override fun find(id: ByteArray) = key.takeIf { id.contentEquals(it.id) }
    }

    @AfterTest
    fun clean() {
        dir.deleteRecursively()
    }

    private fun seal(data: ByteArray, name: String = "doc.pdf"): File = File(dir, name).also { f ->
        // Uneven pieces, as a real writer would send them.
        SealedOutputStream(f.outputStream(), key).use { out ->
            var at = 0
            var step = 1
            while (at < data.size) {
                val n = minOf(step, data.size - at)
                out.write(data, at, n)
                at += n
                step = step * 7 % 40_009 + 1
            }
        }
    }

    private fun readAll(f: File) = SourceInputStream(DocumentSource.open(f, keys)).use { it.readBytes() }

    @Test
    fun everySizeAroundAChunkComesBack() {
        for (size in listOf(0, 1, 100, CHUNK - 1, CHUNK, CHUNK + 1, 2 * CHUNK, 3 * CHUNK + 17)) {
            val data = Random(size).nextBytes(size)
            val f = seal(data)
            DocumentSource.open(f, keys).use { assertEquals(size.toLong(), it.size, "size $size") }
            assertContentEquals(data, readAll(f), "size $size")
            assertTrue(DocumentSource.isSealed(f))
        }
    }

    @Test
    fun readsFromAnyPosition() {
        val data = Random(7).nextBytes(3 * CHUNK + 500)
        DocumentSource.open(seal(data), keys).use { s ->
            val r = Random(8)
            repeat(300) {
                val from = r.nextInt(data.size)
                val want = r.nextInt(1, 90_000)
                val got = SourceInputStream(unclosed(s), from.toLong(), want.toLong()).readBytes()
                assertContentEquals(data.copyOfRange(from, minOf(data.size, from + want)), got)
            }
            assertEquals(-1, s.read(data.size.toLong(), ByteArray(1), 0, 1))
        }
    }

    private fun unclosed(s: DocumentSource) = object : DocumentSource by s {
        override fun close() = Unit
    }

    @Test
    fun nothingReadableIsOnDisk() {
        val text = "Aadhaar 1234 5678 9012 ".repeat(4000).toByteArray()
        val raw = String(seal(text).readBytes(), Charsets.ISO_8859_1)
        assertFalse("Aadhaar" in raw || "5678" in raw)
        // The same document twice gives unrelated files.
        val a = seal(text, "a.pdf").readBytes()
        val b = seal(text, "b.pdf").readBytes()
        assertFalse(a.copyOfRange(HEADER, HEADER + 64).contentEquals(b.copyOfRange(HEADER, HEADER + 64)))
    }

    @Test
    fun everyKindOfDamageIsRefused() {
        val data = Random(3).nextBytes(2 * CHUNK + 1000)
        val good = seal(data).readBytes()
        val c0 = good.copyOfRange(HEADER, HEADER + STORED)
        val c1 = good.copyOfRange(HEADER + STORED, HEADER + 2 * STORED)
        val head = good.copyOfRange(0, HEADER)
        val tail = good.copyOfRange(HEADER + 2 * STORED, good.size)
        fun flipped(at: Int) = good.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
        val cases = mapOf(
            "salt changed" to flipped(HEADER - 1),
            "first byte changed" to flipped(HEADER),
            "middle changed" to flipped(HEADER + STORED + 5),
            "tag changed" to flipped(good.size - 1),
            "last byte missing" to good.copyOf(good.size - 1),
            "last chunk missing" to head + c0 + c1,
            "cut in the middle" to good.copyOf(HEADER + STORED + 40),
            "only a header" to head,
            "half a header" to head.copyOf(HEADER - 1),
            "only the first four bytes" to head.copyOf(4),
            "first chunk missing" to head + c1 + tail,
            "chunks swapped" to head + c1 + c0 + tail,
            "chunk repeated" to head + c0 + c0 + tail,
            "bytes added" to good + ByteArray(10),
            "chunk added" to good + c0,
        )
        for ((name, bytes) in cases) {
            val f = File(dir, "bad.pdf").apply { writeBytes(bytes) }
            assertFailsWith<DamagedFileException>(name) { readAll(f) }
        }
    }

    @Test
    fun aFileOfAnotherKeySaysSo() {
        val f = seal("hello".toByteArray())
        val other = object : KeySource {
            override fun current(): LibraryKey? = null
            override fun find(id: ByteArray): LibraryKey? = null
        }
        assertFailsWith<KeyUnavailableException> { DocumentSource.open(f, other) }
    }

    @Test
    fun documentsFromBeforeEncryptionStillOpen() {
        val pdf = "%PDF-1.7 old".toByteArray()
        val f = File(dir, "old.pdf").apply { writeBytes(pdf) }
        assertFalse(DocumentSource.isSealed(f))
        assertContentEquals(pdf, readAll(f))
        val tiny = File(dir, "tiny.pdf").apply { writeBytes(byteArrayOf(1)) }
        assertFalse(DocumentSource.isSealed(tiny))
        assertContentEquals(byteArrayOf(1), readAll(tiny))
    }

    /** Written by a separate implementation (Python's cryptography package): the format must never drift. */
    @Test
    fun theFormatIsStable() {
        val id = ByteArray(8) { (0xa0 + it).toByte() }
        val k = LibraryKey(id, ByteArray(32) { it.toByte() })
        val source = object : KeySource {
            override fun current() = k
            override fun find(id: ByteArray) = k.takeIf { it.id.contentEquals(id) }
        }
        val f = File(dir, "fixture.pdf").apply { writeBytes(Base64.getDecoder().decode(FIXTURE)) }
        assertEquals("hello", String(SourceInputStream(DocumentSource.open(f, source)).use { it.readBytes() }))
    }

    // Vault -------------------------------------------------------------------

    private val noKeys = object : KeySource {
        override fun current(): LibraryKey? = null
        override fun find(id: ByteArray): LibraryKey? = null
    }
    private val scratch = File(dir, "scratch")
    private val vault = Vault(keys, scratch)

    @Test
    fun aSealedCopyIsCompleteAndLeavesNothingElse() {
        val data = Random(1).nextBytes(5 * CHUNK / 2)
        val f = vault.seal { data.inputStream() }
        assertTrue(DocumentSource.isSealed(f))
        assertContentEquals(data, vault.input(f).use { it.readBytes() })
        assertContentEquals(data, vault.read(f))
        assertEquals(listOf(f), scratch.listFiles()!!.toList())
        vault.clearScratch()
        assertTrue(scratch.listFiles()!!.isEmpty())
    }

    @Test
    fun aFailedWriteLeavesNothing() {
        // The source breaks half way.
        assertFailsWith<IOException> {
            vault.seal {
                object : InputStream() {
                    var left = 100_000
                    override fun read(): Int = if (left-- > 0) 7 else throw IOException("gone")
                }
            }
        }
        // The second pass, which checks the copy, sees something else.
        var pass = 0
        assertFailsWith<IOException> { vault.seal { ByteArray(70_000) { pass.toByte() }.also { pass++ }.inputStream() } }
        assertFailsWith<IOException> { vault.seal { ByteArray(70_000 + CHUNK * (pass++ % 2)).inputStream() } }
        assertTrue(scratch.listFiles()!!.isEmpty())
    }

    @Test
    fun withoutAKeyAScanIsStillSaved() {
        val plain = Vault(noKeys, scratch)
        assertFalse(plain.encrypts)
        val f = plain.seal { "%PDF".byteInputStream() }
        assertEquals("%PDF", f.readText())
        assertFalse(plain.sealExisting(f, this))
        // A key works again: the document is sealed in place and keeps its date.
        f.setLastModified(1_600_000_000_000)
        assertTrue(vault.sealExisting(f, this))
        assertTrue(DocumentSource.isSealed(f))
        assertEquals(1_600_000_000_000, f.lastModified())
        assertEquals("%PDF", vault.input(f).use { it.reader().readText() })
        assertFalse(vault.sealExisting(f, this))
        assertEquals(listOf(f), scratch.listFiles()!!.toList())
        assertFalse(vault.sealExisting(File(dir, "missing.pdf"), this))
    }

    @Test
    fun aFinishedFileIsMovedToItsPlace() {
        val from = File(dir, "new").apply { writeText("new") }
        val to = File(dir, "folder").apply { mkdirs() }.let { File(it, "doc") }
        assertTrue(moveSafely(from, to))
        assertEquals("new", to.readText())
        assertFalse(from.exists())
        assertFalse(moveSafely(from, to))
        assertEquals("new", to.readText())
    }

    @Test
    fun aLaterWriterStartsWithTheFirstByte() {
        val f = File(dir, "photo.jpg")
        vault.outputLater(f).close()
        assertFalse(f.exists())
        val data = Random(2).nextBytes(100_000)
        vault.outputLater(f).use { it.write(data) }
        assertTrue(DocumentSource.isSealed(f))
        assertContentEquals(data, vault.input(f).use { it.readBytes() })
    }

    @Test
    fun aDocumentReplacedWhileItIsSealedIsLeftAlone() {
        val f = File(dir, "doc.pdf").apply { writeText("first") }
        val slow = object : KeySource by keys {
            var calls = 0
            override fun current(): LibraryKey {
                if (++calls == 2) f.writeText("second, longer")  // changed after the check, before the swap
                return key
            }
        }
        assertFalse(Vault(slow, scratch).sealExisting(f, this))
        assertEquals("second, longer", f.readText())
        assertTrue(scratch.listFiles()!!.isEmpty())
    }

    // Key ring ----------------------------------------------------------------

    private class FakeWrapper(var broken: Boolean = false, var pad: Byte = 0x5A) : KeyWrapper {
        var calls = 0

        /** The ids that have a key in the secure storage. */
        val ids = HashSet<String>()
        override fun wrap(id: String, secret: ByteArray): ByteArray {
            calls++
            if (broken) error("broken")
            check(ids.add(id)) { "this would replace the key of $id" }
            return xor(secret) + pad
        }
        override fun unwrap(id: String, wrapped: ByteArray): ByteArray {
            calls++
            if (broken || wrapped.last() != pad) error("cannot unwrap")
            return xor(wrapped.copyOf(wrapped.size - 1))
        }
        override fun delete(id: String) = check(ids.remove(id))
        private fun xor(b: ByteArray) = ByteArray(b.size) { (b[it].toInt() xor pad.toInt()).toByte() }
    }

    @Test
    fun theKeyIsKeptAcrossRestarts() {
        val w = FakeWrapper()
        val first = assertNotNull(KeyRing(dir, w).current())
        val again = KeyRing(dir, w)
        assertContentEquals(first.secret, assertNotNull(again.find(first.id)).secret)
        assertContentEquals(first.id, assertNotNull(again.current()).id)
        assertEquals(1, dir.listFiles()!!.size)
        assertEquals(w.ids.toList(), dir.listFiles()!!.map { it.nameWithoutExtension })
        assertFalse(dir.listFiles()!!.single().readBytes().toList().windowed(32).any { it == first.secret.toList() })
    }

    @Test
    fun noKeyWhenTheDeviceCannotKeepOne() {
        val ring = KeyRing(dir, FakeWrapper(broken = true))
        assertNull(ring.current())
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test
    fun aKeyThatCannotBeStoredLeavesNothingBehind() {
        val w = FakeWrapper()
        val inTheWay = File(dir, "file").apply { writeText("x") }
        assertNull(KeyRing(inTheWay, w).current())
        assertTrue(w.calls > 0 && w.ids.isEmpty())
        assertEquals("x", inTheWay.readText())
    }

    @Test
    fun aLostKeyNeverBlocksNewDocumentsOrDeletesAnything() {
        val old = assertNotNull(KeyRing(dir, FakeWrapper(pad = 1)).current())
        // The secure storage was reset: the old key no longer opens.
        val ring = KeyRing(dir, FakeWrapper(pad = 2))
        val new = assertNotNull(ring.current())
        assertFalse(new.id.contentEquals(old.id))
        assertNull(ring.find(old.id))
        assertEquals(2, dir.listFiles()!!.size)
        // It opens again if the storage recovers.
        assertContentEquals(old.secret, assertNotNull(KeyRing(dir, FakeWrapper(pad = 1)).find(old.id)).secret)
    }

    @Test
    fun aMomentaryFailureIsTriedAgain() {
        val good = FakeWrapper()
        val key = assertNotNull(KeyRing(dir, good).current())
        var failures = 2
        val flaky = object : KeyWrapper {
            override fun wrap(id: String, secret: ByteArray) = good.wrap(id, secret)
            override fun unwrap(id: String, wrapped: ByteArray) = if (failures-- > 0) error("busy") else good.unwrap(id, wrapped)
            override fun delete(id: String) = error("a key in use was deleted")
        }
        assertContentEquals(key.id, assertNotNull(KeyRing(dir, flaky).current()).id)
    }

    @Test
    fun aFailingStorageIsLeftAloneForAWhile() {
        val old = assertNotNull(KeyRing(dir, FakeWrapper(pad = 1)).current())
        val w = FakeWrapper(broken = true)
        var now = 0L
        val ring = KeyRing(dir, w) { now }
        assertNull(ring.current())
        val calls = w.calls
        repeat(50) {
            assertNull(ring.current())
            assertNull(ring.find(old.id))
        }
        assertEquals(calls, w.calls)
        // Later it is asked again, and works.
        now += 11_000_000_000
        w.broken = false
        assertNotNull(ring.current())
    }

    private companion object {
        const val FIXTURE = "QVFWMaChoqOkpaanEBESExQVFhcYGRobHB0eH6VEj+LZ/Z+6Vz5OVeZLEbgqTORYtg=="
    }
}
