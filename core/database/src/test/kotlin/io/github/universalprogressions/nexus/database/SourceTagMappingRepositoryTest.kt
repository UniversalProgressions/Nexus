package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.SourceTagMapping
import io.github.universalprogressions.nexus.model.SourceTagMappingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourceTagMappingRepositoryTest {

    @Test
    fun `unique and ambiguous mappings round trip and deleting a canonical tag clears only the mapping`() {
        val db = newTestDatabase()
        val fox = db.tags.resolveOrCreate("fox_ears", "general")!!
        val animal = db.tags.resolveOrCreate("animal_ears", "general")!!
        val unique = SourceTagMapping(
            id = IdFactory.random(),
            site = "pixiv",
            rawName = "狐耳",
            status = SourceTagMappingStatus.Unique,
            mappedTagId = fox.id,
            candidateTagIds = listOf(fox.id),
            fetchedAt = 10L,
        )
        val ambiguous = SourceTagMapping(
            id = IdFactory.random(),
            site = "pixiv",
            rawName = "野獣",
            status = SourceTagMappingStatus.Ambiguous,
            candidateTagIds = listOf(animal.id, fox.id),
            fetchedAt = 11L,
        )

        db.sourceTagMappings.save(unique)
        db.sourceTagMappings.save(ambiguous)

        val storedUnique = db.sourceTagMappings.find("pixiv", "狐耳")!!
        assertEquals(SourceTagMappingStatus.Unique, storedUnique.status)
        assertEquals(fox.id, storedUnique.mappedTagId)
        assertEquals(listOf(fox.id), storedUnique.candidateTagIds)
        val storedAmbiguous = db.sourceTagMappings.find("pixiv", "野獣")!!
        assertEquals(SourceTagMappingStatus.Ambiguous, storedAmbiguous.status)
        assertNull(storedAmbiguous.mappedTagId)
        assertEquals(listOf(animal.id, fox.id), storedAmbiguous.candidateTagIds)
        assertEquals(2, db.sourceTagMappings.all().size)

        db.driver.execute(
            null,
            "DELETE FROM tag WHERE id = X'${fox.id.toByteArray().joinToString("") { "%02x".format(it) }}'",
            0,
        )
        assertNull(db.sourceTagMappings.find("pixiv", "狐耳")!!.mappedTagId)
        assertEquals(SourceTagMappingStatus.Ambiguous, db.sourceTagMappings.find("pixiv", "野獣")!!.status)
    }
}
