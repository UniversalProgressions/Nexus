package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GallerySidecarV4MigrationTest {

    private val hashA = "ab".repeat(32)
    private val hashB = "cd".repeat(32)

    @Test
    fun `single page pixiv becomes Work and user data is split out`() {
        val sidecar = v3(
            site = "pixiv",
            pageCount = 1,
            files = listOf(GallerySidecarV3.FileRef("p0.jpg", hashA)),
            userTags = listOf(GallerySidecarV3.UserTag("待临摹")),
            artists = listOf(
                GallerySidecarV3.ArtistRef(1L, "pixiv_user_id"),
                GallerySidecarV3.ArtistRef(2L, "manual"),
            ),
        )

        val result = GallerySidecarV4Migration.migrate(sidecar)
        assertNotNull(result.work)
        assertNull(result.pool)
        assertEquals(hashA, result.work!!.asset.sha256)
        assertEquals(listOf(1L), result.work!!.artists.map { it.artistId })
        assertEquals("待临摹", result.userWork!!.userTags.single().name)
        assertEquals(listOf(2L), result.userWork!!.userArtists.map { it.artistId })
        assertTrue(result.userSourcePool == null)
    }

    @Test
    fun `multi page pixiv becomes Pool with order and SourcePool user data`() {
        val sidecar = v3(
            site = "pixiv",
            pageCount = 2,
            files = listOf(
                GallerySidecarV3.FileRef("p0.jpg", hashA),
                GallerySidecarV3.FileRef("p1.jpg", hashB),
            ),
            userTags = listOf(GallerySidecarV3.UserTag("待阅读")),
            artists = listOf(
                GallerySidecarV3.ArtistRef(1L, "pixiv_user_id"),
                GallerySidecarV3.ArtistRef(2L, "manual"),
            ),
        )

        val result = GallerySidecarV4Migration.migrate(sidecar)
        assertNull(result.work)
        assertNotNull(result.pool)
        assertEquals("pixiv_illust", result.pool!!.pool.kind)
        assertEquals(listOf(hashA, hashB), result.pool!!.members.map { it.sha256 })
        assertEquals(listOf(1L), result.pool!!.artists.map { it.artistId })
        assertEquals("待阅读", result.userSourcePool!!.userTags.single().name)
        assertEquals(listOf(2L), result.userSourcePool!!.userArtists.map { it.artistId })
        assertNull(result.userWork)
    }

    @Test
    fun `single page nhentai still becomes Gallery Pool`() {
        val sidecar = v3(
            site = "nhentai",
            pageCount = null,
            files = listOf(GallerySidecarV3.FileRef("1.jpg", hashA)),
        )

        val target = GallerySidecarV4Migration.classify(sidecar)
        assertTrue(target is GallerySidecarV4Migration.Target.Pool)
        val result = GallerySidecarV4Migration.migrate(sidecar)
        assertEquals("gallery", result.pool!!.pool.kind)
        assertEquals(1, result.pool!!.members.size)
    }

    @Test
    fun `pixiv without page count is rejected instead of guessing from files`() {
        val sidecar = v3(
            site = "pixiv",
            pageCount = null,
            files = listOf(GallerySidecarV3.FileRef("p0.jpg", hashA)),
        )
        val error = runCatching { GallerySidecarV4Migration.classify(sidecar) }.exceptionOrNull()
        assertTrue(error is GallerySidecarV4Migration.ClassificationException)
        assertTrue(error!!.message!!.contains("page_count"))
    }

    private fun v3(
        site: String,
        pageCount: Int?,
        files: List<GallerySidecarV3.FileRef>,
        userTags: List<GallerySidecarV3.UserTag> = emptyList(),
        artists: List<GallerySidecarV3.ArtistRef> = emptyList(),
    ): GallerySidecarV3 {
        val metadata = buildJsonObject {
            put("payload_schema", "pixiv.illust.v1")
            if (pageCount != null) put("page_count", JsonPrimitive(pageCount))
        }
        return GallerySidecarV3(
            work = GallerySidecarV3.WorkRef(id = "work-uuid", title = "title", kind = "sequence"),
            fileSourceSite = site,
            files = files,
            sources = listOf(
                GallerySidecarV3.Source(
                    site = site,
                    sourceKind = if (site == "pixiv") "illust" else "gallery",
                    sourceId = "1",
                    metadata = metadata,
                    tags = listOf(GallerySidecarV3.SourceTag("raw_tag", "general")),
                ),
            ),
            artists = artists,
            userTags = userTags,
        )
    }
}
