package io.github.universalprogressions.nexus.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdTest {

    // ---------------------------------------------------------------- Id

    @Test
    fun `id rejects wrong length`() {
        assertTrue(runCatching { Id(ByteArray(15)) }.isFailure)
    }

    @Test
    fun `id equality is by content not reference`() {
        val a = Id(ByteArray(16) { it.toByte() })
        val b = Id(ByteArray(16) { it.toByte() })

        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, Id(ByteArray(16) { (it + 1).toByte() }))
    }

    @Test
    fun `id defensively copies its input`() {
        val source = ByteArray(16) { it.toByte() }
        val id = Id(source)

        source[0] = 99

        assertEquals(0.toByte(), id.toByteArray()[0])
    }

    @Test
    fun `id compares equal when contents match`() {
        // 两个全零 Id 内容相同，应当相等 —— 长度已经在构造器里强制为 16
        assertEquals(Id(ByteArray(16)), Id(ByteArray(16)))
    }

    @Test
    fun `id uuid string round trips`() {
        val original = IdFactory.random()
        val reparsed = Id.fromUuidString(original.asUuidString())

        assertArrayEquals(original.toByteArray(), reparsed?.toByteArray())
    }

    @Test
    fun `id from bad uuid string returns null`() {
        assertNull(Id.fromUuidString("not-a-uuid"))
    }

    @Test
    fun `random ids differ`() {
        assertNotEquals(IdFactory.random(), IdFactory.random())
    }

    // ---------------------------------------------------------------- tag ids

    @Test
    fun `tag id is deterministic for the same name`() {
        assertEquals(IdFactory.forTagName("1girl"), IdFactory.forTagName("1girl"))
    }

    @Test
    fun `tag id normalizes case and separators`() {
        val a = IdFactory.forTagName("Blue Eyes")
        val b = IdFactory.forTagName("blue_eyes")
        val c = IdFactory.forTagName("  BLUE   EYES  ")

        assertEquals(a, b)
        assertEquals(a, c)
    }

    @Test
    fun `different names produce different ids`() {
        assertNotEquals(IdFactory.forTagName("1girl"), IdFactory.forTagName("1boy"))
    }

    @Test
    fun `tag id is stable across runs`() {
        // 固定值：如果哪天改了生成算法，这个断言会挂。
        // 改了算法就必须同时接受「tagging 引用全断」的后果。
        val id = IdFactory.forTagName("1girl")

        assertEquals(16, id.toByteArray().size)
        assertEquals(FROZEN_TAG_ID, id.asUuidString())
    }

    // ---------------------------------------------------------------- hashes

    @Test
    fun `content hash hex round trips`() {
        val bytes = ByteArray(32) { (it * 7).toByte() }

        val restored = ContentHash.fromHex(ContentHash(bytes).toHex())

        assertArrayEquals(bytes, restored?.toByteArray())
    }

    @Test
    fun `content hash hex is lowercase and fixed width`() {
        val hex = ContentHash(ByteArray(32) { 0x0A }).toHex()

        assertEquals(64, hex.length)
        assertTrue(hex.all { it in "0123456789abcdef" })
    }

    @Test
    fun `content hash rejects bad hex`() {
        assertNull(ContentHash.fromHex("zz"))
        assertNull(ContentHash.fromHex("a".repeat(63)))
        assertNull(ContentHash.fromHex("g".repeat(64)))
    }

    @Test
    fun `content hash rejects wrong length`() {
        assertTrue(runCatching { ContentHash(ByteArray(16)) }.isFailure)
    }

    @Test
    fun `content hash equality is by content`() {
        val a = ContentHash(ByteArray(32) { it.toByte() })
        val b = ContentHash(ByteArray(32) { it.toByte() })

        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
    }

    private companion object {
        /** 冻结值，见 `tag id is stable across runs`。 */
        const val FROZEN_TAG_ID = "6e2df117-b58e-5534-a928-a42c15542eab"
    }
}
