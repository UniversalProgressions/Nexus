package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.WorkEdge
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

/**
 * 关系树序列越界后接库卡片。
 *
 * 回归场景：从系列根继续向左、从系列最后一个成员继续向右，
 * 都要能切到库里的上一张/下一张卡片，而不是停在树边界。
 */
class LibraryCardNavigationTest {

    @Test
    fun `last tree member continues to the next library card`() {
        val root = work(1)
        val child = work(2)
        val next = work(3)
        val cards = LibraryCards.build(
            works = listOf(root, child, next),
            edges = listOf(WorkEdge(root.id, child.id)),
        )

        assertEquals(
            next.id,
            WorkNavigation.neighbourCard(cards, child.id, +1)?.root?.id,
        )
    }

    @Test
    fun `tree root continues to the previous library card`() {
        val previous = work(1)
        val root = work(2)
        val child = work(3)
        val cards = LibraryCards.build(
            works = listOf(previous, root, child),
            edges = listOf(WorkEdge(root.id, child.id)),
        )

        assertEquals(
            previous.id,
            WorkNavigation.neighbourCard(cards, root.id, -1)?.root?.id,
        )
    }

    @Test
    fun `card position resolves a series member to its card`() {
        val previous = work(1)
        val root = work(2)
        val child = work(3)
        val next = work(4)
        val cards = LibraryCards.build(
            works = listOf(previous, root, child, next),
            edges = listOf(WorkEdge(root.id, child.id)),
        )

        assertEquals(2 to 3, WorkNavigation.cardPosition(cards, child.id))
        assertEquals(2 to 3, WorkNavigation.cardPosition(cards, root.id))
        assertEquals(1 to 3, WorkNavigation.cardPosition(cards, previous.id))
    }

    @Test
    fun `boundaries and unknown works return null`() {
        val first = work(1)
        val last = work(2)
        val cards = LibraryCards.build(listOf(first, last), emptyList())

        assertNull(WorkNavigation.neighbourCard(cards, first.id, -1))
        assertNull(WorkNavigation.neighbourCard(cards, last.id, +1))
        assertNull(WorkNavigation.neighbourCard(cards, first.id, 0))
        assertNull(WorkNavigation.neighbourCard(cards, work(99).id, +1))
        assertNull(WorkNavigation.cardPosition(cards, work(99).id))
    }

    private fun work(postId: Long): WorkSummary = WorkSummary(
        id = idFor(postId),
        title = "post $postId",
        kind = WorkKind.Standalone,
        createdAt = 0L,
        memberCount = 1,
        coverPath = null,
        source = WorkSource(site = "danbooru", post = postId.toString()),
    )

    private fun idFor(seed: Long): Id {
        val bytes = ByteBuffer.allocate(Id.SIZE)
            .putLong(seed)
            .putLong(seed xor 0x13579BDFL)
            .array()
        return Id(bytes)
    }
}
