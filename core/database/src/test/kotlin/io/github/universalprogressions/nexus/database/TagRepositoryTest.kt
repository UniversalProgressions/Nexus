package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Tag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TagRepositoryTest {

    @Test
    fun `danbooru tag identity survives local vocabulary insert`() {
        val db = newTestDatabase()
        val id = IdFactory.forTagName("fox_ears")
        db.tags.insertIfAbsent(Tag(id = id, name = "fox_ears"))
        db.tags.setDanbooruTagId(id, 2335L)

        assertEquals("fox_ears", db.tags.findByDanbooruId(2335L)?.name)
        assertEquals(2335L, db.tags.findById(id)?.danbooruTagId)
    }

    @Test
    fun `only active aliases resolve and status is retained`() {
        val db = newTestDatabase()
        val id = IdFactory.forTagName("fox_ears")
        db.tags.insertIfAbsent(Tag(id = id, name = "fox_ears"))
        db.tags.putAlias("fox_ears_old", id)
        db.tags.putAlias("kitsunemimi", id, status = "retired")

        assertEquals(id, db.tags.resolve("fox_ears_old")?.id)
        assertNull(db.tags.resolve("kitsunemimi"))
        assertEquals("retired", db.tags.aliasStatus("kitsunemimi"))

        db.tags.setAliasStatus("fox_ears_old", "retired")
        assertNull(db.tags.resolve("fox_ears_old"))
        assertEquals("retired", db.tags.aliasStatus("fox_ears_old"))
    }
}
