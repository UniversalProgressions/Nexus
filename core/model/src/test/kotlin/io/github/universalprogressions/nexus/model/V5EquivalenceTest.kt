package io.github.universalprogressions.nexus.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.security.MessageDigest
import java.util.UUID

/**
 * 验证手写的 v5 实现正确，并钉住「它不是 JDK 的 `nameUUIDFromBytes`」这件事。
 *
 * ## 背景
 *
 * `UUID.nameUUIDFromBytes` 名字里没写版本，实际上是 **v3（MD5）**。
 * 早期实现用了它，所以当时产出的 ID 是 v3。改成真正的 v5（SHA-1）后
 * 所有 tag ID 会变 —— 这是刻意接受的：项目尚未发布，没有存量用户数据。
 *
 * 这条测试的作用是防止有人以后「顺手改回 `nameUUIDFromBytes`」，
 * 那会静默把所有 tag ID 换成另一套。
 */
class V5EquivalenceTest {

    /** 朴素参照：完全照抄 RFC 4122 v5 算法，不做任何优化。 */
    private fun naiveV5(input: String): UUID {
        val hash = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        hash[6] = ((hash[6].toInt() and 0x0F) or 0x50).toByte()
        hash[8] = ((hash[8].toInt() and 0x3F) or 0x80).toByte()
        var msb = 0L
        var lsb = 0L
        for (i in 0..7) msb = (msb shl 8) or (hash[i].toLong() and 0xff)
        for (i in 8..15) lsb = (lsb shl 8) or (hash[i].toLong() and 0xff)
        return UUID(msb, lsb)
    }

    @Test
    fun `optimized implementation matches the naive reference`() {
        listOf("1girl", "highres", "solo", "blue_eyes", "don't_say_lazy", "口").forEach { name ->
            val normalized = IdFactory.normalizeTagName(name)
            val expected = naiveV5("nexus:tag:$normalized")

            assertEquals("mismatch for $name", expected, IdFactory.forTagNameUuid(name))
        }
    }

    @Test
    fun `jdk helper is v3 and must not be used`() {
        val input = "nexus:tag:1girl"

        val jdkUuid = UUID.nameUUIDFromBytes(input.toByteArray())
        val ours = IdFactory.forTagNameUuid("1girl")

        assertEquals("nameUUIDFromBytes produces v3", 3, jdkUuid.version())
        assertEquals("we produce v5", 5, ours.version())
        assertNotEquals("must not silently follow the jdk helper", jdkUuid, ours)
    }

    @Test
    fun `output version and variant are correct`() {
        listOf("1girl", "highres", "solo", "blue_eyes", "don't_say_lazy").forEach { name ->
            val uuid = IdFactory.forTagNameUuid(name)

            assertEquals("version must be 5 for $name", 5, uuid.version())
            assertEquals("variant must be RFC 4122 for $name", 2, uuid.variant())
        }
    }

    @Test
    fun `byte form matches the uuid form`() {
        val uuid = IdFactory.forTagNameUuid("1girl")
        val id = IdFactory.forTagName("1girl")

        val expected = java.nio.ByteBuffer.allocate(16)
            .putLong(uuid.mostSignificantBits)
            .putLong(uuid.leastSignificantBits)
            .array()

        assertArrayEquals(expected, id.toByteArray())
    }

    @Test
    fun `normalization is applied before hashing`() {
        assertEquals(
            IdFactory.forTagNameUuid("1girl"),
            IdFactory.forTagNameUuid("  1Girl  "),
        )
    }
}
