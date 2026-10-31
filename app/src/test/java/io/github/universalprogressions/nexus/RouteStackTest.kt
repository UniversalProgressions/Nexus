package io.github.universalprogressions.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 路由栈的行为与序列化。
 *
 * 这些是纯逻辑，不需要 Android —— 放在 `src/test` 里用 JVM 跑。
 */
class RouteStackTest {

    // ---------------------------------------------------------------- 栈操作

    @Test
    fun `root cannot go back`() {
        assertFalse(RouteStack.ROOT.canGoBack)
    }

    @Test
    fun `push makes it possible to go back`() {
        val stack = RouteStack.ROOT.push(Route.Detail("abc"))

        assertTrue(stack.canGoBack)
        assertEquals(Route.Detail("abc"), stack.current)
    }

    @Test
    fun `pop from root returns null`() {
        assertNull("popping the root means exit, not a new stack", RouteStack.ROOT.pop())
    }

    @Test
    fun `pop returns to the previous screen`() {
        val stack = RouteStack.ROOT
            .push(Route.Detail("abc"))
            .push(Route.Library(tagFilters = listOf("1girl")))

        val popped = stack.pop()!!

        assertEquals(Route.Detail("abc"), popped.current)
        assertTrue(popped.canGoBack)
    }

    @Test
    fun `replaceTop does not add a level`() {
        // 栈：[库, 详情, 筛选后的库]
        val stack = RouteStack.ROOT
            .push(Route.Detail("abc"))
            .push(Route.Library(tagFilters = listOf("1girl")))

        val replaced = stack.replaceTop(Route.Library())

        assertEquals("depth unchanged", stack.entries.size, replaced.entries.size)
        assertEquals(Route.Library(), replaced.current)
        // 换筛选后返回仍然回到详情，不用连按两次
        assertEquals(Route.Detail("abc"), replaced.pop()!!.current)
    }

    @Test
    fun `resetToRoot keeps only the first entry`() {
        val stack = RouteStack.ROOT
            .push(Route.Import)
            .push(Route.Detail("abc"))

        val reset = stack.resetToRoot()

        assertEquals(1, reset.entries.size)
        assertEquals(Route.Library(), reset.current)
        assertFalse(reset.canGoBack)
    }

    // ---------------------------------------------------------------- 编码

    @Test
    fun `round trips a single route`() {
        val stack = RouteStack.ROOT
        assertEquals(stack, RouteStack.decode(stack.encode()))
    }

    @Test
    fun `round trips a deep stack`() {
        val stack = RouteStack(
            listOf(
                Route.Library(),
                Route.Detail("0a65f8f3-3000-4201-8994-dd48a19b6f46"),
                Route.Viewer(3),
                Route.Library(tagFilters = listOf("big breasts")),
                Route.Import,
            ),
        )

        assertEquals(stack, RouteStack.decode(stack.encode()))
    }

    @Test
    fun `filter with spaces survives encoding`() {
        val stack = RouteStack(listOf(Route.Library(tagFilters = listOf("big breasts"))))

        assertEquals(
            listOf("big breasts"),
            (RouteStack.decode(stack.encode()).current as Route.Library).tagFilters,
        )
    }

    @Test
    fun `multiple filters survive encoding in order`() {
        val tags = listOf("big breasts", "sole female", "dark skin")
        val stack = RouteStack(listOf(Route.Library(tagFilters = tags)))

        assertEquals(
            tags,
            (RouteStack.decode(stack.encode()).current as Route.Library).tagFilters,
        )
    }

    @Test
    fun `tag names containing commas do not break encoding`() {
        // nhentai 的标签里可能出现逗号、引号、颜文字 ——
        // 所以分隔符不能用逗号
        val tags = listOf("a,b", "c\"d", ":}")
        val stack = RouteStack(listOf(Route.Library(tagFilters = tags)))

        assertEquals(
            tags,
            (RouteStack.decode(stack.encode()).current as Route.Library).tagFilters,
        )
    }

    @Test
    fun `empty filter decodes as empty list`() {
        val stack = RouteStack(listOf(Route.Library(tagFilters = emptyList())))

        val restored = RouteStack.decode(stack.encode()).current as Route.Library

        assertTrue("no filter must decode as an empty list", restored.tagFilters.isEmpty())
    }

    // ---------------------------------------------------------------- 容错

    @Test
    fun `blank input falls back to root`() {
        assertEquals(RouteStack.ROOT, RouteStack.decode(""))
        assertEquals(RouteStack.ROOT, RouteStack.decode("   "))
    }

    @Test
    fun `unrecognised entries are dropped`() {
        val decoded = RouteStack.decode("library:\ngarbage\ndetail:abc")

        assertEquals("only the valid ones survive", 2, decoded.entries.size)
        assertEquals(Route.Detail("abc"), decoded.current)
    }

    @Test
    fun `all garbage falls back to root`() {
        assertEquals(RouteStack.ROOT, RouteStack.decode("garbage\nalso-garbage"))
    }

    @Test
    fun `detail with empty id is dropped`() {
        val decoded = RouteStack.decode("library:\ndetail:")

        assertEquals("empty work id is not a valid route", 1, decoded.entries.size)
        assertEquals(Route.Library(), decoded.current)
    }

    @Test
    fun `viewer with non numeric page is dropped`() {
        val decoded = RouteStack.decode("library:\nviewer:abc")

        assertEquals(1, decoded.entries.size)
    }

    // ---------------------------------------------------------------- 场景

    @Test
    fun `tag navigation returns to the work it came from`() {
        // 详情 → 点标签 → 筛选后的库 → 返回 → 详情
        val atDetail = RouteStack.ROOT.push(Route.Detail("abc"))
        val atFilteredLibrary = atDetail.push(Route.Library(tagFilters = listOf("1girl")))

        val back = atFilteredLibrary.pop()!!

        assertEquals("back should land on the work, not exit", Route.Detail("abc"), back.current)
    }

    @Test
    fun `viewer returns to detail`() {
        val stack = RouteStack.ROOT
            .push(Route.Detail("abc"))
            .push(Route.Viewer(0))

        assertEquals(Route.Detail("abc"), stack.pop()!!.current)
    }
}
