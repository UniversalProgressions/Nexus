package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.Ownership
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 在库列表里导航 —— `docs/ui.md`「work 之间翻页」。
 *
 * 测的是 [WorkNavigation] 这个**纯函数**，不再复制一份逻辑。
 * `LibraryViewModel.neighbourWork` 只是转调它。
 *
 * 关键契约：
 *
 * 1. 顺序就是**列表顺序**（用户在屏幕上看到的那个）；
 * 2. **到边界返回 null**，不循环；
 * 3. 不在列表里的 work（被筛掉）返回 null。
 */
class NeighbourWorkTest {

    @Test
    fun `next returns the following work`() {
        val works = listOf(work("a"), work("b"), work("c"))

        assertEquals(works[1], WorkNavigation.neighbour(works, works[0].id, +1))
        assertEquals(works[2], WorkNavigation.neighbour(works, works[1].id, +1))
    }

    @Test
    fun `previous returns the preceding work`() {
        val works = listOf(work("a"), work("b"), work("c"))

        assertEquals(works[0], WorkNavigation.neighbour(works, works[1].id, -1))
        assertEquals(works[1], WorkNavigation.neighbour(works, works[2].id, -1))
    }

    @Test
    fun `past the last element returns null`() {
        val works = listOf(work("a"), work("b"))

        assertNull(
            "到末尾应停住，不循环",
            WorkNavigation.neighbour(works, works[1].id, +1),
        )
    }

    @Test
    fun `before the first element returns null`() {
        val works = listOf(work("a"), work("b"))

        assertNull(
            "到开头应停住，不循环",
            WorkNavigation.neighbour(works, works[0].id, -1),
        )
    }

    @Test
    fun `unknown work returns null`() {
        val works = listOf(work("a"), work("b"))

        assertNull(
            "不在列表里（被筛掉）时应返回 null",
            WorkNavigation.neighbour(works, work("zzz").id, +1),
        )
    }

    @Test
    fun `step zero returns null`() {
        val works = listOf(work("a"), work("b"))

        assertNull("step=0 没有“相邻”可言", WorkNavigation.neighbour(works, works[0].id, 0))
    }

    @Test
    fun `single work has no neighbours`() {
        val works = listOf(work("only"))

        assertNull(WorkNavigation.neighbour(works, works[0].id, +1))
        assertNull(WorkNavigation.neighbour(works, works[0].id, -1))
    }

    @Test
    fun `has next and previous reflect boundaries`() {
        val works = listOf(work("a"), work("b"), work("c"))

        assertFalse(WorkNavigation.hasPrevious(works, works[0].id))
        assertTrue(WorkNavigation.hasNext(works, works[0].id))

        assertTrue(WorkNavigation.hasPrevious(works, works[1].id))
        assertTrue(WorkNavigation.hasNext(works, works[1].id))

        assertTrue(WorkNavigation.hasPrevious(works, works[2].id))
        assertFalse(WorkNavigation.hasNext(works, works[2].id))
    }

    @Test
    fun `position is one based`() {
        val works = listOf(work("a"), work("b"), work("c"))

        assertEquals(1 to 3, WorkNavigation.position(works, works[0].id))
        assertEquals(2 to 3, WorkNavigation.position(works, works[1].id))
        assertEquals(3 to 3, WorkNavigation.position(works, works[2].id))
    }

    @Test
    fun `position of unknown work is null`() {
        val works = listOf(work("a"))

        assertNull(WorkNavigation.position(works, work("zzz").id))
    }

    @Test
    fun `empty list has no neighbours and no position`() {
        val id = work("a").id

        assertNull(WorkNavigation.neighbour(emptyList(), id, +1))
        assertNull(WorkNavigation.neighbour(emptyList(), id, -1))
        assertNull(WorkNavigation.position(emptyList(), id))
    }

    /**
     * 空列表时不能误判「到末页了」。
     *
     * 真实 bug：`PageViewerScreen.goTo` 用 `page >= paths.size` 判末页，
     * `paths` 为空时它恒为真（0 >= 0）→ 一碰屏幕就跳到下一个 work。
     * 现在查看器内部直接挡了，这里把「边界判定的语义」也固定下来。
     */
    @Test
    fun `boundary check with empty list is distinguishable`() {
        val works = emptyList<WorkSummary>()
        val id = work("a").id

        // 空列表 → 两侧都没有相邻，而不是“到头了所以随便跳”
        assertFalse(WorkNavigation.hasNext(works, id))
        assertFalse(WorkNavigation.hasPrevious(works, id))
    }

    private fun work(seed: String): WorkSummary {
        val bytes = ByteArray(16) { i -> (seed.hashCode() + i).toByte() }
        return WorkSummary(
            id = Id(bytes),
            title = seed,
            kind = WorkKind.Standalone,
            createdAt = 0L,
            memberCount = 1,
            coverPath = "/x/$seed.jpg",
            ownership = Ownership.Managed,
            layout = WorkLayout.Flat,
        )
    }
}
