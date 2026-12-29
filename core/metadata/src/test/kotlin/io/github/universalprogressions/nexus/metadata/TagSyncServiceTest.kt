package io.github.universalprogressions.nexus.metadata

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.model.SourceTagMappingStatus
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

class TagSyncServiceTest {

    private lateinit var server: MockWebServer
    private lateinit var client: DanbooruClient
    private lateinit var db: NexusDatabase
    private lateinit var service: TagSyncService

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = DanbooruClient(OkHttpClient(), minIntervalMillis = 0)
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        db = NexusDatabase(driver)
        service = TagSyncService(db, client, clock = { 100L })
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun root(): String = server.url("/").toString().trimEnd('/')

    @Test
    fun `unique wiki mapping creates canonical tag and is cached`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """[{"title":"fox ears","other_names":"狐耳, fox_ears","tag":{"id":42,"name":"fox_ears","category":0,"post_count":1234}}]""",
            ),
        )

        val first = service.mapSourceTag("pixiv", "狐耳", siteRoot = root())

        assertEquals(SourceTagMappingStatus.Unique, first.mapping.status)
        assertEquals("fox_ears", first.mappedTag?.name)
        assertEquals(42L, first.mappedTag?.danbooruTagId)
        assertEquals(1234L, first.mappedTag?.postCount)
        assertEquals(listOf("fox_ears"), first.candidates.map { it.name })
        assertEquals(1, server.requestCount)

        val second = service.mapSourceTag("pixiv", "狐耳", siteRoot = root())
        assertEquals(first.mapping.id, second.mapping.id)
        assertEquals(SourceTagMappingStatus.Unique, second.mapping.status)
        assertEquals("fox_ears", second.mappedTag?.name)
        assertEquals("cache was used", 1, server.requestCount)
        assertEquals(first.mapping.id, db.sourceTagMappings.find("pixiv", "狐耳")?.id)
    }

    @Test
    fun `multiple and missing candidates are stored without automatic mapping`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """[
                  {"title":"fox ears","other_names":"獣耳","tag":{"id":42,"name":"fox_ears","category":0}},
                  {"title":"animal ears","other_names":"獣耳","tag":{"id":43,"name":"animal_ears","category":0}}
                ]""",
            ),
        )
        val ambiguous = service.mapSourceTag("pixiv", "獣耳", siteRoot = root())
        assertEquals(SourceTagMappingStatus.Ambiguous, ambiguous.mapping.status)
        assertNull(ambiguous.mappedTag)
        assertEquals(setOf("fox_ears", "animal_ears"), ambiguous.candidates.map { it.name }.toSet())

        server.enqueue(MockResponse().setBody("[]"))
        val unmapped = service.mapSourceTag("pixiv", "未知タグ", siteRoot = root())
        assertEquals(SourceTagMappingStatus.Unmapped, unmapped.mapping.status)
        assertNull(unmapped.mappedTag)
        assertTrue(unmapped.candidates.isEmpty())
    }

    @Test
    fun `active alias resolves and inactive alias is retained but not resolved`() = runTest {
        server.enqueue(MockResponse().setBody("[]"))
        server.enqueue(
            MockResponse().setBody(
                """[{"antecedent_name":"kitsunemimi","consequent_name":"fox_ears","status":"active"}]""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """[{"id":42,"name":"fox_ears","category":0,"post_count":10}]""",
            ),
        )
        val active = service.resolveSavedQuery("kitsunemimi", root())
        assertEquals("fox_ears", active?.name)
        assertEquals(db.tags.resolve("kitsunemimi")?.id, active?.id)

        server.enqueue(MockResponse().setBody("[]"))
        server.enqueue(
            MockResponse().setBody(
                """[{"antecedent_name":"old_ears","consequent_name":"fox_ears","status":"retired"}]""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """[{"id":42,"name":"fox_ears","category":0,"post_count":10}]""",
            ),
        )
        val inactive = service.resolveSavedQuery("old_ears", root())
        assertNull(inactive)
        assertNull(db.tags.resolve("old_ears"))
        assertEquals("retired", db.tags.aliasStatus("old_ears"))
    }

    @Test
    fun `alias list refresh stores active and inactive statuses`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """[{"id":42,"name":"fox_ears","category":0,"post_count":10}]""",
            ),
        )
        server.enqueue(
            MockResponse().setBody(
                """[
                  {"antecedent_name":"kitsunemimi","consequent_name":"fox_ears","status":"active"},
                  {"antecedent_name":"old_ears","consequent_name":"fox_ears","status":"deleted"}
                ]""",
            ),
        )

        val aliases = service.refreshAliasesForTag("fox_ears", root())

        assertEquals(2, aliases.size)
        assertEquals("active", db.tags.aliasStatus("kitsunemimi"))
        assertEquals("deleted", db.tags.aliasStatus("old_ears"))
    }
}
