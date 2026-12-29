package io.github.universalprogressions.nexus.authors

import io.github.universalprogressions.nexus.model.IdFactory
import org.junit.Assert.assertEquals
import org.junit.Test

class AuthorDetailUiStateTest {

    @Test
    fun `author page keeps danbooru works and pixiv supplements in separate sections`() {
        val danbooru = AuthorWorkItem(IdFactory.random(), "post", AuthorWorkSite.Danbooru, 1, null)
        val pixiv = AuthorWorkItem(IdFactory.random(), "illust", AuthorWorkSite.Pixiv, 2, null)
        val state = AuthorDetailUiState(loading = false, works = listOf(danbooru, pixiv))

        assertEquals(listOf(danbooru), state.danbooruWorks)
        assertEquals(listOf(pixiv), state.pixivWorks)
        assertEquals(emptyList<AuthorWorkItem>(), state.otherWorks)
    }
}
