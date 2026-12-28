package io.github.universalprogressions.nexus.favorites

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteTextTest {

    @Test
    fun `tag filters become an AND query and ignore blanks and duplicates`() {
        assertEquals(
            "kotobuki_mayuki solo -comic",
            favoriteQueryFromTagFilters(
                listOf("kotobuki_mayuki", " solo ", "", "kotobuki_mayuki", "-comic"),
            ),
        )
    }

    @Test
    fun `simple single tag suggests its name as title but complex queries stay unnamed`() {
        assertEquals("kotobuki_mayuki", suggestedFavoriteTitle(" kotobuki_mayuki "))
        assertEquals("", suggestedFavoriteTitle("kotobuki_mayuki solo"))
        assertEquals("", suggestedFavoriteTitle("-comic"))
        assertEquals("", suggestedFavoriteTitle("(foo or bar)"))
    }

    @Test
    fun `favorite list search matches title or note ignoring case`() {
        assertTrue(favoriteMatchesSearch("Hisako 收藏", "备注里提到 Mayuki", "mayuki"))
        assertTrue(favoriteMatchesSearch("Hisako 收藏", "备注", "hisako"))
        assertTrue(favoriteMatchesSearch("任意", "任意", "   "))
        assertFalse(favoriteMatchesSearch("Hisako", "只写了一些备注", "Mayuki"))
    }
}
