package io.github.universalprogressions.nexus.metadata

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.model.DanbooruArtist
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Properties

class ArtistBackfillServiceTest {

    private lateinit var server: MockWebServer
    private lateinit var db: NexusDatabase
    private lateinit var service: ArtistBackfillService

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val name = request.requestUrl?.queryParameter("search[name]") ?: ""
                val body = when (name) {
                    "kanachirou" ->
                        """[{"id":148975,"name":"kanachirou","other_names":["kana"],"group_name":"group","is_deleted":false,"is_banned":false}]"""

                    else -> "[]"
                }
                return MockResponse().setBody(body)
            }
        }
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        db = NexusDatabase(driver)
        service = ArtistBackfillService(
            database = db,
            client = DanbooruClient(OkHttpClient(), minIntervalMillis = 0),
            clock = { 1000L },
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun workWithArtists(vararg tags: String): io.github.universalprogressions.nexus.model.Id {
        val workId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "post", createdAt = 1L))
        db.works.addSource(workId, "danbooru", "post", workId.asUuidString(), createdAt = 1L)
        tags.forEach { name ->
            val tag = db.tags.resolveOrCreate(name, "artist")!!
            db.taggings.upsert(
                Tagging(TagTargetKind.Work, workId, tag.id, TagSource.Import, TagReview.Accepted, 1L),
            )
        }
        return workId
    }

    @Test
    fun `backfills multiple artist tags, resolves unique names and keeps manual relations`() = runTest {
        db.artists.save(DanbooruArtist(id = 222, name = "second_artist"))
        db.artists.save(DanbooruArtist(id = 301, name = "dup_artist"))
        db.artists.save(DanbooruArtist(id = 302, name = "dup_artist"))
        val multi = workWithArtists("kanachirou", "second_artist")
        val manualBefore = db.artists.findWorkArtist(multi, 222) ?: run {
            db.artists.bindWorkArtist(multi, 222, origin = "manual", confirmed = true, createdAt = 5L)
            db.artists.findWorkArtist(multi, 222)!!
        }
        assertEquals("manual", manualBefore.origin)

        val second = workWithArtists("kanachirou")
        val unresolved = workWithArtists("mystery_artist")
        val ambiguous = workWithArtists("dup_artist")

        val report = service.backfill()

        assertEquals(4, report.scannedWorks)
        assertEquals(5, report.artistTagLinks)
        assertEquals(2, report.bound)
        assertEquals(listOf("mystery_artist"), report.unresolvedNames)
        assertEquals(listOf("dup_artist"), report.ambiguousNames)
        assertEquals("kanachirou", db.artists.find(148975)?.name)
        assertEquals(listOf(222L, 148975L), db.artists.workArtists(multi).map { it.artistId }.sorted())
        assertEquals(
            "manual",
            db.artists.workArtists(multi).single { it.artistId == 222L }.origin,
        )
        val pixivTagRelation = db.artists.workArtists(second).single()
        assertEquals(148975L, pixivTagRelation.artistId)
        assertEquals("danbooru_tag", pixivTagRelation.origin)
        assertTrue(pixivTagRelation.confirmed)
        assertTrue(db.artists.workArtists(unresolved).isEmpty())
        assertTrue(db.artists.workArtists(ambiguous).isEmpty())
        assertNull(db.artists.worksForArtist(301).firstOrNull())

        val again = service.backfill()
        assertEquals(0, again.bound)
        assertEquals(3, again.alreadyLinked)
    }
}
