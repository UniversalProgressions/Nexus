package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.TaggingOrigin
import io.github.universalprogressions.nexus.model.Work
import org.junit.Assert.assertEquals
import org.junit.Test

class TaggingOriginTest {

    @Test
    fun `canonical tag can retain contributing work sources`() {
        val db = newTestDatabase()
        val workId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "work", createdAt = 1L))
        val source = db.works.addSource(
            workId = workId,
            site = "nhentai",
            sourceKind = "gallery",
            sourceId = "1",
        )
        val tag = db.tags.resolveOrCreate("fox_ears", "general")!!
        db.taggings.upsert(
            Tagging(
                targetKind = TagTargetKind.Work,
                targetId = workId,
                tagId = tag.id,
                source = TagSource.Import,
                review = TagReview.Accepted,
                createdAt = 1L,
            ),
        )
        db.taggings.addOrigin(
            TaggingOrigin(
                targetKind = TagTargetKind.Work,
                targetId = workId,
                tagId = tag.id,
                source = TagSource.Import,
                workSourceId = source.id,
            ),
        )

        assertEquals(
            listOf(source.id),
            db.taggings.originsFor(TagTargetKind.Work, workId).map { it.workSourceId },
        )

        db.taggings.clearOriginsForWorkSource(source.id)
        assertEquals(emptyList<TaggingOrigin>(), db.taggings.originsFor(TagTargetKind.Work, workId))
    }
}
