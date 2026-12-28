package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkSource
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkSourceTagBackfillTest {

    @Test
    fun `legacy nhentai import tags are copied to work_source_tag without manual tags`() {
        val db = newTestDatabase()
        val workId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "legacy", source = WorkSource("nhentai", "691431")))
        val source = db.works.sources(workId).single()
        val imported = db.tags.resolveOrCreate("oldtag", "general")!!
        val manual = db.tags.resolveOrCreate("manualtag", "general")!!
        db.taggings.upsert(
            Tagging(TagTargetKind.Work, workId, imported.id, TagSource.Import, TagReview.Accepted, 1L),
        )
        db.taggings.upsert(
            Tagging(TagTargetKind.Work, workId, manual.id, TagSource.Manual, TagReview.Accepted, 1L),
        )

        val result = WorkSourceTagBackfill.run(db)

        assertEquals(1, result.sources)
        assertEquals(1, result.tags)
        val tags = db.works.sourceTags(source.id)
        assertEquals(listOf("oldtag"), tags.map { it.rawName })
        assertEquals("general", tags.single().rawCategory)

        val again = WorkSourceTagBackfill.run(db)
        assertEquals(0, again.sources)
        assertEquals(0, again.tags)
        assertEquals(1, db.works.sourceTags(source.id).size)
    }
}
