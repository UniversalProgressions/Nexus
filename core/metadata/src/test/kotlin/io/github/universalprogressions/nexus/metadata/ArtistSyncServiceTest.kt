package io.github.universalprogressions.nexus.metadata

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Properties

class ArtistSyncServiceTest {

    private lateinit var server: MockWebServer
    private lateinit var client: DanbooruClient
    private lateinit var db: NexusDatabase
    private lateinit var service: ArtistSyncService

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = DanbooruClient(OkHttpClient(), minIntervalMillis = 0)
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        db = NexusDatabase(driver)
        service = ArtistSyncService(db, client, clock = { 100L })
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun root(): String = server.url("/").toString().trimEnd('/')

    @Test
    fun `artist profile and platform urls are refreshed without touching works`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"id":148975,"name":"kanachirou","other_names":["kana"],"group_name":"group","is_deleted":false,"is_banned":false}""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """[
                  {"id":7,"artist_id":148975,"url":"https://www.pixiv.net/users/5995704","is_active":true},
                  {"id":8,"artist_id":148975,"url":"https://www.pixiv.net/stacc/Kenpai","is_active":false}
                ]""",
            ),
        )

        val artist = service.refreshArtist(148975, root())

        assertEquals("kanachirou", artist.name)
        assertEquals(listOf("kana"), artist.otherNames)
        assertEquals(listOf("pixiv:user:5995704", "pixiv:stacc:kenpai"),
            db.artists.urlsFor(148975).map { it.accountKey })
        assertEquals(listOf(true, false), db.artists.urlsFor(148975).map { it.isActive })
        assertTrue(db.works.summaries().isEmpty())
    }

    @Test
    fun `pixiv user id distinguishes unique, multiple and no matches`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """[{"id":1,"artist_id":10,"url":"https://www.pixiv.net/users/5995704","is_active":true}]""",
            ),
        )
        assertEquals(ArtistSyncService.ArtistMatch.Unique(10), service.findMatches("5995704", root()))

        server.enqueue(
            MockResponse().setBody(
                """[
                  {"id":1,"artist_id":10,"url":"https://www.pixiv.net/users/5995704","is_active":true},
                  {"id":2,"artist_id":11,"url":"https://www.pixiv.net/users/5995704","is_active":true}
                ]""",
            ),
        )
        assertEquals(
            ArtistSyncService.ArtistMatch.Multiple(listOf(10, 11)),
            service.findMatches("5995704", root()),
        )

        server.enqueue(MockResponse().setBody("[]"))
        assertEquals(ArtistSyncService.ArtistMatch.None, service.findMatches("5995704", root()))
    }

    @Test
    fun `manual rematch replaces only automatic origin and requires an explicit choice`() = runTest {
        val workId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "work", createdAt = 1L))
        db.artists.save(io.github.universalprogressions.nexus.model.DanbooruArtist(id = 1, name = "manual"))
        db.artists.bindWorkArtist(workId, 1, "manual")
        val urlResponse = """[{"id":1,"artist_id":10,"url":"https://www.pixiv.net/users/5995704","is_active":true}]"""
        server.enqueue(MockResponse().setBody(urlResponse))

        val first = service.rematchWork(workId, "5995704", siteRoot = root())
        assertEquals(ArtistSyncService.RematchOutcome.ConfirmUnique(10), first)
        assertEquals(listOf(1L), db.artists.workArtists(workId).map { it.artistId })

        server.enqueue(MockResponse().setBody(urlResponse))
        val bound = service.rematchWork(workId, "5995704", selectedArtistId = 10, siteRoot = root())
        assertEquals(ArtistSyncService.RematchOutcome.Bound(10), bound)
        assertEquals(setOf(1L, 10L), db.artists.workArtists(workId).map { it.artistId }.toSet())
        assertEquals("manual", db.artists.findWorkArtist(workId, 1)?.origin)
        assertEquals("pixiv_user_id", db.artists.findWorkArtist(workId, 10)?.origin)

        server.enqueue(
            MockResponse().setBody(
                """[{"id":1,"artist_id":10,"url":"https://www.pixiv.net/users/5995704","is_active":true}]""",
            ),
        )
        assertEquals(
            ArtistSyncService.RematchOutcome.NotCandidate(99),
            service.rematchWork(workId, "5995704", selectedArtistId = 99, siteRoot = root()),
        )
    }

    @Test
    fun `url normalizer keys pixiv accounts and keeps other platforms separate`() {
        assertEquals(
            "pixiv:user:5995704",
            ArtistUrlNormalizer.parse("https://www.pixiv.net/users/5995704").accountKey,
        )
        assertEquals(
            "pixiv:stacc:kenpai",
            ArtistUrlNormalizer.parse("https://www.pixiv.net/stacc/Kenpai").accountKey,
        )
        assertEquals(
            "twitter:someone",
            ArtistUrlNormalizer.parse("https://x.com/Someone").accountKey,
        )
        assertEquals("pixiv", ArtistUrlNormalizer.parse("https://www.pixiv.net/users/1").platform)
    }
}
