package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.ehentai.EhentaiGallery
import io.github.universalprogressions.nexus.ehentai.EhentaiPage
import io.github.universalprogressions.nexus.ehentai.EhentaiTag
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EhentaiMetadataTest {
    @Test
    fun `gallery maps to work source and namespaced tag inputs`() {
        val gallery = EhentaiGallery(
            gid = 4438041,
            token = "11f3c6ce26",
            url = "https://e-hentai.org/g/4438041/11f3c6ce26/",
            title = "Test Gallery",
            pageCount = 1,
            pages = listOf(EhentaiPage(1, "tok", "https://e-hentai.org/s/tok/4438041-1")),
            tags = listOf(
                EhentaiTag("female", "collar"),
                EhentaiTag("artist", "someone"),
            ),
            fetchedAt = 1234L,
        )

        val source = EhentaiMetadata.sourceInput(gallery)
        assertEquals("e-hentai", source.site)
        assertEquals("gallery", source.sourceKind)
        assertEquals("4438041", source.sourceId)
        assertEquals(gallery.url, source.url)
        assertEquals(1234L, source.fetchedAt)
        val restored = Json.decodeFromString<EhentaiGallery>(source.metadataJson!!)
        assertEquals(gallery, restored)
        assertTrue(source.metadataJson!!.contains("\"gid\":4438041"))

        val tags = EhentaiMetadata.tagInputs(gallery)
        assertEquals(listOf("female:collar", "artist:someone"), tags.map { it.name })
        assertEquals(listOf("female", "artist"), tags.map { it.rawCategory })
        assertEquals(listOf("general", "artist"), tags.map { it.category })
    }
}
