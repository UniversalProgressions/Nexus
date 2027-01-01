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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkAssetFinalizerTest {

    @Test
    fun `finalize merges user layer and removes legacy Pool Work but keeps single Work`() {
        val root = Files.createTempDirectory("nexus-finalize-").toFile()
        try {
            val db = newDatabase()
            val poolWorkId = IdFactory.random()
            val workDir = File(root, "gallery/ab/cd/$poolWorkId")
            db.works.insert(
                Work(id = poolWorkId, title = "illust", kind = WorkKind.Sequence, createdAt = 1L),
            )
            val p0 = insertAsset(db, workDir, "p0.jpg", 1)
            val p1 = insertAsset(db, workDir, "p1.jpg", 2)
            db.works.addAsset(poolWorkId, p0, position = 0)
            db.works.addAsset(poolWorkId, p1, position = 1)
            db.works.addSource(
                poolWorkId,
                site = "pixiv",
                sourceKind = "illust",
                sourceId = "100",
                metadataJson = """{"page_count":2}""",
            )
            val sync = WorkPoolShadowSync(db).sync(poolWorkId, root, now = 10L)
            assertTrue(sync.describeFailure(), sync.ok)

            // 模拟影子迁移后旧 UI 继续写入的用户层。
            val legacyTag = db.tags.resolveOrCreate("旧 UI 标签", "general")!!
            db.taggings.upsert(
                Tagging(
                    TagTargetKind.Work,
                    poolWorkId,
                    legacyTag.id,
                    TagSource.Manual,
                    TagReview.Accepted,
                    50L,
                ),
            )
            db.artists.bindWorkArtist(poolWorkId, 5001L, origin = "manual", createdAt = 60L)
            db.userLayer.setWorkNote(poolWorkId, "旧备注", "旧标题")

            // 新 UI 已经在 Pool 用户层写了独立数据。
            val newTag = db.tags.resolveOrCreate("新 UI 标签", "general")!!
            db.taggings.upsert(
                Tagging(
                    TagTargetKind.Pool,
                    poolWorkId,
                    newTag.id,
                    TagSource.Manual,
                    TagReview.Accepted,
                    51L,
                ),
            )
            db.pools.setUserNote(poolWorkId, "新备注", null)
            db.pools.bindUserArtist(poolWorkId, 6001L)

            val singleWorkId = IdFactory.random()
            db.works.insert(
                Work(
                    id = singleWorkId,
                    title = "post",
                    kind = WorkKind.Standalone,
                    createdAt = 1L,
                ),
            )
            val singleAsset = insertAsset(db, File(root, "danbooru/aa/bb"), "post.jpg", 3, "danbooru")
            db.works.addAsset(singleWorkId, singleAsset)
            db.works.addSource(
                singleWorkId,
                site = "danbooru",
                sourceKind = "post",
                sourceId = "42",
            )

            val analysis = WorkAssetFinalizer(db).analyze(now = 100L)
            assertTrue(analysis.blockers.toString(), analysis.ready)
            assertEquals(listOf(poolWorkId), analysis.legacyPoolWorkIds)
            assertTrue(singleWorkId in analysis.retainedWorkIds)

            val report = WorkAssetFinalizer(db).finalize(now = 100L)

            assertTrue(report.blockers.toString(), report.verified)
            assertEquals(1, report.removedWorks)
            assertEquals(1, report.mergedUserArtists)
            assertNull(db.works.findById(poolWorkId))
            assertNotNull("Pool 本身必须保留", db.pools.findById(poolWorkId))
            assertNotNull("单图 Work 必须保留", db.works.findById(singleWorkId))
            assertEquals(
                listOf(p0, p1),
                db.pools.membersOf(poolWorkId).map { it.assetId },
            )
            assertEquals(
                setOf(5001L, 6001L),
                db.pools.userArtistsOf(poolWorkId).map { it.artistId }.toSet(),
            )
            val poolTagIds = db.taggings.forTarget(TagTargetKind.Pool, poolWorkId)
                .map { it.tagId }
                .toSet()
            assertTrue("旧 UI 标签必须合并进 Pool", legacyTag.id in poolTagIds)
            assertTrue("Pool 已有标签必须保留", newTag.id in poolTagIds)
            assertTrue(
                "旧 Work 的 tagging 必须清理",
                db.taggings.forTarget(TagTargetKind.Work, poolWorkId).isEmpty(),
            )
            val note = db.pools.userNoteOf(poolWorkId)!!
            assertEquals("新备注", note.note)
            assertEquals("旧标题", note.displayTitle)
            assertTrue(
                "旧 sidecar 文件保留给迁移/排错，不在这里删除",
                File(workDir, ".nexus-pool.json").isFile,
            )
            assertTrue(
                WorkAssetFinalizer(db).constraintViolations().isEmpty(),
            )
            assertEquals(0L, db.works.orphanWorkAssetCount())
            assertEquals(0L, db.works.orphanWorkSourceCount())
            assertTrue(db.works.members(poolWorkId).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `finalize explicitly clears child rows when foreign keys are disabled`() {
        val root = Files.createTempDirectory("nexus-finalize-no-fk-").toFile()
        try {
            val db = newDatabase(foreignKeys = false)
            val workId = IdFactory.random()
            val workDir = File(root, "gallery/ab/cd/$workId")
            db.works.insert(
                Work(id = workId, title = "illust", kind = WorkKind.Sequence, createdAt = 1L),
            )
            val p0 = insertAsset(db, workDir, "p0.jpg", 1)
            val p1 = insertAsset(db, workDir, "p1.jpg", 2)
            db.works.addAsset(workId, p0, position = 0)
            db.works.addAsset(workId, p1, position = 1)
            db.works.addSource(
                workId,
                site = "pixiv",
                sourceKind = "illust",
                sourceId = "100",
                metadataJson = """{"page_count":2}""",
            )
            assertTrue(WorkPoolShadowSync(db).sync(workId, root, now = 10L).ok)

            val report = WorkAssetFinalizer(db).finalize(now = 100L)

            assertTrue(report.blockers.toString(), report.verified)
            assertNull(db.works.findById(workId))
            assertEquals(0L, db.works.orphanWorkAssetCount())
            assertEquals(0L, db.works.orphanWorkSourceCount())
            assertTrue(db.works.members(workId).isEmpty())
            assertTrue(WorkAssetFinalizer(db).constraintViolations().isEmpty())
            // 与 rehearsal 一样在清理后的副本上验证 v12 唯一索引可建立。
            db.driver.execute(
                null,
                "CREATE UNIQUE INDEX test_work_asset_one_work ON work_asset(work_id)",
                0,
            )
            db.driver.execute(
                null,
                "CREATE UNIQUE INDEX test_work_asset_one_asset ON work_asset(asset_id)",
                0,
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `blocked analysis makes zero modifications`() {
        val root = Files.createTempDirectory("nexus-finalize-blocked-").toFile()
        try {
            val db = newDatabase()
            val workId = IdFactory.random()
            val workDir = File(root, "gallery/ab/cd/$workId")
            db.works.insert(
                Work(id = workId, title = "illust", kind = WorkKind.Sequence, createdAt = 1L),
            )
            val p0 = insertAsset(db, workDir, "p0.jpg", 1)
            val p1 = insertAsset(db, workDir, "p1.jpg", 2)
            db.works.addAsset(workId, p0, position = 0)
            db.works.addAsset(workId, p1, position = 1)
            db.works.addSource(
                workId,
                site = "pixiv",
                sourceKind = "illust",
                sourceId = "100",
                metadataJson = """{"page_count":2}""",
            )
            val tag = db.tags.resolveOrCreate("保持原样", "general")!!
            db.taggings.upsert(
                Tagging(
                    TagTargetKind.Work,
                    workId,
                    tag.id,
                    TagSource.Manual,
                    TagReview.Accepted,
                    1L,
                ),
            )

            val report = WorkAssetFinalizer(db).finalize(now = 100L)

            assertFalse(report.ready)
            assertTrue(report.blockers.any { "缺少对应 Pool" in it })
            assertEquals(0, report.removedWorks)
            assertNotNull(db.works.findById(workId))
            assertNull(db.pools.findById(workId))
            assertEquals(2, db.works.members(workId).size)
            assertEquals(1, db.taggings.forTarget(TagTargetKind.Work, workId).size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `single page gallery Work also becomes Pool projection and is removed`() {
        val root = Files.createTempDirectory("nexus-finalize-gallery-").toFile()
        try {
            val db = newDatabase()
            val workId = IdFactory.random()
            val workDir = File(root, "gallery/ab/cd/$workId")
            db.works.insert(
                Work(id = workId, title = "gallery", kind = WorkKind.Sequence, createdAt = 1L),
            )
            val asset = insertAsset(db, workDir, "p0.jpg", 1, "nhentai")
            db.works.addAsset(workId, asset)
            db.works.addSource(
                workId,
                site = "nhentai",
                sourceKind = "gallery",
                sourceId = "123",
            )
            val sync = WorkPoolShadowSync(db).sync(workId, root, now = 10L)
            assertTrue(sync.describeFailure(), sync.ok)

            val report = WorkAssetFinalizer(db).finalize(now = 100L)

            assertTrue(report.blockers.toString(), report.verified)
            assertEquals(listOf(workId), report.legacyPoolWorkIds)
            assertEquals(1, report.removedWorks)
            assertNull(db.works.findById(workId))
            assertNotNull(db.pools.findById(workId))
            assertEquals(listOf(asset), db.pools.membersOf(workId).map { it.assetId })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `shared Asset between retained Works blocks finalize`() {
        val root = Files.createTempDirectory("nexus-finalize-shared-").toFile()
        try {
            val db = newDatabase()
            val asset = insertAsset(db, File(root, "danbooru/aa/bb"), "post.jpg", 1, "danbooru")
            val first = IdFactory.random()
            val second = IdFactory.random()
            listOf(first to "1", second to "2").forEach { (workId, sourceId) ->
                db.works.insert(
                    Work(id = workId, title = "post", kind = WorkKind.Standalone, createdAt = 1L),
                )
                db.works.addAsset(workId, asset)
                db.works.addSource(
                    workId,
                    site = "danbooru",
                    sourceKind = "post",
                    sourceId = sourceId,
                )
            }

            val report = WorkAssetFinalizer(db).finalize(now = 100L)

            assertFalse(report.ready)
            assertEquals(0, report.removedWorks)
            assertTrue(report.blockers.any { "被多个 Work 引用" in it })
            assertNotNull(db.works.findById(first))
            assertNotNull(db.works.findById(second))
            assertEquals(1, WorkAssetFinalizer(db).constraintViolations().size)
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

    private fun newDatabase(foreignKeys: Boolean = true): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ${if (foreignKeys) "ON" else "OFF"}", 0)
        return NexusDatabase(driver)
    }
}
