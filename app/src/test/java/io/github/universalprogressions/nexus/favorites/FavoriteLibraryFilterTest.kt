package io.github.universalprogressions.nexus.favorites

import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.importer.favorites.FavoriteMeta
import io.github.universalprogressions.nexus.importer.favorites.FavoriteRecord
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteLibraryFilterTest {

    @Test
    fun `parenthesized tag is kept whole and gets danbooru source`() {
        assertEquals(
            FavoriteLibraryFilter(
                tagFilters = listOf("bennington_(azur_lane)"),
                sourceFilters = listOf("danbooru"),
            ),
            favoriteLibraryFilter("  bennington_(azur_lane)  "),
        )
    }

    @Test
    fun `multiple positive tags map to library AND`() {
        assertEquals(
            FavoriteLibraryFilter(
                tagFilters = listOf("blue_archive", "1girl"),
                sourceFilters = listOf("danbooru"),
            ),
            favoriteLibraryFilter("blue_archive 1girl"),
        )
    }

    @Test
    fun `complex danbooru queries are not pretended to be a tag filter`() {
        listOf(
            "a OR b",
            "a AND b",
            "a -b",
            "~alias",
            "rating:general",
            "score:>10",
            "blue*",
            "(a b)",
            "unbalanced_(tag",
        ).forEach { query ->
            assertNull("$query must not be mapped", favoriteLibraryFilter(query))
        }
    }

    @Test
    fun `thumbnail is newest danbooru work with a cover and members`() {
        val old = work(1, post = "100", cover = "/x/old.jpg")
        val latest = work(2, post = "200", cover = "/x/latest.jpg")
        val nhentai = work(3, post = "999", cover = "/x/nh.jpg", site = "nhentai")
        val pending = work(4, post = "500", cover = "/x/pending.mp4", members = 0)
        val noCover = work(5, post = "300", cover = null)

        var requested: List<List<String>>? = null
        val result = resolveFavoriteThumbnails(
            records = listOf(record("fav", "solo")),
            summaries = listOf(old, latest, nhentai, pending, noCover),
            idsByTagSet = { sets ->
                requested = sets
                listOf(setOf(old.id, latest.id, nhentai.id, pending.id, noCover.id))
            },
        )

        assertEquals(listOf(listOf("solo")), requested)
        assertEquals(
            FavoriteThumbnail(path = "/x/latest.jpg", postId = 200, workId = latest.id),
            result["fav"],
        )
    }

    @Test
    fun `complex favorite has no thumbnail and no lookup`() {
        var called = false
        val result = resolveFavoriteThumbnails(
            records = listOf(record("fav", "a OR b")),
            summaries = emptyList(),
            idsByTagSet = {
                called = true
                emptyList()
            },
        )

        assertTrue(result.isEmpty())
        assertEquals(false, called)
    }

    @Test
    fun `non danbooru favorite is never looked up for a thumbnail`() {
        var called = false
        val result = resolveFavoriteThumbnails(
            records = listOf(record("fav", "solo", site = "nhentai")),
            summaries = emptyList(),
            idsByTagSet = {
                called = true
                emptyList()
            },
        )

        assertTrue(result.isEmpty())
        assertEquals(false, called)
    }

    private fun record(
        id: String,
        query: String,
        site: String = "danbooru",
    ): FavoriteRecord = FavoriteRecord(
        meta = FavoriteMeta(
            id = id,
            site = site,
            query = query,
            createdAt = "2026-12-28T00:00:00Z",
            updatedAt = "2026-12-28T00:00:00Z",
        ),
        note = "",
    )

    private fun work(
        index: Int,
        post: String,
        cover: String?,
        site: String = "danbooru",
        members: Long = 1,
    ): WorkSummary = WorkSummary(
        id = Id(ByteArray(16) { i -> (index * 31 + i).toByte() }),
        title = "work-$index",
        kind = WorkKind.Standalone,
        createdAt = 0L,
        memberCount = members,
        coverPath = cover,
        source = WorkSource(site = site, post = post),
    )
}
