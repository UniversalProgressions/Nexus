package io.github.universalprogressions.nexus.hashing

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class Sha256HasherTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val hasher = Sha256Hasher()

    /** 独立参照实现：用最简单的 read 循环，不共享被测代码的任何逻辑。 */
    private fun referenceHash(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
            "%02x".format(it)
        }

    private fun File.writeBytesAndReturn(bytes: ByteArray): File = apply { writeBytes(bytes) }

    // ---------------------------------------------------------------- 正确性

    @Test
    fun `empty file hashes to the known sha256 of empty input`() = runTest {
        val file = tempFolder.newFile("empty").apply { writeBytes(ByteArray(0)) }

        val hash = hasher.hash(file)

        // 空输入的 SHA-256 是固定值，可脱离任何实现验证
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            hash.toHex(),
        )
    }

    @Test
    fun `matches the jdk reference for random content`() = runTest {
        val bytes = ByteArray(100_000) { (it * 31 % 256).toByte() }
        val file = tempFolder.newFile("random").writeBytesAndReturn(bytes)

        assertEquals(referenceHash(file), hasher.hash(file).toHex())
    }

    @Test
    fun `handles content larger than the buffer`() = runTest {
        // 故意超过默认 1 MiB 缓冲，验证分块读取正确
        val bytes = ByteArray((Sha256Hasher.DEFAULT_BUFFER_SIZE * 2) + 1234) { (it % 251).toByte() }
        val file = tempFolder.newFile("large").writeBytesAndReturn(bytes)

        assertEquals(referenceHash(file), hasher.hash(file).toHex())
    }

    @Test
    fun `handles content exactly one buffer long`() = runTest {
        val bytes = ByteArray(Sha256Hasher.DEFAULT_BUFFER_SIZE) { (it % 249).toByte() }
        val file = tempFolder.newFile("exact").writeBytesAndReturn(bytes)

        assertEquals(referenceHash(file), hasher.hash(file).toHex())
    }

    @Test
    fun `identical content produces identical hash`() = runTest {
        val bytes = ByteArray(5000) { (it * 3).toByte() }
        val a = tempFolder.newFile("a").writeBytesAndReturn(bytes)
        val b = tempFolder.newFile("b").writeBytesAndReturn(bytes.copyOf())

        assertEquals(hasher.hash(a), hasher.hash(b))
    }

    @Test
    fun `one byte difference changes the hash`() = runTest {
        val a = tempFolder.newFile("x").writeBytesAndReturn(ByteArray(1000) { 0 })
        val b = tempFolder.newFile("y").writeBytesAndReturn(
            ByteArray(1000) { 0 }.also { it[999] = 1 },
        )

        assertTrue(hasher.hash(a) != hasher.hash(b))
    }

    @Test
    fun `custom buffer size still produces the correct hash`() = runTest {
        val bytes = ByteArray(10_000) { (it % 253).toByte() }
        val file = tempFolder.newFile("small-buffer").writeBytesAndReturn(bytes)

        val tiny = Sha256Hasher(bufferSize = 64)

        assertEquals(referenceHash(file), tiny.hash(file).toHex())
    }

    // ---------------------------------------------------------------- 进度

    @Test
    fun `reports progress up to the file size`() = runTest {
        val size = 300_000
        val file = tempFolder.newFile("progress")
            .writeBytesAndReturn(ByteArray(size) { (it % 251).toByte() })

        val events = mutableListOf<Pair<Long, Long>>()
        hasher.hash(file) { read, total -> events += read to total }

        assertTrue("should emit progress", events.isNotEmpty())
        assertEquals(0L, events.first().first)
        assertEquals(size.toLong(), events.first().second)
        assertEquals(size.toLong(), events.last().first)
    }

    @Test
    fun `empty file reports zero progress`() = runTest {
        val file = tempFolder.newFile("empty-progress").apply { writeBytes(ByteArray(0)) }

        val events = mutableListOf<Pair<Long, Long>>()
        hasher.hash(file) { read, total -> events += read to total }

        assertEquals(0L, events.first().first)
        assertEquals(0L, events.first().second)
    }

    // ---------------------------------------------------------------- 错误

    @Test(expected = java.io.IOException::class)
    fun `missing file throws`() = runTest {
        hasher.hash(File(tempFolder.root, "does-not-exist"))
    }

    // ---------------------------------------------------------------- 批量

    @Test
    fun `batch hashes every file`() = runTest {
        val files = (1..5).map { i ->
            tempFolder.newFile("f$i").writeBytesAndReturn(ByteArray(1000) { i.toByte() })
        }

        val result = hasher.hashAll(files)

        assertEquals(5, result.succeeded)
        assertEquals(0, result.failed)
        files.forEach { assertEquals(referenceHash(it), result.hashes[it]?.toHex()) }
    }

    @Test
    fun `batch keeps going when one file disappears`() = runTest {
        val good = tempFolder.newFile("good").writeBytesAndReturn(ByteArray(100) { 7 })
        val missing = File(tempFolder.root, "missing")
        val alsoGood = tempFolder.newFile("also-good").writeBytesAndReturn(ByteArray(100) { 9 })

        val result = hasher.hashAll(listOf(good, missing, alsoGood))

        assertEquals("both readable files must succeed", 2, result.succeeded)
        assertEquals("the missing one must be reported", 1, result.failed)
        assertEquals(HashError.Reason.NotFound, result.errors.single().reason)
        assertEquals(missing, result.errors.single().file)
    }

    @Test
    fun `empty batch returns empty result`() = runTest {
        val result = hasher.hashAll(emptyList())

        assertEquals(0, result.succeeded)
        assertEquals(0, result.failed)
    }

    @Test
    fun `batch with concurrency of one still works`() = runTest {
        val files = (1..3).map { i ->
            tempFolder.newFile("c$i").writeBytesAndReturn(ByteArray(500) { i.toByte() })
        }

        val result = hasher.hashAll(files, concurrency = 1)

        assertEquals(3, result.succeeded)
        files.forEach { assertEquals(referenceHash(it), result.hashes[it]?.toHex()) }
    }
}
