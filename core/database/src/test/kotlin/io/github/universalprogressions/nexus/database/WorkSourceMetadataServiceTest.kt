package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkSourceMetadataServiceTest {

    @Test
    fun `attach e-hentai metadata and tags to an nhentai work`() {
        val db = newTestDatabase()
        val workId = IdFactory.random()
        db.works.insert(
            Work(
                id = workId,
                title = "comic",
                createdAt = 1L,
                source = WorkSource("nhentai", "691431"),
            ),
        )
        val service = WorkSourceMetadataService(db)
        val result = service.attach(
            workId = workId,
            source = WorkSourceMetadataService.SourceInput(
                site = "e-hentai",
                sourceKind = "gallery",
                sourceId = "12345",
                url = "https://e-hentai.org/g/12345/abcdef/",
                metadataJson = """{"title":"comic"}""",
            ),
            tags = listOf(
                WorkSourceMetadataService.TagInput("testtag", "general", "tag"),
                WorkSourceMetadataService.TagInput("someartist", "artist", "artist"),
            ),
            now = 100L,
        )

        assertTrue(result is WorkSourceMetadataService.Result.Attached)
        result as WorkSourceMetadataService.Result.Attached
        assertTrue(result.newSource)
        assertEquals(2, result.sourceTagsWritten)
        assertEquals(2, result.effectiveTagsAdded)
        assertEquals("e-hentai", result.source.site)
        assertEquals("gallery", result.source.sourceKind)

        assertEquals(2, db.works.sources(workId).size)
        assertEquals(workId, db.works.findWorkBySource("e-hentai", "gallery", "12345")?.id)
        val sourceTags = db.works.sourceTags(result.source.id)
        assertEquals(setOf("testtag" to "tag", "someartist" to "artist"), sourceTags.map {
            it.rawName to it.rawCategory
        }.toSet())
        assertTrue(db.works.tags(workId).any { it.first == "testtag" })
        assertTrue(db.works.tags(workId).any { it.first == "someartist" })
        assertEquals(
            setOf(result.source.id),
            db.taggings.originsFor(TagTargetKind.Work, workId)
                .filter { it.source == TagSource.Import }
                .map { it.workSourceId }
                .toSet(),
        )

        // attaching the same metadata again updates in place (no duplicate source/tag rows)
        val again = service.attach(
            workId = workId,
            source = WorkSourceMetadataService.SourceInput(
                site = "e-hentai",
                sourceKind = "gallery",
                sourceId = "12345",
                url = "https://e-hentai.org/g/12345/abcdef/",
                metadataJson = """{"title":"updated"}""",
            ),
            tags = listOf(
                WorkSourceMetadataService.TagInput("testtag", "general", "tag"),
            ),
            now = 200L,
        ) as WorkSourceMetadataService.Result.Attached
        assertFalse(again.newSource)
        assertEquals(2, db.works.sources(workId).size)
        assertEquals(2, db.works.sourceTags(result.source.id).size)
        assertEquals("""{"title":"updated"}""", db.works.sources(workId).first { it.site == "e-hentai" }.metadataJson)
    }

    @Test
    fun `a source already attached to another work is reported as a conflict`() {
        val db = newTestDatabase()
        val workA = IdFactory.random()
        val workB = IdFactory.random()
        db.works.insert(Work(id = workA, title = "A", source = WorkSource("nhentai", "1")))
        db.works.insert(Work(id = workB, title = "B", source = WorkSource("nhentai", "2")))
        val service = WorkSourceMetadataService(db)

        val conflict = service.attach(
            workId = workA,
            source = WorkSourceMetadataService.SourceInput(
                site = "nhentai",
                sourceKind = "gallery",
                sourceId = "2",
            ),
            tags = listOf(WorkSourceMetadataService.TagInput("shouldnotbeadded")),
        )

        assertTrue(conflict is WorkSourceMetadataService.Result.Conflict)
        assertEquals(workB, (conflict as WorkSourceMetadataService.Result.Conflict).existingWorkId)
        assertEquals(1, db.works.sources(workA).size)
        assertEquals(1, db.works.sources(workB).size)
        assertTrue(db.works.tags(workA).isEmpty())
    }

    @Test
    fun `import projection does not overwrite a manual tag`() {
        val db = newTestDatabase()
        val workId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "manual", source = WorkSource("nhentai", "3")))
        val tag = db.tags.resolveOrCreate("manualtag", "general")!!
        db.taggings.upsert(
            Tagging(
                targetKind = TagTargetKind.Work,
                targetId = workId,
                tagId = tag.id,
                source = TagSource.Manual,
                review = TagReview.Accepted,
                createdAt = 1L,
            ),
        )

        val result = WorkSourceMetadataService(db).attach(
            workId = workId,
            source = WorkSourceMetadataService.SourceInput("e-hentai", "gallery", "999"),
            tags = listOf(WorkSourceMetadataService.TagInput("manualtag", "general", "tag")),
        ) as WorkSourceMetadataService.Result.Attached

        assertEquals(1, result.effectiveTagsAdded)
        val tags = db.taggings.forTarget(TagTargetKind.Work, workId)
        assertTrue(tags.any { it.source == TagSource.Manual })
        assertTrue(tags.any { it.source == TagSource.Import })
        assertEquals(2, tags.size)
    }
}
