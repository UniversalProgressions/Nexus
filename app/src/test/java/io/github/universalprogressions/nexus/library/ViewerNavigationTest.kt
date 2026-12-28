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
 * 查看器上一项/下一项与位置显示的组合规则（ADR-AND-031 / 034）。
 *
 * 这里覆盖的不只是“卡片相邻”，而是 NexusApp 原来内联在 composable 里的
 * 组合判断：树内 DFS → 树根/末尾回落库卡片 → 无相邻则停住；并且上一张从
 * 目标末尾（最后成员 / 最后一页）进入、下一张从开头进入。
 */
class ViewerNavigationTest {

    @Test
    fun `inside a tree the sequence decides previous and next`() {
        val cards = seriesCards()
        val root = cards[1].members[0].id
        val a = cards[1].members[1].id
        val b = cards[1].members[2].id
        val sequence = listOf(root, a, b)

        assertEquals(ViewerTarget(b, 0), ViewerNavigation.target(a, +1, sequence, cards))
        assertEquals(ViewerTarget(root, 0), ViewerNavigation.target(a, -1, sequence, cards))
    }

    @Test
    fun `from the tree root previous continues to the previous library card`() {
        val cards = seriesCards()
        val previous = cards[0]
        val root = cards[1].members[0].id
        val sequence = cards[1].members.map { it.id }

        assertEquals(
            ViewerTarget(previous.key, 0),
            ViewerNavigation.target(root, -1, sequence, cards),
        )
    }

    @Test
    fun `from the last tree member next continues to the next library card`() {
        val cards = seriesCards()
        val last = cards[1].members.last().id
        val next = cards[2]
        val sequence = cards[1].members.map { it.id }

        assertEquals(
            ViewerTarget(next.key, 0),
            ViewerNavigation.target(last, +1, sequence, cards),
        )
    }

    @Test
    fun `single element or unrelated sequence falls back to library cards`() {
        val cards = seriesCards()
        val first = cards[0]
        val second = cards[1].root
        val unrelated = listOf(cards[2].members.first().id, cards[2].members.last().id)

        // 单元素序列不是“树序列”：应从第一张卡走到第二张卡的根。
        assertEquals(
            ViewerTarget(second.id, 0),
            ViewerNavigation.target(first.key, +1, listOf(first.key), cards),
        )
        // 旧序列不含当前 work，也不能拿它来导航。
        assertEquals(
            ViewerTarget(first.key, 0),
            ViewerNavigation.target(second.id, -1, unrelated, cards),
        )
    }

    @Test
    fun `previous into a series starts at the last member of that series`() {
        val seriesRoot = work(1)
        val a = work(2)
        val b = work(3)
        val current = work(4)
        val cards = LibraryCards.build(
            works = listOf(seriesRoot, a, b, current),
            edges = listOf(
                WorkEdge(seriesRoot.id, a.id),
                WorkEdge(seriesRoot.id, b.id),
            ),
        )

        // 当前在系列后面的单作品；向左翻应进入前一个系列的最后一个成员。
        assertEquals(
            ViewerTarget(workId = b.id, page = 0),
            ViewerNavigation.target(current.id, -1, null, cards),
        )
    }

    @Test
    fun `next into a series starts at its root`() {
        val current = work(1)
        val seriesRoot = work(2)
        val a = work(3)
        val b = work(4)
        val cards = LibraryCards.build(
            works = listOf(current, seriesRoot, a, b),
            edges = listOf(
                WorkEdge(seriesRoot.id, a.id),
                WorkEdge(seriesRoot.id, b.id),
            ),
        )

        assertEquals(
            ViewerTarget(workId = seriesRoot.id, page = 0),
            ViewerNavigation.target(current.id, +1, null, cards),
        )
    }

    @Test
    fun `previous into a multi page work starts on its last page`() {
        val multiPage = work(1, memberCount = 3)
        val current = work(2)
        val cards = LibraryCards.build(listOf(multiPage, current), emptyList())

        assertEquals(
            ViewerTarget(workId = multiPage.id, page = 2),
            ViewerNavigation.target(current.id, -1, null, cards),
        )
    }

    @Test
    fun `isolated work keeps library order and no neighbors stops`() {
        val cards = seriesCards()
        val last = cards.last()
        val first = cards.first()

        assertNull(ViewerNavigation.target(last.members.last().id, +1, null, cards))
        assertNull(ViewerNavigation.target(first.key, -1, null, cards))
        assertNull(ViewerNavigation.target(first.key, 0, null, cards))
        assertNull(ViewerNavigation.target(work(99).id, +1, null, cards))
    }

    @Test
    fun `position reports tree sequence or library card position`() {
        val cards = seriesCards()
        val series = cards[1]
        val root = series.members[0].id
        val a = series.members[1].id
        val b = series.members[2].id
        val sequence = listOf(root, a, b)

        assertEquals(
            ViewerPosition(index = 2, total = 3, isTree = true),
            ViewerNavigation.position(a, sequence, cards),
        )
        assertEquals(
            ViewerPosition(index = 1, total = 3, isTree = false),
            ViewerNavigation.position(cards[0].key, null, cards),
        )
        // 树序列暂不可用时，系列成员显示它所在卡片的位置。
        assertEquals(
            ViewerPosition(index = 2, total = 3, isTree = false),
            ViewerNavigation.position(b, null, cards),
        )
        assertNull(ViewerNavigation.position(work(99).id, null, cards))
    }

    @Test
    fun `active tree sequence rejects missing one element and unrelated sequences`() {
        val cards = seriesCards()
        val root = cards[1].root.id
        val sequence = cards[1].members.map { it.id }

        assertEquals(sequence, ViewerNavigation.activeTreeSequence(root, sequence))
        assertNull(ViewerNavigation.activeTreeSequence(root, null))
        assertNull(ViewerNavigation.activeTreeSequence(root, listOf(root)))
        assertNull(ViewerNavigation.activeTreeSequence(root, listOf(cards[0].key, cards[2].root.id)))
        assertNull(ViewerNavigation.activeTreeSequence(null, sequence))
    }

    /**
     * 三张库卡片：单作品 → 两成员系列 → 单作品。
     * 系列成员的 DFS 顺序是 root → a → b。
     */
    private fun seriesCards(): List<LibraryCard> {
        val prev = work(1)
        val root = work(2)
        val a = work(3)
        val b = work(4)
        val next = work(5)
        return LibraryCards.build(
            works = listOf(prev, root, a, b, next),
            edges = listOf(
                WorkEdge(root.id, a.id),
                WorkEdge(root.id, b.id),
            ),
        )
    }

    private fun work(postId: Long, memberCount: Long = 1): WorkSummary = WorkSummary(
        id = idFor(postId),
        title = "post $postId",
        kind = WorkKind.Standalone,
        createdAt = 0L,
        memberCount = memberCount,
        coverPath = null,
        source = WorkSource(site = "danbooru", post = postId.toString()),
    )

    private fun idFor(seed: Long): Id {
        val bytes = ByteBuffer.allocate(Id.SIZE)
            .putLong(seed)
            .putLong(seed xor 0x2468ACE0L)
            .array()
        return Id(bytes)
    }
}
