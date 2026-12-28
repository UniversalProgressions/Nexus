package io.github.universalprogressions.nexus.importer.favorites

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

/** 收藏文件是权威；meta.json + note.md 必须可独立于 DB 扫描重建。 */
class FavoriteStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val at = Instant.parse("2026-12-20T04:00:00Z")

    private fun root(): File = tmp.newFolder("Nexus")

    @Test
    fun `create writes meta and note then reloads without a database`() {
        val root = root()
        val store = FavoriteStore(root) { at }

        val created = store.create(
            title = "Satsuki — red bikini",
            query = "(satsuki_(blue_archive) or satsuki_(blue_archive)_(swimsuit)) red_bikini",
            keywords = listOf("satsuki_(blue_archive)", "red_bikini", "red_bikini"),
            note = "# 备注\n\n[采集](nexus://collect/danbooru?tags=satsuki_%28blue_archive%29)\n",
        )

        val dir = File(root, "favorites/${created.meta.id}")
        assertTrue(File(dir, "meta.json").isFile)
        assertTrue(File(dir, "note.md").isFile)

        val reloaded = FavoriteStore(root) { at.plusSeconds(1) }.read(created.meta.id)
        assertNotNull(reloaded)
        assertEquals(created.meta, reloaded!!.meta)
        assertEquals(created.note, reloaded.note)
        assertEquals("2026-12-20T04:00:00Z", reloaded.meta.createdAt)
        assertEquals(listOf("satsuki_(blue_archive)", "red_bikini"), reloaded.meta.keywords)
        assertEquals("danbooru", reloaded.meta.site)
        assertEquals(FavoriteMeta.CURRENT_SCHEMA, reloaded.meta.schema)
    }

    @Test
    fun `scan rebuilds the list from directories and sorts newest first`() {
        val root = root()
        var now = at
        val store = FavoriteStore(root) { now }
        val first = store.create("first", "alpha", note = "first note")
        now = at.plusSeconds(60)
        val second = store.create("second", "beta", note = "second note")

        val scan = FavoriteStore(root) { at }.scan()

        assertTrue(scan.problems.isEmpty())
        assertEquals(listOf(second.meta.id, first.meta.id), scan.records.map { it.meta.id })
    }

    @Test
    fun `corrupt or unsupported entries are reported without hiding valid favorites`() {
        val root = root()
        val store = FavoriteStore(root) { at }
        val valid = store.create("valid", "alpha", note = "ok")
        File(root, "favorites/not-a-uuid").apply { mkdirs(); File(this, "meta.json").writeText("{}") }
        val badId = java.util.UUID.randomUUID().toString()
        val badDir = File(root, "favorites/$badId").apply { mkdirs() }
        val validMeta = File(root, "favorites/${valid.meta.id}/meta.json").readText()
        File(badDir, "meta.json").writeText(validMeta.replace("\"schema\": 1", "\"schema\": 99"))

        val scan = FavoriteStore(root) { at }.scan()

        assertEquals(listOf(valid.meta.id), scan.records.map { it.meta.id })
        assertEquals(2, scan.problems.size)
        assertTrue(scan.problems.any { it.directory == "not-a-uuid" })
        assertTrue(scan.problems.any { it.directory == badId && it.reason.contains("schema") })
    }

    @Test
    fun `update keeps createdAt and id and resetSync clears cursors`() {
        val root = root()
        var now = at
        val store = FavoriteStore(root) { now }
        val created = store.create("old", "alpha", note = "old note")
        now = at.plusSeconds(120)

        val updated = store.update(
            id = created.meta.id,
            title = "new title",
            query = "beta or gamma",
            keywords = listOf("beta", "gamma"),
            note = "new note",
        )

        assertEquals(created.meta.id, updated.meta.id)
        assertEquals(created.meta.createdAt, updated.meta.createdAt)
        assertEquals("2026-12-20T04:02:00Z", updated.meta.updatedAt)
        assertEquals("beta or gamma", updated.meta.query)
        assertEquals("new note", store.read(created.meta.id)!!.note)

        val reset = store.resetSync(created.meta.id)
        assertEquals(FavoriteSyncState(), reset.meta.sync)
        assertEquals("beta or gamma", reset.meta.query)
    }

    @Test
    fun `invalid ids cannot read or delete outside favorites`() {
        val root = root()
        val outside = File(root, "victim.txt").apply { writeText("do not touch") }
        val store = FavoriteStore(root) { at }

        assertNull(store.read("../victim.txt"))
        assertFalse(store.delete(".."))
        assertTrue(outside.isFile)
        assertEquals("do not touch", outside.readText())
    }

    @Test
    fun `keywords are derived from the query only for display`() {
        assertEquals(
            listOf("a", "b", "-comic", "rating:general"),
            FavoriteStore.keywordsFromQuery("(a OR b) -comic   rating:general"),
        )
        assertEquals(emptyList<String>(), FavoriteStore.keywordsFromQuery("() or ()"))
    }

    @Test
    fun `tag category cache is persisted without changing user timestamps`() {
        val root = root()
        var now = at
        val store = FavoriteStore(root) { now }
        val created = store.create("kotobuki_mayuki", "kotobuki_mayuki", keywords = listOf("kotobuki_mayuki"))
        now = at.plusSeconds(100)

        val tagged = store.setKeywordCategories(created.meta.id, mapOf("kotobuki_mayuki" to "character"))
        val reloaded = FavoriteStore(root) { now }.read(created.meta.id)!!

        assertEquals("character", tagged.meta.keywordCategories["kotobuki_mayuki"])
        assertEquals(tagged.meta, reloaded.meta)
        assertEquals(created.meta.createdAt, reloaded.meta.createdAt)
        assertEquals(created.meta.updatedAt, reloaded.meta.updatedAt)
        assertEquals(created.meta.sync, reloaded.meta.sync)
        assertEquals("kotobuki_mayuki", reloaded.meta.singleTagOrNull())
        assertNull(reloaded.meta.copy(query = "a or b").singleTagOrNull())
        assertNull(reloaded.meta.copy(query = "-a").singleTagOrNull())
        assertNull(reloaded.meta.copy(query = "rating:general").singleTagOrNull())
    }

    @Test
    fun `changing the query clears cached tag categories`() {
        val root = root()
        val store = FavoriteStore(root) { at }
        val created = store.create("Mayuki", "kotobuki_mayuki", keywords = listOf("kotobuki_mayuki"))
        store.setKeywordCategories(created.meta.id, mapOf("kotobuki_mayuki" to "character"))

        val updated = store.update(created.meta.id, "Mayuki", "kotobuki_mayuki or helper", note = "")

        assertTrue(updated.meta.keywordCategories.isEmpty())
    }

    @Test
    fun `composite query keywords resolve lookup names past prefixes`() {
        val query = "(a or b) -comic rating:general ~other"
        val meta = FavoriteMeta(
            id = "not-used",
            query = query,
            keywords = FavoriteStore.keywordsFromQuery(query),
            createdAt = at.toString(),
            updatedAt = at.toString(),
        )

        assertEquals(listOf("a", "b", "comic", "other"), meta.tagLookupNames())
        assertEquals("comic", meta.tagNameOfKeyword("-comic"))
        assertEquals("other", meta.tagNameOfKeyword("~other"))
        assertNull(meta.tagNameOfKeyword("rating:general"))
        assertNull(meta.tagNameOfKeyword("or"))
        assertNull(meta.singleTagOrNull())
    }

    @Test
    fun `category cache accepts normalized names from prefixed keywords`() {
        val root = root()
        val store = FavoriteStore(root) { at }
        val query = "kotobuki_mayuki or kotobuki_hisako -comic"
        val record = store.create(
            title = "composite",
            query = query,
            keywords = FavoriteStore.keywordsFromQuery(query),
        )
        val updated = store.setKeywordCategories(
            record.meta.id,
            mapOf(
                "kotobuki_mayuki" to "character",
                "kotobuki_hisako" to "character",
                "comic" to "general",
                "not-a-keyword" to "artist",
            ),
        )

        assertEquals(
            mapOf(
                "kotobuki_mayuki" to "character",
                "kotobuki_hisako" to "character",
                "comic" to "general",
            ),
            updated.meta.keywordCategories,
        )
    }
}
