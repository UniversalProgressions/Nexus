package io.github.universalprogressions.nexus.metadata

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.SourceTagMapping
import io.github.universalprogressions.nexus.model.SourceTagMappingStatus
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.TaggingOrigin
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkSource
import io.github.universalprogressions.nexus.sqlite.NexusDb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Properties

class TagMaintenanceServiceTest {

    private fun db(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }

    @Test
    fun `rename keeps tag id and tagging and makes old name active alias`() {
        val database = db()
        val workId = IdFactory.random()
        database.works.insert(Work(id = workId, title = "work", createdAt = 1L))
        val tag = database.tags.resolveOrCreate("old_name", "general")!!
        database.taggings.upsert(
            Tagging(TagTargetKind.Work, workId, tag.id, TagSource.Manual, TagReview.Accepted, 1L),
        )

        val renamed = TagMaintenanceService(database).renameTag(tag.id, "new_name", now = 5L)

        assertEquals(tag.id, renamed.id)
        assertEquals("new_name", renamed.name)
        assertEquals(tag.id, database.tags.resolve("old_name")?.id)
        assertEquals(tag.id, database.taggings.forTarget(TagTargetKind.Work, workId).single().tagId)
    }

    @Test
    fun `merge migrates all references and resolves same-source tagging conflicts`() {
        val database = db()
        val source = database.tags.resolveOrCreate("old_source", "general")!!
        val target = database.tags.resolveOrCreate("new_target", "general")!!
        val work1 = IdFactory.random()
        val work2 = IdFactory.random()
        database.works.insert(Work(id = work1, title = "one", createdAt = 1L))
        database.works.insert(Work(id = work2, title = "two", createdAt = 2L))

        database.taggings.upsert(
            Tagging(TagTargetKind.Work, work1, source.id, TagSource.Manual, TagReview.Accepted, 1L),
        )
        database.taggings.upsert(
            Tagging(TagTargetKind.Work, work1, target.id, TagSource.Manual, TagReview.Rejected, 1L),
        )
        database.taggings.upsert(
            Tagging(TagTargetKind.Work, work2, source.id, TagSource.Import, TagReview.Accepted, 1L),
        )
        val sourceRecord2 = database.works.addSource(work2, "pixiv", "illust", "2")
        database.taggings.addOrigin(
            TaggingOrigin(
                TagTargetKind.Work,
                work2,
                source.id,
                TagSource.Import,
                sourceRecord2.id,
            ),
        )
        database.tags.putAlias("old_alias", source.id, "active")
        val sourceRecord = database.works.addSource(work1, "pixiv", "illust", "1")
        database.works.addSourceTag(sourceRecord.id, source.id, "raw", "tag")
        database.sourceTagMappings.save(
            SourceTagMapping(
                id = IdFactory.random(),
                site = "pixiv",
                rawName = "raw",
                status = SourceTagMappingStatus.Unique,
                mappedTagId = source.id,
                candidateTagIds = listOf(source.id),
                fetchedAt = 1L,
            ),
        )

        val result = TagMaintenanceService(database).merge(source.id, target.id)

        assertNull(database.tags.findById(source.id))
        assertEquals(target.id, database.tags.resolve("old_alias")?.id)
        assertEquals(target.id, database.tags.resolve("old_source")?.id)
        assertEquals(1, result.taggingsCollapsed)
        assertEquals(1, result.taggingsMoved)
        assertEquals(
            TagReview.Accepted,
            database.taggings.forTarget(TagTargetKind.Work, work1)
                .single { it.source == TagSource.Manual }.review,
        )
        assertEquals(
            target.id,
            database.taggings.forTarget(TagTargetKind.Work, work2).single().tagId,
        )
        assertEquals(
            listOf(target.id),
            database.taggings.originsFor(TagTargetKind.Work, work2).map { it.tagId },
        )
        assertEquals(
            target.id,
            database.works.sourceTags(sourceRecord.id).single().mappedTagId,
        )
        val mapping = database.sourceTagMappings.find("pixiv", "raw")!!
        assertEquals(target.id, mapping.mappedTagId)
        assertEquals(listOf(target.id), mapping.candidateTagIds)
    }
}
