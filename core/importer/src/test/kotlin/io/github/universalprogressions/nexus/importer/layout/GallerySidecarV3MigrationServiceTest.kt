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

    private fun newDb(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }

    @Test
    fun `exports UUID, source tags, manual tags and artists before DB reset`() {
        val db = newDb()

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

        val service = GallerySidecarV3MigrationService(db)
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

    @Test
    fun `v3 export can rebuild the work into an empty database`() = runTest {
        val oldDb = newDb()
        val root = tmp.newFolder("Nexus")
        val workId = io.github.universalprogressions.nexus.model.IdFactory.random()
        val uuid = workId.asUuidString()
        val dir = File(root, "gallery/${uuid.take(2)}/${uuid.drop(2).take(2)}/$uuid")
            .apply { mkdirs() }
        File(dir, "1.jpg").writeText("aaa")
        File(dir, "2.jpg").writeText("bbb")
        val sidecarFile = File(dir, ".nexus.json")
        sidecarFile.writeText(
            LibrarySidecar.encode(
                LibrarySidecar(
                    site = "nhentai",
                    workId = "691431",
                    kind = "gallery",
                    title = "old",
                    files = listOf(
                        LibrarySidecar.FileRef("2.jpg"),
                        LibrarySidecar.FileRef("1.jpg"),
                    ),
                    tags = listOf(LibrarySidecar.Tag("artist_tag", "artist")),
                ),
            ),
        )
        oldDb.works.insert(
            Work(
                id = workId,
                title = "rebuilt",
                kind = WorkKind.Sequence,
                createdAt = 1L,
                source = WorkSource("nhentai", "691431"),
                layout = WorkLayout.Folder,
                folderPath = dir.absolutePath,
                sidecarPath = sidecarFile.absolutePath,
            ),
        )
        val source = oldDb.works.sources(workId).single()
        val artistTag = oldDb.tags.resolveOrCreate("artist_tag", "artist")!!
        oldDb.works.addSourceTag(
            source.id,
            artistTag.id,
            "artist_tag",
            "artist",
        )
        val manual = oldDb.tags.resolveOrCreate("manual_tag", "general")!!
        oldDb.taggings.upsert(
            Tagging(
                TagTargetKind.Work, workId, manual.id, TagSource.Manual, TagReview.Accepted, 1L,
            ),
        )
        oldDb.artists.save(DanbooruArtist(id = 148975, name = "artist"))
        oldDb.artists.bindWorkArtist(workId, 148975, "manual")

        val migration = GallerySidecarV3MigrationService(oldDb).migrateWork(workId)
        assertTrue(migration is GallerySidecarV3MigrationService.Outcome.Migrated)

        // 模拟卸载/DB 丢失：一个完全空的新库只靠磁盘 sidecar 重建。
        val newDb = newDb()
        val result = LibraryRecovery(newDb, Sha256Hasher(), "device", "root").recover(root)
        assertEquals(1, result.worksRecovered)
        val work = newDb.works.findById(workId)!!
        assertEquals("rebuilt", work.title)
        assertEquals("nhentai", work.source?.site)
        assertEquals(
            listOf("2.jpg", "1.jpg"),
            newDb.works.members(workId).map { File(it.path!!).name },
        )
        assertEquals(
            setOf("artist_tag", "manual_tag"),
            newDb.works.tags(workId).map { it.first }.toSet(),
        )
        val raw = newDb.works.sourceTags(newDb.works.sources(workId).single().id).single()
        assertEquals("artist_tag", raw.rawName)
        assertEquals(artistTag.id, raw.mappedTagId)
        assertEquals(listOf(148975L), newDb.artists.workArtists(workId).map { it.artistId })
    }

    @Test
    fun `danbooru post sidecars are left to their special format`() {
        val db = newDb()
        val root = tmp.newFolder("Nexus")
        val dir = File(root, "danbooru/aa/bb").apply { mkdirs() }
        val sidecar = File(dir, "abc.json").apply { writeText("not a gallery sidecar") }
        val workId = io.github.universalprogressions.nexus.model.IdFactory.random()
        db.works.insert(
            Work(
                id = workId,
                title = "post",
                createdAt = 1L,
                source = WorkSource("danbooru", "1"),
                layout = WorkLayout.Flat,
                sidecarPath = sidecar.absolutePath,
            ),
        )

        val outcome = GallerySidecarV3MigrationService(db).migrateWork(workId)

        assertEquals(GallerySidecarV3MigrationService.Outcome.NoSidecar, outcome)
        assertEquals("not a gallery sidecar", sidecar.readText())
    }
}
