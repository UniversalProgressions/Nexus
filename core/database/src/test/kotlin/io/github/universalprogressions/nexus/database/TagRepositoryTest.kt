package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Tag
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.Work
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

    @Test
    fun `remote rename keeps local id and tagging, old name becomes active alias`() {
        val db = newTestDatabase()
        val workId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "work", createdAt = 1L))
        val old = db.tags.resolveOrCreate("old_name", "general")!!
        db.tags.setDanbooruTagId(old.id, 777L)
        db.taggings.upsert(
            Tagging(
                TagTargetKind.Work,
                workId,
                old.id,
                TagSource.Manual,
                TagReview.Accepted,
                1L,
            ),
        )

        val renamed = db.tags.upsertRemoteTag(
            name = "new_name",
            category = "general",
            postCount = 100,
            isDeprecated = false,
            danbooruTagId = 777L,
            now = 5L,
        )

        assertEquals(old.id, renamed.id)
        assertEquals("new_name", renamed.name)
        assertEquals(777L, renamed.danbooruTagId)
        assertEquals(old.id, db.tags.resolve("old_name")?.id)
        assertEquals("active", db.tags.aliasStatus("old_name"))
        assertEquals(
            listOf(old.id),
            db.taggings.forTarget(TagTargetKind.Work, workId).map { it.tagId },
        )
    }
}
