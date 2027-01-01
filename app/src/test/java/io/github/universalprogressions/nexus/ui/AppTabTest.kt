package io.github.universalprogressions.nexus.ui

import io.github.universalprogressions.nexus.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 底部导航与路由的映射。
 *
 * 这里钉的是**一致性**：标签页 → 路由 → 标签页要能原路返回，
 * 否则会出现「点了某个标签，高亮的却是另一个」。
 */
class AppTabTest {

    @Test
    fun `标签页与路由互为逆映射`() {
        AppTab.entries.forEach { tab ->
            val route = tab.route()
            if (route == null) {
                // 只有「库」是栈底，不额外压栈
                assertEquals(AppTab.Library, tab)
            } else {
                assertEquals("tab -> route -> tab 必须回到自己", tab, tabOf(route))
            }
        }
    }

    @Test
    fun `库是唯一的栈底标签`() {
        assertNull("库不需要压栈", AppTab.Library.route())
        assertTrue(
            "其他标签都必须有路由",
            AppTab.entries.filter { it != AppTab.Library }.all { it.route() != null },
        )
    }

    @Test
    fun `详情与查看器不属于任何标签页`() {
        // 这两个是「从库里钻进去」的屏幕，不该高亮任何标签，
        // 也不该显示底部导航。
        assertNull(tabOf(Route.Detail("abc")))
        assertNull(tabOf(Route.Series("abc")))
        assertNull(tabOf(Route.Viewer("abc", 0)))
    }

    @Test
    fun `库路由带着筛选条件时仍算库标签`() {
        assertEquals(
            AppTab.Library,
            tabOf(Route.Library(tagFilters = listOf("1girl"))),
        )
        assertEquals(AppTab.Library, tabOf(Route.Pools))
        assertEquals(AppTab.Library, tabOf(Route.Assets))
        assertNull(tabOf(Route.PoolDetail("abc")))
    }

    @Test
    fun `采集入口算采集标签`() {
        assertEquals(AppTab.Collect, tabOf(Route.Collect("https://a.com")))
        assertEquals(AppTab.Collect, tabOf(Route.Collect()))
    }

    @Test
    fun `导入的三层都算导入标签`() {
        // 从导入首页钻进具体流程时，底栏必须保持高亮，否则会像「掉出了标签页」
        assertEquals(AppTab.Import, tabOf(Route.ImportHome))
        assertEquals(AppTab.Import, tabOf(Route.Import))
        assertEquals(AppTab.Import, tabOf(Route.DanbooruImport()))
        assertEquals(AppTab.Import, tabOf(Route.DownloadQueue))
    }

    @Test
    fun `容量标签在窄格里可读`() {
        val gb = 1L shl 30
        assertEquals("—", capacityLabel(0))
        assertEquals("128G", capacityLabel(128 * gb))
        assertEquals("5.5G", capacityLabel(5 * gb + gb / 2))
        assertEquals("5G", capacityLabel(5 * gb))
        assertEquals("800M", capacityLabel(800L shl 20))
    }

    // ── 左下角状态格的优先级 ─────────────────────────────────

    @Test
    fun `有后台任务时显示任务数`() {
        val status = statusOf(backgroundTasks = 2, hasAllFilesPermission = true, freeBytes = 128L shl 30)
        assertEquals("任务 2", status.label)
        assertFalse("任务在跑不是告警", status.alert)
    }

    @Test
    fun `任务优先于权限和容量`() {
        // 权限掉了也要先看到「有活要干」—— 两者同时发生时，任务更新更急
        val status = statusOf(backgroundTasks = 1, hasAllFilesPermission = false, freeBytes = 0)
        assertEquals("任务 1", status.label)
    }

    @Test
    fun `没任务且权限掉了时报警`() {
        val status = statusOf(backgroundTasks = 0, hasAllFilesPermission = false, freeBytes = 128L shl 30)
        assertEquals("权限", status.label)
        assertTrue("权限失效必须是告警色", status.alert)
    }

    @Test
    fun `一切正常时显示剩余空间`() {
        val status = statusOf(backgroundTasks = 0, hasAllFilesPermission = true, freeBytes = 128L shl 30)
        assertEquals("128G", status.label)
        assertFalse(status.alert)
    }
}
