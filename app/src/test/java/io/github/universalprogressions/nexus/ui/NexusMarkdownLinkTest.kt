package io.github.universalprogressions.nexus.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusMarkdownLinkTest {

    @Test
    fun `collect link round trips an encoded complex query`() {
        val tags = "kotobuki_mayuki solo -comic or (foo & bar)"
        val link = buildNexusCollectSearchLink(tags)
        assertEquals(
            "nexus://collect/danbooru?tags=kotobuki_mayuki+solo+-comic+or+%28foo+%26+bar%29",
            link,
        )
        val resolved = resolveNexusMarkdownLink(link) as NexusMarkdownLink.CollectSearch
        assertEquals(tags, resolved.tags)
        assertEquals(
            "https://danbooru.donmai.us/posts?tags=kotobuki_mayuki+solo+-comic+or+%28foo+%26+bar%29",
            resolved.url,
        )
    }

    @Test
    fun `collect link accepts percent encoded tags and multiple tags parameters`() {
        val first = resolveNexusMarkdownLink(
            "NEXUS://Collect/danbooru?tags=cafe%20au%20lait",
        ) as NexusMarkdownLink.CollectSearch
        assertEquals("cafe au lait", first.tags)
        val second = resolveNexusMarkdownLink(
            "nexus://collect/danbooru?tags=foo&tags=bar",
        ) as NexusMarkdownLink.CollectSearch
        assertEquals("foo bar", second.tags)
    }

    @Test
    fun `external http and https links are passed through`() {
        assertEquals(
            NexusMarkdownLink.External("https://example.com/a?b=c"),
            resolveNexusMarkdownLink("https://example.com/a?b=c"),
        )
        assertTrue(resolveNexusMarkdownLink("http://example.com/") is NexusMarkdownLink.External)
    }

    @Test
    fun `other schemes and unknown nexus routes are blocked`() {
        listOf(
            "javascript:alert(1)",
            "file:///sdcard/x",
            "content://example/x",
            "intent://example/x#Intent;scheme=https;end",
            "mailto:a@b.c",
            "nexus://collect/nhentai?tags=foo",
            "nexus://collect/danbooru/extra?tags=foo",
            "nexus://other/danbooru?tags=foo",
            "nexus://collect/danbooru?tags=",
            "nexus://collect/danbooru?tags=foo%ZZ",
            "nexus://collect/danbooru?foo=bar",
            "https:///no-host",
            "http://",
            "",
        ).forEach { link ->
            assertTrue("$link should be blocked", resolveNexusMarkdownLink(link) is NexusMarkdownLink.Blocked)
        }
    }
}
