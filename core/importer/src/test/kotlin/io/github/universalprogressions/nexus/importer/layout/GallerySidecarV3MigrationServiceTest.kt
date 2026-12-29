package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.model.DanbooruArtist
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.model.WorkSource
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties

class GallerySidecarV3MigrationServiceTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `exports UUID, source tags, manual tags and artists before DB reset`() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val db = NexusDatabase(driver)
        val hasher = Sha256Hasher()

        val dir = tmp.newFolder("legacy")
        File(dir, "2.jpg").writeText("page two")
        File(dir, "1.jpg").writeText("page one")
        val sidecarFile = File(dir, ".nexus.json")
        sidecarFile.writeText(
            LibrarySidecar.encode(
                LibrarySidecar(
                    site = "nhentai",
                    workId = "691431",
                    kind = "gallery",
                    title = "old title",
                    files = listOf(
                        LibrarySidecar.FileRef("2.jpg"),
                        LibrarySidecar.FileRef("1.jpg"),
                    ),
                    tags = listOf(LibrarySidecar.Tag("legacy tag", "general")),
                ),
            ),
        )

        val workId = io.github.universalprogressions.nexus.model.IdFactory.random()
        db.works.insert(
            Work(
                id = workId,
                title = "current title",
                kind = WorkKind.Sequence,
                createdAt = 1L,
                source = WorkSource("nhentai", "691431"),
                layout = WorkLayout.Folder,
                folderPath = dir.absolutePath,
                sidecarPath = sidecarFile.absolutePath,
            ),
        )
        val source = db.works.sources(workId).single()
        db.works.updateSourceMetadata(
            source.id,
            "https://nhentai.net/g/691431",
            """{"id":691431,"tags":[{"name":"embedded"}],"titles":{"english":"t"}}""",
            123L,
        )
        db.works.addSourceTag(
            source.id,
            tagId = null,
            rawName = "legacy tag",
            rawCategory = "tag",
            sourceTagId = "42",
        )

        val manual = db.tags.resolveOrCreate("manual_tag", "general")!!
        db.taggings.upsert(
            Tagging(
                TagTargetKind.Work, workId, manual.id, TagSource.Manual, TagReview.Accepted, 1L,
            ),
        )
        db.artists.save(DanbooruArtist(id = 148975, name = "artist"))
        db.artists.bindWorkArtist(workId, 148975, "manual")

        val service = GallerySidecarV3MigrationService(db, hasher)
        val outcome = service.migrateWork(workId)
        assertTrue(outcome is GallerySidecarV3MigrationService.Outcome.Migrated)

        val text = sidecarFile.readText()
        assertNull(LibrarySidecar.decodeOrNull(text))
        val v3 = GallerySidecarV3.decodeOrNull(text)!!
        assertEquals(workId.asUuidString(), v3.work.id)
        assertEquals("current title", v3.work.title)
        assertEquals("sequence", v3.work.kind)
        assertEquals("nhentai", v3.fileSourceSite)
        assertEquals(listOf("2.jpg", "1.jpg"), v3.files.map { it.name })
        assertTrue(v3.files.all { it.sha256.length == 64 })

        val sourceV3 = v3.sources.single()
        assertEquals(123L, sourceV3.fetchedAt)
        assertEquals("nhentai.gallery.v1", sourceV3.metadata!!["payload_schema"]!!.toString().trim('"'))
        assertNull(sourceV3.metadata!!["tags"])
        assertEquals("legacy tag", sourceV3.tags.single().rawName)
        assertEquals("tag", sourceV3.tags.single().rawCategory)
        assertEquals("42", sourceV3.tags.single().sourceTagId)
        assertEquals(listOf("manual_tag"), v3.userTags.map { it.name })
        assertEquals("manual", v3.artists.single().origin)
        assertEquals(148975L, v3.artists.single().artistId)

        assertTrue(service.migrateWork(workId) is GallerySidecarV3MigrationService.Outcome.AlreadyCurrent)
        assertEquals(text, sidecarFile.readText())
        assertTrue(File(dir, ".nexus.json.part").exists().not())
    }
}
