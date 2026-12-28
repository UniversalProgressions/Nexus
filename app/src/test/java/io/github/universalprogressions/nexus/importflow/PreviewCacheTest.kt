package io.github.universalprogressions.nexus.importflow

import io.github.universalprogressions.nexus.gallerydl.DanbooruPoolRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruSearchRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruTree
import io.github.universalprogressions.nexus.gallerydl.TreeScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewCacheTest {

    private val tree = DanbooruTree(1, listOf(DanbooruPostDto(id = 1)))

    private fun search(tags: String, host: String = "danbooru.donmai.us") =
        DanbooruSearchRef(host = host, tags = tags, originalUrl = "url")

    @Test
    fun `matching preview is reserved to one task and taken once`() {
        val cache = PreviewCache()
        val key = previewCacheKey(search("foo bar"), TreeScope.Single)
        cache.remember(key, tree)

        assertTrue(cache.reserve(key, "task-1"))
        assertEquals(tree, cache.take("task-1"))
        assertNull(cache.take("task-1"))
        assertFalse(cache.reserve(key, "task-2"))
    }

    @Test
    fun `wrong key or discarded preview is not reused`() {
        val cache = PreviewCache()
        val key = previewCacheKey(search("foo bar"), TreeScope.Single)
        cache.remember(key, tree)

        assertFalse(cache.reserve(previewCacheKey(search("foo baz"), TreeScope.Single), "task-1"))
        assertTrue(cache.reserve(key, "task-2"))
        cache.remember(key, tree)
        cache.discardCurrent()
        assertFalse(cache.reserve(key, "task-3"))
    }

    @Test
    fun `a later preview does not steal an already reserved task tree`() {
        val cache = PreviewCache()
        val first = previewCacheKey(search("foo"), TreeScope.Single)
        val second = previewCacheKey(search("bar"), TreeScope.Single)
        cache.remember(first, tree)
        assertTrue(cache.reserve(first, "task-1"))

        cache.remember(second, tree)
        cache.discardCurrent()

        assertEquals(tree, cache.take("task-1"))
    }

    @Test
    fun `search key normalizes whitespace and ignores unrelated url parameters`() {
        val a = search("foo   bar", host = "danbooru.donmai.us")
        val b = search(" foo bar ", host = "danbooru.donmai.us")
        val c = search("foo bar", host = "safebooru.donmai.us")
        assertEquals(previewCacheKey(a, TreeScope.Single), previewCacheKey(b, TreeScope.Single))
        assertFalse(previewCacheKey(a, TreeScope.Single) == previewCacheKey(c, TreeScope.Single))
    }

    @Test
    fun `post key includes scope while pool key does not`() {
        val post = DanbooruPostRef(host = "danbooru.donmai.us", postId = 1, originalUrl = "url")
        assertFalse(
            previewCacheKey(post, TreeScope.Single) == previewCacheKey(post, TreeScope.WholeTree),
        )
        val pool = DanbooruPoolRef(host = "danbooru.donmai.us", poolId = 2, originalUrl = "url")
        assertEquals(
            previewCacheKey(pool, TreeScope.Single),
            previewCacheKey(pool, TreeScope.WholeTree),
        )
    }

    @Test
    fun `cleanup releases only removed tasks`() {
        val cache = PreviewCache()
        val key = previewCacheKey(search("foo"), TreeScope.Single)
        cache.remember(key, tree)
        assertTrue(cache.reserve(key, "keep"))
        cache.remember(key, tree)
        assertTrue(cache.reserve(key, "drop"))

        cache.retainOnly(setOf("keep"))

        assertNull(cache.take("drop"))
        assertEquals(tree, cache.take("keep"))
    }
}
