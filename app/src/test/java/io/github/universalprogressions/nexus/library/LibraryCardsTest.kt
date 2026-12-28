package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.WorkEdge
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class LibraryCardsTest {

    @Test
    fun `a relation tree becomes one card whose members are in DFS order`() {
        val root = work(12175617)
        val a = work(12177412)
        val b = work(12201100)
        val c = work(12201102)
        val deep = work(12132894)
        val edges = listOf(
            WorkEdge(root.id, a.id),
            WorkEdge(root.id, b.id),
            WorkEdge(root.id, c.id),
            WorkEdge(c.id, deep.id),
        )

        val cards = LibraryCards.build(listOf(deep, c, b, a, root), edges)

        assertEquals(1, cards.size)
        val card = cards.single()
        assertTrue(card.isSeries)
        assertEquals(root.id, card.root.id)
        assertEquals(
            listOf(root.id, a.id, b.id, c.id, deep.id),
            card.members.map { it.id },
        )
    }

    @Test
    fun `a single work is a one member card`() {
        val work = work(42)
        val cards = LibraryCards.build(listOf(work), emptyList())

        assertEquals(1, cards.size)
        assertFalse(cards.single().isSeries)
        assertEquals(listOf(work.id), cards.single().members.map { it.id })
    }

    @Test
    fun `cover falls back to the first DFS member with an image when the root has none`() {
        val root = work(1, coverPath = null)
        val a = work(2, coverPath = null)
        val b = work(3, coverPath = "child.jpg")
        val cards = LibraryCards.build(
            listOf(root, a, b),
            listOf(
                WorkEdge(root.id, a.id),
                WorkEdge(root.id, b.id),
            ),
        )

        assertEquals("child.jpg", cards.single().coverPath)
    }

    @Test
    fun `after a missing parent is imported the root and cover move to the new root`() {
        val oldRoot = work(11922367, coverPath = "old.jpg")
        val before = LibraryCards.build(listOf(oldRoot), emptyList()).single()
        assertEquals(oldRoot.id, before.root.id)
        assertEquals("old.jpg", before.coverPath)

        val newRoot = work(12798622, coverPath = "new.jpg")
        val after = LibraryCards.build(
            works = listOf(oldRoot, newRoot),
            edges = listOf(WorkEdge(newRoot.id, oldRoot.id)),
        ).single()

        // 父贴 ID 更大、上传/导入更晚，但补全后它就是树的根。
        assertEquals(newRoot.id, after.root.id)
        assertEquals("new.jpg", after.coverPath)
    }

    @Test
    fun `filtering keeps the whole series and records matched members`() {
        val root = work(1)
        val childA = work(2)
        val childB = work(3)
        val cards = LibraryCards.build(
            listOf(root, childA, childB),
            listOf(
                WorkEdge(root.id, childA.id),
                WorkEdge(root.id, childB.id),
            ),
        )

        val visible = LibraryCards.view(
            cards = cards,
            matchingWorkIds = setOf(childB.id),
            filterActive = true,
            sort = LibrarySort.ADDED_NEWEST,
        )

        assertEquals(1, visible.size)
        assertEquals(setOf(childB.id), visible.single().matchedWorkIds)
        assertEquals(3, visible.single().members.size)
    }

    @Test
    fun `filtering hides a series with no matching member`() {
        val root = work(1)
        val child = work(2)
        val cards = LibraryCards.build(
            listOf(root, child),
            listOf(WorkEdge(root.id, child.id)),
        )

        assertTrue(
            LibraryCards.view(
                cards = cards,
                matchingWorkIds = setOf(work(99).id),
                filterActive = true,
                sort = LibrarySort.ADDED_NEWEST,
            ).isEmpty(),
        )
    }

    @Test
    fun `danbooru sort uses the root post id not the newest member`() {
        val olderSeriesRoot = work(100, createdAt = 10)
        val newerChild = work(500, createdAt = 20)
        val newerSeriesRoot = work(200, createdAt = 30)
        val cards = LibraryCards.build(
            works = listOf(olderSeriesRoot, newerChild, newerSeriesRoot),
            edges = listOf(WorkEdge(olderSeriesRoot.id, newerChild.id)),
        )

        val newest = LibraryCards.view(
            cards, matchingWorkIds = emptySet(), filterActive = false,
            sort = LibrarySort.POST_ID_NEWEST,
        )

        assertEquals(
            listOf(newerSeriesRoot.id, olderSeriesRoot.id),
            newest.map { it.root.id },
        )
    }

    @Test
    fun `added sort uses the latest member import time`() {
        val seriesRoot = work(100, createdAt = 10)
        val newChild = work(101, createdAt = 50)
        val other = work(200, createdAt = 30)
        val cards = LibraryCards.build(
            works = listOf(seriesRoot, newChild, other),
            edges = listOf(WorkEdge(seriesRoot.id, newChild.id)),
        )

        val newest = LibraryCards.view(
            cards, matchingWorkIds = emptySet(), filterActive = false,
            sort = LibrarySort.ADDED_NEWEST,
        )

        assertEquals(listOf(seriesRoot.id, other.id), newest.map { it.root.id })
    }

    @Test
    fun `works without a danbooru post id sort after danbooru works`() {
        val danbooru = work(10)
        val manual = manualWork(1)
        val cards = LibraryCards.build(listOf(manual, danbooru), emptyList())

        val sorted = LibraryCards.view(
            cards, matchingWorkIds = emptySet(), filterActive = false,
            sort = LibrarySort.POST_ID_NEWEST,
        )

        assertEquals(listOf(danbooru.id, manual.id), sorted.map { it.root.id })
    }

    @Test
    fun `no active filter leaves matched members empty`() {
        val root = work(1)
        val cards = LibraryCards.build(listOf(root), emptyList())
        val visible = LibraryCards.view(
            cards, matchingWorkIds = setOf(root.id), filterActive = false,
            sort = LibrarySort.ADDED_NEWEST,
        )

        assertTrue(visible.single().matchedWorkIds.isEmpty())
    }

    private fun work(
        postId: Long,
        createdAt: Long = 0L,
        coverPath: String? = "post-$postId.jpg",
    ): WorkSummary = WorkSummary(
        id = idFor(postId),
        title = "post $postId",
        kind = WorkKind.Standalone,
        createdAt = createdAt,
        memberCount = 1,
        coverPath = coverPath,
        source = WorkSource(site = "danbooru", post = postId.toString()),
    )

    private fun manualWork(seed: Long): WorkSummary = WorkSummary(
        id = idFor(seed + 1_000_000),
        title = "manual $seed",
        kind = WorkKind.Standalone,
        createdAt = 0L,
        memberCount = 1,
        coverPath = null,
    )

    private fun idFor(seed: Long): Id {
        val bytes = ByteBuffer.allocate(Id.SIZE)
            .putLong(seed)
            .putLong(seed xor 0x5A5A5A5A5A5A5A5AL)
            .array()
        return Id(bytes)
    }
}
