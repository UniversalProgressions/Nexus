package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.database.AssetLibrarySummary
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkSource
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Test

class PoolMemberSortTest {

    private val a = asset(1)
    private val b = asset(2)
    private val bare = asset(3, indexedAt = 20L)
    private val e = asset(4)
    private val poolOrder = listOf(a, b, bare, e)

    private val works = mapOf(
        a.id to work(1, postId = 100L, createdAt = 10L),
        b.id to work(2, postId = 300L, createdAt = 30L),
        e.id to work(4, postId = 200L, createdAt = 5L),
    )

    @Test
    fun `pool order is the default and keeps the ordered collection untouched`() {
        assertEquals(
            poolOrder,
            sortPoolMembers(poolOrder, works, PoolMemberSort.POOL_ORDER),
        )
    }

    @Test
    fun `added time sorts by Work created time and falls back to asset indexed time`() {
        assertEquals(
            listOf(b, bare, a, e),
            sortPoolMembers(poolOrder, works, PoolMemberSort.ADDED_NEWEST),
        )
        assertEquals(
            listOf(e, a, bare, b),
            sortPoolMembers(poolOrder, works, PoolMemberSort.ADDED_OLDEST),
        )
    }

    @Test
    fun `Danbooru post id sorts both directions and leaves non-Danbooru members last`() {
        assertEquals(
            listOf(b, e, a, bare),
            sortPoolMembers(poolOrder, works, PoolMemberSort.POST_ID_NEWEST),
        )
        assertEquals(
            listOf(a, e, b, bare),
            sortPoolMembers(poolOrder, works, PoolMemberSort.POST_ID_OLDEST),
        )
    }

    @Test
    fun `equal sort keys keep the original pool order`() {
        val x = asset(10)
        val y = asset(11)
        val members = listOf(x, y)
        val sameTime = mapOf(
            x.id to work(10, postId = 1L, createdAt = 10L),
            y.id to work(11, postId = 1L, createdAt = 10L),
        )
        assertEquals(
            listOf(x, y),
            sortPoolMembers(members, sameTime, PoolMemberSort.ADDED_NEWEST),
        )
        assertEquals(
            listOf(x, y),
            sortPoolMembers(members, sameTime, PoolMemberSort.POST_ID_NEWEST),
        )
    }

    private fun asset(seed: Long, indexedAt: Long = 999L): AssetLibrarySummary =
        AssetLibrarySummary(
            id = idFor(seed),
            contentHashHex = seed.toString().padStart(64, '0'),
            indexedAt = indexedAt,
            byteSize = 1L,
            mediaKind = MediaKind.Image,
            fileSourceSite = "danbooru",
            path = "a$seed.jpg",
            workCount = 1L,
            poolCount = 1L,
        )

    private fun work(
        seed: Long,
        postId: Long,
        createdAt: Long,
    ): WorkSummary = WorkSummary(
        id = idFor(seed),
        title = "work $seed",
        kind = WorkKind.Standalone,
        createdAt = createdAt,
        memberCount = 1L,
        coverPath = "a$seed.jpg",
        source = WorkSource(site = "danbooru", post = postId.toString()),
    )

    private fun idFor(seed: Long): Id {
        val bytes = ByteBuffer.allocate(Id.SIZE)
            .putLong(seed)
            .putLong(seed xor 0x5A5A5A5A5A5A5A5AL)
            .array()
        return Id(bytes)
    }
}
