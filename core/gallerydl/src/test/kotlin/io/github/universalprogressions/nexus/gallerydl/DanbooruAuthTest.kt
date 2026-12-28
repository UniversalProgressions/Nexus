package io.github.universalprogressions.nexus.gallerydl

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

/** Danbooru 登录相关：HTTP Basic 注入、资料验证、动态切换凭据。 */
class DanbooruAuthTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun siteRoot(): String = server.url("/").toString().trimEnd('/')

    @Test
    fun `authorization provider is read for each request so login takes effect immediately`() = runTest {
        var header: String? = null
        val client = DanbooruClient(
            httpClient = OkHttpClient(),
            minIntervalMillis = 0,
            authorizationProvider = { header },
        )

        server.enqueue(MockResponse().setBody("""{"id":1}"""))
        client.fetchPost(1, siteRoot())
        assertNull("anonymous request must not have an Authorization header", server.takeRequest().getHeader("Authorization"))

        header = "Basic dXNlcjpzZWNyZXQ="
        server.enqueue(MockResponse().setBody("""{"id":2}"""))
        client.fetchPost(2, siteRoot())
        assertEquals(
            "existing client must pick up credentials on its next request",
            "Basic dXNlcjpzZWNyZXQ=",
            server.takeRequest().getHeader("Authorization"),
        )
    }

    @Test
    fun `profile endpoint reports the authenticated name and level`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"id":42,"name":"alice","level_string":"Member"}""",
            ),
        )
        val client = DanbooruClient(
            httpClient = OkHttpClient(),
            authorization = DanbooruClient.basicAuth("alice", "api-key"),
            minIntervalMillis = 0,
        )

        val profile = client.fetchProfile(siteRoot())

        assertEquals(42L, profile.id)
        assertEquals("alice", profile.name)
        assertEquals("Member", profile.level)
        val request = server.takeRequest()
        assertEquals("/profile.json", request.path)
        assertEquals(DanbooruClient.basicAuth("alice", "api-key"), request.getHeader("Authorization"))
    }

    @Test
    fun `rejected credentials surface as Restricted`() = runTest {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"success":false}"""))
        val client = DanbooruClient(
            httpClient = OkHttpClient(),
            authorization = "Basic bad",
            minIntervalMillis = 0,
        )

        val error = runCatching { client.fetchProfile(siteRoot()) }.exceptionOrNull()

        assertTrue("403 must be reported as an authentication problem", error is GalleryDlException.Restricted)
    }
}
