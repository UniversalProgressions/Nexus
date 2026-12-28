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
 * 查看器的 Danbooru 关系树顺序。
 *
 * 规则（2026-12-19 确认）：
 * - 父永远在子前，与 post ID 大小无关；
 * - 同一父的 children 按 post ID 升序（站点上传顺序）；
 * - 整棵树 DFS 先序。
 */
class DanbooruTreeOrderTest {

    @Test
    fun `parent comes first even when its post id is newer than the child`() {
        // 真实例子：父 12798622（2026-12-19）是子 11922367（2026-08-04）的新版本。
        val parent = work(12798622)
        val child = work(11922367)
        val works = listOf(parent, child)
        val edges = listOf(WorkEdge(parent.id, child.id))

        assertEquals(
            listOf(parent.id, child.id),
            DanbooruTreeOrder.sequence(parent.id, works, edges),
        )
        // 从子贴打开，也用同一棵树的固定顺序。
        assertEquals(
            listOf(parent.id, child.id),
            DanbooruTreeOrder.sequence(child.id, works, edges),
        )
    }

    @Test
    fun `children follow upload order and subtree is contiguous`() {
        val root = work(12175617)
        val childA = work(12177412)
        val childB = work(12201100)
        val childC = work(12201102)
        val grandchild = work(12132894)
        val works = listOf(root, childA, childB, childC, grandchild)
        val edges = listOf(
            WorkEdge(root.id, childA.id),
            WorkEdge(root.id, childB.id),
            WorkEdge(root.id, childC.id),
            WorkEdge(childC.id, grandchild.id),
        )

        val expected = listOf(root.id, childA.id, childB.id, childC.id, grandchild.id)
        assertEquals(expected, DanbooruTreeOrder.sequence(root.id, works, edges))
        assertEquals(expected, DanbooruTreeOrder.sequence(grandchild.id, works, edges))
    }

    @Test
    fun `preorder keeps a child's subtree before the next sibling`() {
        // 分叉树：根 1 有两个 child 2、3；2 有 child 4。
        // DFS 先序 = 1,2,4,3；BFS 会是 1,2,3,4。
        val root = work(1)
        val a = work(2)
        val b = work(3)
        val deep = work(4)
        val works = listOf(root, a, b, deep)
        val edges = listOf(
            WorkEdge(root.id, a.id),
            WorkEdge(root.id, b.id),
            WorkEdge(a.id, deep.id),
        )

        assertEquals(
            listOf(root.id, a.id, deep.id, b.id),
            DanbooruTreeOrder.sequence(root.id, works, edges),
        )
    }

    @Test
    fun `post ids are compared numerically not as strings`() {
        val root = work(1)
        val nine = work(9)
        val ten = work(10)
        val works = listOf(root, ten, nine)
        val edges = listOf(
            WorkEdge(root.id, ten.id),
            WorkEdge(root.id, nine.id),
        )

        // 字符串排序会把 "10" 排在 "9" 前；按上传顺序应当是 9 先。
        assertEquals(
            listOf(root.id, nine.id, ten.id),
            DanbooruTreeOrder.sequence(root.id, works, edges),
        )
    }

    @Test
    fun `edges to missing local ancestors are ignored`() {
        val current = work(10)
        val missingParent = work(99)
        val works = listOf(current)
        val edges = listOf(WorkEdge(missingParent.id, current.id))

        assertEquals(
            listOf(current.id),
            DanbooruTreeOrder.sequence(current.id, works, edges),
        )
    }

    @Test
    fun `isolated work is a one element sequence`() {
        val only = work(5)

        assertEquals(
            listOf(only.id),
            DanbooruTreeOrder.sequence(only.id, listOf(only), emptyList()),
        )
    }

    @Test
    fun `unknown work returns null`() {
        val known = work(1)

        assertNull(DanbooruTreeOrder.sequence(work(2).id, listOf(known), emptyList()))
    }

    @Test
    fun `cycle does not hang or duplicate nodes`() {
        val a = work(1)
        val b = work(2)
        val works = listOf(a, b)
        val edges = listOf(WorkEdge(a.id, b.id), WorkEdge(b.id, a.id))

        val sequence = DanbooruTreeOrder.sequence(a.id, works, edges)
        assertEquals(listOf(a.id, b.id), sequence)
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

    private fun idFor(postId: Long): Id {
        val bytes = ByteBuffer.allocate(Id.SIZE)
            .putLong(postId)
            .putLong(postId xor 0x5DEECE66DL)
            .array()
        return Id(bytes)
    }
}
