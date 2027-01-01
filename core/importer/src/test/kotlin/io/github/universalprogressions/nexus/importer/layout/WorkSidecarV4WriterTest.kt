package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.nio.file.Files
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkSidecarV4WriterTest {

    @Test
    fun `writes Danbooru Work v4 sidecar with source parents and without user layer`() {
        val root = Files.createTempDirectory("nexus-work-sidecar-").toFile()
        try {
            val db = newDatabase()
            val parent = IdFactory.random()
            val child = IdFactory.random()
            db.works.insert(Work(id = parent, title = "parent", kind = WorkKind.Standalone, createdAt = 1L))
            db.works.insert(Work(id = child, title = "child", kind = WorkKind.Standalone, createdAt = 2L))
            db.works.addSource(parent, site = "danbooru", sourceKind = "post", sourceId = "10")
            db.works.addEdge(parent, child)
            val source = db.works.addSource(
                child,
                site = "danbooru",
                sourceKind = "post",
                sourceId = "11",
                url = "https://danbooru.donmai.us/posts/11",
                metadataJson = """{"rating":"g"}""",
            )
            val rawTag = db.tags.resolveOrCreate("fox_ears", "general")!!
            db.works.addSourceTag(source.id, rawTag.id, "fox_ears", "general")
            val userTag = db.tags.resolveOrCreate("待临摹", "general")!!
            db.taggings.upsert(
                Tagging(TagTargetKind.Work, child, userTag.id, TagSource.Manual, TagReview.Accepted, 1L),
            )
            db.artists.bindWorkArtist(child, 1L, origin = "danbooru_tag")
            db.artists.bindWorkArtist(child, 2L, origin = "manual")
            val assetId = insertAsset(db, root, "posts/11.jpg", 1)
            db.works.addAsset(child, assetId)
            val oldSidecar = File(root, "posts/.nexus.json")
            oldSidecar.writeText("old")

            val file = WorkSidecarV4Writer(db).write(child)

            assertEquals(File(root, "posts/11.jpg.nexus-work.json").absolutePath, file.absolutePath)
            assertTrue(oldSidecar.isFile)
            assertEquals("old", oldSidecar.readText())
            val decoded = WorkSidecarV4.decodeOrNull(file.readText(Charsets.UTF_8))!!
            assertEquals(child.asUuidString(), decoded.work.id)
            assertEquals("11.jpg", decoded.asset.name)
            assertEquals("danbooru", decoded.asset.fileSourceSite)
            assertEquals("11", decoded.sources.single().sourceId)
            assertEquals(listOf("fox_ears"), decoded.sources.single().tags.map { it.rawName })
            assertEquals("danbooru.post.v1", decoded.sources.single().metadata!!["payload_schema"].toString().trim('"'))
            assertEquals(listOf(1L), decoded.artists.map { it.artistId })
            assertEquals("10", decoded.sourceParents.single().sourceId)
            assertFalse("user tags must not enter Work sidecar", "待临摹" in file.readText())
            assertFalse("manual user artist must not enter Work sidecar", "\"origin\": \"manual\"" in file.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `multi Asset Work is rejected and no Work sidecar is written`() {
        val root = Files.createTempDirectory("nexus-work-sidecar-").toFile()
        try {
            val db = newDatabase()
            val work = IdFactory.random()
            db.works.insert(Work(id = work, title = "multi", kind = WorkKind.Sequence, createdAt = 1L))
            db.works.addAsset(work, insertAsset(db, root, "p0.jpg", 1))
            db.works.addAsset(work, insertAsset(db, root, "p1.jpg", 2))
            assertNull(WorkSidecarV4Builder.build(db, work))
            assertTrue(runCatching { WorkSidecarV4Writer(db).write(work) }.isFailure)
            assertFalse(File(root, "p0.jpg.nexus-work.json").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun insertAsset(
        db: NexusDatabase,
        root: File,
        relative: String,
        seed: Int,
    ): io.github.universalprogressions.nexus.model.Id {
        val id = IdFactory.random()
        val file = File(root, relative)
        file.parentFile.mkdirs()
        file.writeBytes("img$seed".toByteArray())
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(ByteArray(32) { seed.toByte() }),
                indexedAt = 1L,
                byteSize = file.length(),
                fileSourceSite = "danbooru",
            ),
        )
        db.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = id,
                deviceId = "local",
                path = file.absolutePath,
                rootId = "shared",
                size = file.length(),
                mtimeSeconds = 1L,
                kind = LocationKind.Managed,
                isPrimary = true,
            ),
        )
        return id
    }

    private fun newDatabase(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }
}
