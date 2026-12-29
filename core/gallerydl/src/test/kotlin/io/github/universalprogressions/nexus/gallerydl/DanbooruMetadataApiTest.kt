package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DanbooruMetadataApiTest {

    private lateinit var server: MockWebServer
    private lateinit var client: DanbooruClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = DanbooruClient(OkHttpClient(), minIntervalMillis = 0)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun root(): String = server.url("/").toString().trimEnd('/')

    @Test
    fun `wiki other names return canonical tag candidates`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """[{"title":"fox ears","other_names":"狐耳, fox_ears","tag":{"id":42,"name":"fox_ears","category":0,"post_count":1234,"is_deprecated":true}}]""",
            ),
        )

        val pages = client.fetchWikiPagesByOtherName("狐耳", root())

        assertEquals(1, pages.size)
        assertEquals(listOf("狐耳", "fox_ears"), pages.single().otherNames)
        assertEquals(42L, pages.single().tag?.id)
        assertEquals("fox_ears", pages.single().tag?.name)
        assertEquals(1234L, pages.single().tag?.postCount)
        assertTrue(pages.single().tag?.isDeprecated == true)
        val request = server.takeRequest()
        assertEquals("/wiki_pages.json", request.requestUrl?.encodedPath)
        assertEquals("狐耳", request.requestUrl?.queryParameter("search[other_names_match]"))
        assertEquals("title,other_names,tag", request.requestUrl?.queryParameter("only"))
    }

    @Test
    fun `tag alias status and artist urls are parsed`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """[{"antecedent_name":"kitsunemimi","consequent_name":"fox_ears","status":"retired"}]""",
            ),
        )
        val alias = client.fetchTagAliasesForAntecedent("kitsunemimi", root()).single()
        assertEquals("kitsunemimi", alias.antecedentName)
        assertEquals("fox_ears", alias.consequentName)
        assertEquals("retired", alias.status)
        val aliasRequest = server.takeRequest()
        assertEquals("/tag_aliases.json", aliasRequest.requestUrl?.encodedPath)

        server.enqueue(
            MockResponse().setBody(
                """[{"id":7,"artist_id":148975,"url":"https://www.pixiv.net/users/5995704","is_active":true}]""",
            ),
        )
        val url = client.fetchArtistUrlsByUrl(
            "https://www.pixiv.net/users/5995704",
            root(),
        ).single()
        assertEquals(148975L, url.artistId)
        assertEquals("https://www.pixiv.net/users/5995704", url.url)
        assertTrue(url.isActive)
        val request = server.takeRequest()
        assertEquals("/artist_urls.json", request.requestUrl?.encodedPath)
        assertEquals(
            "https://www.pixiv.net/users/5995704",
            request.requestUrl?.queryParameter("search[url]"),
        )
    }

    @Test
    fun `tag and artist profiles parse ids and names`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """[{"id":42,"name":"fox_ears","category":0,"post_count":1234,"is_deprecated":false}]""",
            ),
        )
        val tag = client.fetchTag("fox_ears", root())!!
        assertEquals(42L, tag.id)
        assertEquals(1234L, tag.postCount)
        assertFalse(tag.isDeprecated)

        server.enqueue(
            MockResponse().setBody(
                """{"id":148975,"name":"kanachirou","other_names":["kana","カナ"],"group_name":"group","is_deleted":false,"is_banned":true}""",
            ),
        )
        val artist = client.fetchArtist(148975, root())
        assertEquals(148975L, artist.id)
        assertEquals("kanachirou", artist.name)
        assertEquals(listOf("kana", "カナ"), artist.otherNames)
        assertEquals("group", artist.groupName)
        assertTrue(artist.isBanned)
    }

    @Test
    fun `artist search by name parses matching profiles`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """[{"id":148975,"name":"kanachirou","other_names":["kana"],"group_name":"hirumeshi_senshi","is_deleted":false,"is_banned":false}]""",
            ),
        )

        val artists = client.searchArtistsByName("kanachirou", root())

        assertEquals(1, artists.size)
        assertEquals(148975L, artists.single().id)
        assertEquals("kanachirou", artists.single().name)
        assertEquals(listOf("kana"), artists.single().otherNames)
        assertEquals("hirumeshi_senshi", artists.single().groupName)
        val request = server.takeRequest()
        assertEquals("/artists.json", request.requestUrl?.encodedPath)
        assertEquals("kanachirou", request.requestUrl?.queryParameter("search[name]"))
    }
}
