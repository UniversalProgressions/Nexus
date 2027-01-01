package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DanbooruPostSidecarV4MigrationTest {

    private val hash = "ab".repeat(32)

    @Test
    fun `post sidecar becomes single image Work with source parent and no user fields`() {
        val old = DanbooruPostSidecar(
            postId = 12345L,
            parentId = 12344L,
            title = "source title",
            url = "https://danbooru.donmai.us/posts/12345",
            fetchedAt = 1234L,
            sha256 = hash,
            file = "a.jpg",
            raw = buildJsonObject {
                put("id", 12345L)
                put("rating", "g")
                put("md5", "deadbeef")
            },
            tags = listOf(DanbooruPostSidecar.Tag("fox_ears", "general")),
        )

        val result = DanbooruPostSidecarV4Migration.toWork(
            old,
            workId = "work-uuid",
            createdAt = 999L,
            artists = listOf(
                SidecarArtistV4(1L, "danbooru_tag"),
                SidecarArtistV4(2L, "manual"),
            ),
        )

        assertEquals("work-uuid", result.work.id)
        assertEquals(hash, result.asset.sha256)
        assertEquals("danbooru", result.asset.fileSourceSite)
        assertEquals("source title", result.work.title)
        val source = result.sources.single()
        assertEquals("12345", source.sourceId)
        assertEquals("post", source.sourceKind)
        assertEquals("danbooru.post.v1", source.metadata!!["payload_schema"]!!.toString().trim('"'))
        assertEquals("g", source.metadata!!["rating"]!!.toString().trim('"'))
        assertEquals("fox_ears", source.tags.single().rawName)
        assertEquals(listOf(1L), result.artists.map { it.artistId })
        assertEquals("12344", result.sourceParents.single().sourceId)
        val encoded = WorkSidecarV4.encode(result)
        assertFalse(encoded.contains("user_tags"))
        assertNotNull(WorkSidecarV4.decodeOrNull(encoded))
    }

    @Test
    fun `missing raw payload still preserves available source facts`() {
        val old = DanbooruPostSidecar(
            postId = 7L,
            title = "t",
            rating = "s",
            sha256 = hash,
            tags = listOf(DanbooruPostSidecar.Tag("a", "artist")),
        )
        val result = DanbooruPostSidecarV4Migration.toWork(old, "work-uuid")
        val metadata = result.sources.single().metadata!!
        assertEquals("danbooru.post.v1", metadata["payload_schema"].toString().trim('"'))
        assertEquals("7", metadata["id"].toString().trim('"'))
        assertEquals("s", metadata["rating"].toString().trim('"'))
        assertTrue(result.sourceParents.isEmpty())
    }
}
