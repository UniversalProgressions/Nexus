package io.github.universalprogressions.nexus.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 查看器的「这一页的文件不在了」提示。
 *
 * 回归：切换 work 时 detail 被重置为加载中，paths 短暂为空；
 * 旧判断只看 path 是否为 null，于是每翻一次 work 都闪一下缺页警告。
 */
class MissingPageWarningTest {

    @Test
    fun `loading work never shows the missing page warning`() {
        assertFalse(missingPageWarningVisible(contentReady = false, paths = emptyList(), page = 0))
        assertFalse(
            missingPageWarningVisible(
                contentReady = false,
                paths = listOf(null, "b.png"),
                page = 0,
            ),
        )
    }

    @Test
    fun `loaded page with a null path shows the warning`() {
        assertTrue(
            missingPageWarningVisible(
                contentReady = true,
                paths = listOf("a.png", null),
                page = 1,
            ),
        )
    }

    @Test
    fun `loaded page with a path does not show the warning`() {
        assertFalse(
            missingPageWarningVisible(
                contentReady = true,
                paths = listOf("a.png", "b.png"),
                page = 0,
            ),
        )
    }

    @Test
    fun `out of range page in a non empty list does not flash while pager settles`() {
        assertFalse(
            missingPageWarningVisible(
                contentReady = true,
                paths = listOf("a.png"),
                page = 1,
            ),
        )
    }

    @Test
    fun `ready work with no pages at all shows the warning`() {
        assertTrue(
            missingPageWarningVisible(
                contentReady = true,
                paths = emptyList(),
                page = 0,
            ),
        )
    }
}
