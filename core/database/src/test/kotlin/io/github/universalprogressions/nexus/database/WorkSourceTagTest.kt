package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkSourceTagTest {

    @Test
    fun `raw tags can be stored without a canonical mapping and update in place`() {
        val db = newTestDatabase()
        val workId = IdFactory.random()
        db.works.insert(
            Work(
                id = workId,
                title = "work",
                createdAt = 1L,
                source = WorkSource("nhentai", "1"),
            ),
        )
        val source = db.works.sources(workId).single()

        val raw = db.works.addSourceTag(
            workSourceId = source.id,
            tagId = null,
            rawName = "未映射标签",
            rawCategory = "female",
            translatedName = "unmapped",
            sourceTagId = "raw-1",
        )
        assertNull(raw.mappedTagId)
        assertEquals("未映射标签", db.works.sourceTags(source.id).single().rawName)

        val mapped = db.tags.resolveOrCreate("mapped_tag", "general")!!
        val updated = db.works.addSourceTag(
            workSourceId = source.id,
            tagId = mapped.id,
            rawName = "未映射标签",
            rawCategory = "character",
            translatedName = "mapped",
            sourceTagId = "raw-2",
        )

        assertEquals(raw.id, updated.id)
        val stored = db.works.sourceTags(source.id).single()
        assertEquals(raw.id, stored.id)
        assertEquals(mapped.id, stored.mappedTagId)
        assertEquals("character", stored.rawCategory)
        assertEquals("mapped", stored.translatedName)
        assertEquals("raw-2", stored.sourceTagId)

        db.driver.execute(
            null,
            "DELETE FROM tag WHERE id = X'${mapped.id.toByteArray().joinToString("") { "%02x".format(it) }}'",
            0,
        )
        assertNull(db.works.sourceTags(source.id).single().mappedTagId)
    }
}
