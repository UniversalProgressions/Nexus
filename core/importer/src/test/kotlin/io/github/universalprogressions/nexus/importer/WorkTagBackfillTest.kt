package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkSource
import io.github.universalprogressions.nexus.sqlite.NexusDb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Properties

class WorkTagBackfillTest {

    private fun db(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }

    @Test
    fun `source tags are projected without parsing a sidecar file`() {
        val database = db()
        val workId = IdFactory.random()
        database.works.insert(
            Work(
                id = workId,
                title = "work",
                source = WorkSource("nhentai", "1"),
                createdAt = 1L,
            ),
        )
        val source = database.works.sources(workId).single()
        database.works.addSourceTag(
            source.id,
            tagId = null,
            rawName = "artist_name",
            rawCategory = "artist",
        )

        assertEquals(1, WorkTagBackfill(database).backfill(workId))
        assertEquals(listOf("artist_name"), database.works.tags(workId).map { it.first })
        assertEquals(
            "artist",
            database.works.tags(workId).single().second.wireName,
        )
        assertTrue(database.works.sourceTags(source.id).single().mappedTagId != null)
        assertEquals(
            listOf(source.id),
            database.taggings.originsFor(TagTargetKind.Work, workId).map { it.workSourceId },
        )
        assertEquals(0, WorkTagBackfill(database).backfill(workId))
    }

    @Test
    fun `unmapped pixiv raw tags are not turned into canonical tags`() {
        val database = db()
        val workId = IdFactory.random()
        database.works.insert(
            Work(
                id = workId,
                title = "work",
                source = WorkSource("pixiv", "2"),
                createdAt = 1L,
            ),
        )
        val source = database.works.sources(workId).single()
        database.works.addSourceTag(
            source.id,
            tagId = null,
            rawName = "狐耳",
            rawCategory = null,
        )

        assertEquals(0, WorkTagBackfill(database).backfill(workId))
        assertTrue(database.works.tags(workId).isEmpty())
        assertNull(database.works.sourceTags(source.id).single().mappedTagId)
    }
}
