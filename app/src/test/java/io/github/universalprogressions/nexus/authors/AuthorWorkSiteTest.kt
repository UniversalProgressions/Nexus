package io.github.universalprogressions.nexus.authors

import org.junit.Assert.assertEquals
import org.junit.Test

class AuthorWorkSiteTest {

    @Test
    fun `danbooru and pixiv supplements are marked separately`() {
        assertEquals(AuthorWorkSite.Danbooru, authorWorkSite(listOf("danbooru")))
        assertEquals(AuthorWorkSite.Pixiv, authorWorkSite(listOf("pixiv")))
        assertEquals(AuthorWorkSite.Danbooru, authorWorkSite(listOf("pixiv", "danbooru")))
        assertEquals(AuthorWorkSite.Other, authorWorkSite(emptyList()))
        assertEquals(AuthorWorkSite.Other, authorWorkSite(listOf("nhentai")))
    }
}
