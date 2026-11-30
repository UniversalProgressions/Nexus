package io.github.universalprogressions.nexus.library

import org.junit.Assert.assertEquals
import org.junit.Test

/** 库页顶栏标题。纯字符串拼装，但规则容易被改坏，钉一下。 */
class LibraryTitleTest {

    @Test
    fun `空库只说库`() {
        assertEquals("库", libraryTitle(workCount = 0, tagCount = 0))
        assertEquals("库", libraryTitle(workCount = 0, tagCount = 120))
    }

    @Test
    fun `没有标签时只报作品数`() {
        assertEquals("库 · 9", libraryTitle(workCount = 9, tagCount = 0))
    }

    @Test
    fun `两者都有时都报`() {
        assertEquals("库 · 9 · 128 标签", libraryTitle(workCount = 9, tagCount = 128))
    }
}
