package io.github.universalprogressions.nexus.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 「打开查看器时停在哪一页」—— `PageViewerScreen.initialPageFor`。
 *
 * ## 这个测试是为了一个真实 bug 而写的
 *
 * 现象：在详情页的网格里**点第 N 页，打开的永远是第 1 页**。
 *
 * 根因不在这个函数，而在它的调用方式：
 * `rememberPagerState(initialPage = ...)` **只在首次组合时生效**。
 * 而进查看器时 `detail` 还没加载完，`paths` 是空列表：
 *
 * ```
 * 首次组合：paths = [] → initialPage = 0
 * 加载完成：paths = [60 项] → pagerState 仍记着 0
 * ```
 *
 * 修法：在页列表就绪后显式 `scrollToPage(target)`，
 * 而「什么时候该跳、跳到哪」就是这里测的东西。
 */
class InitialPageTest {

    @Test
    fun `empty list has no target page`() {
        // 关键：页列表还没加载完时不能跳 —— 否则会跳到 0 并锁死
        assertNull(initialPageFor(initialIndex = 0, pageCount = 0))
    }

    @Test
    fun `single page always target zero`() {
        assertEquals(0, initialPageFor(initialIndex = 0, pageCount = 1))
        // 越界的 index 也要夹到唯一那一页
        assertEquals(0, initialPageFor(initialIndex = 5, pageCount = 1))
    }

    @Test
    fun `index within range is preserved`() {
        assertEquals(0, initialPageFor(initialIndex = 0, pageCount = 60))
        assertEquals(3, initialPageFor(initialIndex = 3, pageCount = 60))
        assertEquals(59, initialPageFor(initialIndex = 59, pageCount = 60))
    }

    @Test
    fun `index past the end is clamped`() {
        assertEquals(59, initialPageFor(initialIndex = 100, pageCount = 60))
    }

    @Test
    fun `negative index is clamped to first page`() {
        assertEquals(0, initialPageFor(initialIndex = -1, pageCount = 60))
    }
}
