package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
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
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkPoolShadowSyncTest {

    @Test
    fun `Danbooru pool sidecar goes under the library root`() {
        val root = Files.createTempDirectory("nexus-sync-danbooru-pool-").toFile()
        try {
            val db = newDatabase()
            val workId = IdFactory.random()
            val workDir = File(root, "imports/group")
            db.works.insert(
                Work(id = workId, title = "pool", kind = WorkKind.Sequence, createdAt = 1L),
            )
            val p0 = insertAsset(db, workDir, "1.jpg", 1, site = "danbooru")
            val p1 = insertAsset(db, workDir, "2.jpg", 2, site = "danbooru")
            db.works.addAsset(workId, p0, position = 0)
            db.works.addAsset(workId, p1, position = 1)
            db.works.addSource(
                workId,
                site = "danbooru",
                sourceKind = "pool",
                sourceId = "12345",
            )

            val outcome = WorkPoolShadowSync(db).sync(workId, root, now = 10L)

            assertTrue(outcome.describeFailure(), outcome.ok)
            assertTrue(
                File(root, "danbooru/pools/12345/.nexus-pool.json").isFile,
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `single page Pixiv work writes v4 Work sidecar and no Pool`() {
        val root = Files.createTempDirectory("nexus-sync-work-").toFile()
        try {
            val db = newDatabase()
            val workId = IdFactory.random()
            val workDir = File(root, "pixiv/123")
            db.works.insert(
                Work(id = workId, title = "single", kind = WorkKind.Standalone, createdAt = 1L),
            )
            val asset = insertAsset(db, workDir, "p0.jpg", 1)
            db.works.addAsset(workId, asset)
            db.works.addSource(
                workId,
                site = "pixiv",
                sourceKind = "illust",
                sourceId = "123",
                metadataJson = """{"page_count":1}""",
            )

            val outcome = WorkPoolShadowSync(db).sync(workId, root, now = 10L)

            assertTrue(outcome.describeFailure(), outcome.ok)
            assertTrue(db.pools.findById(workId) == null)
            assertEquals(
                listOf(File(workDir, "p0.jpg.nexus-work.json").absolutePath),
                outcome.workSidecarFiles,
            )
            assertTrue(File(workDir, "p0.jpg.nexus-work.json").isFile)
            assertFalse(File(workDir, ".nexus-pool.json").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `resync refreshes Pool members and source layer without touching user layer`() {
        val root = Files.createTempDirectory("nexus-sync-pool-").toFile()
        try {
            val db = newDatabase()
            val workId = IdFactory.random()
            val workDir = File(root, "gallery/a1/b2/$workId")
            db.works.insert(
                Work(id = workId, title = "old", kind = WorkKind.Sequence, createdAt = 1L),
            )
            val p0 = insertAsset(db, workDir, "p0.jpg", 1)
            val p1 = insertAsset(db, workDir, "p1.jpg", 2)
            db.works.addAsset(workId, p0, position = 0)
            db.works.addAsset(workId, p1, position = 1)
            val source = db.works.addSource(
                workId,
                site = "pixiv",
                sourceKind = "illust",
                sourceId = "123",
                metadataJson = """{"page_count":2}""",
            )
            db.works.addSourceTag(
                source.id,
                tagId = null,
                rawName = "first",
                rawCategory = null,
            )
            val sync = WorkPoolShadowSync(db)
            val first = sync.sync(workId, root, now = 10L)
            assertTrue(first.describeFailure(), first.ok)
            assertTrue(File(workDir, ".nexus-pool.json").isFile)
            assertEquals(listOf(p0, p1), db.pools.membersOf(workId).map { it.assetId })

            // Pool 已存在后，在新模型用户层写入独立数据。
            val userTag = db.tags.resolveOrCreate("待临摹", "general")!!
            db.taggings.upsert(
                Tagging(
                    TagTargetKind.Pool,
                    workId,
                    userTag.id,
                    TagSource.Manual,
                    TagReview.Accepted,
                    1L,
                ),
            )
            db.pools.setUserNote(workId, "note", "display")
            db.pools.bindUserArtist(workId, 77L)

            // 模拟更新：新增一页、更新来源 metadata 和来源 tags。
            val p2 = insertAsset(db, workDir, "p2.jpg", 3)
            db.works.addAsset(workId, p2, position = 2)
            db.works.updateSourceMetadata(
                source.id,
                url = "https://www.pixiv.net/artworks/123",
                metadataJson = """{"page_count":3,"title":"new"}""",
                fetchedAt = 20L,
            )
            db.works.addSourceTag(
                source.id,
                tagId = null,
                rawName = "second",
                rawCategory = null,
            )

            val second = sync.sync(workId, root, now = 20L)

            assertTrue(second.describeFailure(), second.ok)
            assertEquals(
                "旧 Pool 存在时也必须按最新 Work 成员刷新",
                listOf(p0, p1, p2),
                db.pools.membersOf(workId).map { it.assetId },
            )
            val poolSource = db.pools.sourcesOf(workId).single()
            assertTrue("metadata 应刷新", "new" in poolSource.metadataJson.orEmpty())
            assertEquals(
                listOf("first", "second"),
                db.pools.tagsOfSource(poolSource.id).map { it.rawName }.sorted(),
            )
            val sidecarText = File(workDir, ".nexus-pool.json").readText(Charsets.UTF_8)
            assertTrue("来源 tags 应进入 sidecar", "\"second\"" in sidecarText)
            assertFalse("用户 tags 不进入 sidecar", "待临摹" in sidecarText)
            assertEquals("用户注释不被同步覆盖", "note", db.pools.userNoteOf(workId)?.note)
            assertEquals(
                "用户 artists 不被同步覆盖",
                listOf(77L),
                db.pools.userArtistsOf(workId).map { it.artistId },
            )
            assertEquals(
                "Pool 用户 tagging 不被同步删除",
                1,
                db.taggings.forTarget(TagTargetKind.Pool, workId).size,
            )
            assertEquals(
                listOf("p0.jpg", "p1.jpg", "p2.jpg"),
                PoolSidecarV4.decodeOrNull(sidecarText)!!.members.map { it.name },
            )
        } finally {
            root.deleteRecursively()
        }
    }

    private fun insertAsset(
        db: NexusDatabase,
        dir: File,
        name: String,
        seed: Int,
        site: String = "pixiv",
    ): Id {
        val id = IdFactory.random()
        dir.mkdirs()
        val file = File(dir, name)
        file.writeBytes("img$seed".toByteArray())
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(ByteArray(32) { seed.toByte() }),
                indexedAt = 1L,
                byteSize = file.length(),
                fileSourceSite = site,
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
