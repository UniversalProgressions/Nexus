package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.DanbooruArtist
import io.github.universalprogressions.nexus.model.DanbooruArtistUrl
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Work
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ArtistRepositoryTest {

    @Test
    fun `artist profile and active account URLs round trip`() {
        val db = newTestDatabase()
        db.artists.save(
            DanbooruArtist(
                id = 148975,
                name = "kanachirou",
                otherNames = listOf("kana", "カナ"),
                groupName = "hirumeshi_senshi",
                fetchedAt = 12L,
            ),
        )
        db.artists.replaceUrls(
            148975,
            listOf(
                DanbooruArtistUrl(
                    id = 1,
                    artistId = 148975,
                    url = "https://www.pixiv.net/users/5995704",
                    platform = "pixiv",
                    accountKey = "pixiv:user:5995704",
                ),
                DanbooruArtistUrl(
                    id = 2,
                    artistId = 148975,
                    url = "https://www.pixiv.net/stacc/kenpai",
                    platform = "pixiv",
                    accountKey = "pixiv:stacc:kenpai",
                    isActive = false,
                ),
            ),
        )

        assertEquals(listOf("kana", "カナ"), db.artists.find(148975)?.otherNames)
        assertEquals(
            listOf("https://www.pixiv.net/users/5995704"),
            db.artists.activeUrlsByAccount("pixiv", "pixiv:user:5995704").map { it.url },
        )
        assertEquals(2, db.artists.urlsFor(148975).size)
    }

    @Test
    fun `work artist relations survive profile refresh and can be confirmed`() {
        val db = newTestDatabase()
        val workId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "work", createdAt = 1L))
        db.artists.save(DanbooruArtist(id = 148975, name = "kanachirou"))
        db.artists.bindWorkArtist(workId, 148975, origin = "pixiv_user_id", createdAt = 5L)

        assertNotNull(db.artists.findWorkArtist(workId, 148975))
        assertEquals(listOf(148975L), db.artists.workArtists(workId).map { it.artistId })

        // 作者资料刷新必须原地更新，不能因替换 artist 行而级联删掉 work_artist。
        db.artists.save(DanbooruArtist(id = 148975, name = "kanachirou_new"))
        assertEquals(listOf(148975L), db.artists.workArtists(workId).map { it.artistId })
        assertEquals(listOf(workId), db.artists.worksForArtist(148975))

        db.artists.unbindWorkArtist(workId, 148975)
        assertEquals(emptyList<Long>(), db.artists.workArtists(workId).map { it.artistId })
    }

    @Test
    fun `work artist relations survive deletion of the cached artist profile`() {
        val db = newTestDatabase()
        val workId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "work", createdAt = 1L))
        db.artists.save(DanbooruArtist(id = 148975, name = "kanachirou"))
        db.artists.bindWorkArtist(workId, 148975, origin = "pixiv_user_id", createdAt = 5L)

        db.driver.execute(null, "DELETE FROM danbooru_artist WHERE id = 148975", 0)

        assertNull(db.artists.find(148975))
        assertEquals(listOf(148975L), db.artists.workArtists(workId).map { it.artistId })
    }

    @Test
    fun `authorsWithWorks lists distinct linked artist ids without profile rows`() {
        val db = newTestDatabase()
        val first = IdFactory.random()
        val second = IdFactory.random()
        db.works.insert(Work(id = first, title = "one", createdAt = 1L))
        db.works.insert(Work(id = second, title = "two", createdAt = 1L))
        db.artists.bindWorkArtist(first, 10, origin = "danbooru_tag")
        db.artists.bindWorkArtist(first, 20, origin = "manual")
        db.artists.bindWorkArtist(second, 10, origin = "pixiv_user_id")

        assertEquals(listOf(10L, 20L), db.artists.artistsWithWorks())
        assertNull(db.artists.find(10))
    }
}
