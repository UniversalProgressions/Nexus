package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDataBackupFilesTest {

    @Test
    fun `export writes listable backup and restore brings user layer back`() {
        val root = Files.createTempDirectory("nexus-user-backup-").toFile()
        try {
            val db = newDatabase()
            val workId = IdFactory.random()
            db.works.insert(
                Work(id = workId, title = "work", kind = WorkKind.Standalone, createdAt = 1L),
            )
            val tag = db.tags.resolveOrCreate("backup_tag", "general")!!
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
            db.userLayer.setWorkNote(workId, "backup note", "backup title")
            val assetId = insertAsset(db, root)
            val poolId = IdFactory.random()
            db.pools.insert(
                Pool(
                    id = poolId,
                    title = "我的合集",
                    kind = PoolKind.CustomCollection,
                    authority = PoolAuthority.User,
                    createdAt = 2L,
                ),
            )
            db.pools.addMember(poolId, assetId)

            val files = UserDataBackupFiles(db, root, clock = { 10_000L })
            val exported = files.export()

            assertTrue(exported.file.isFile)
            assertEquals(
                File(File(root, "backups"), "user-data-19700101T000010Z.json").absolutePath,
                exported.file.absolutePath,
            )
            assertEquals(listOf(exported.file.absolutePath), files.list().map { it.absolutePath })
            assertTrue(exported.backup.works.any { it.id == workId.asUuidString() })
            assertTrue(exported.backup.userPools.any { it.id == poolId.asUuidString() })
            assertEquals("backup note", exported.backup.works.single().note)

            // 模拟用户数据丢失，再从未损坏的备份恢复。
            db.taggings.deleteForTarget(TagTargetKind.Work, workId)
            db.taggings.deleteForTarget(TagTargetKind.Pool, poolId)
            db.pools.delete(poolId)

            val report = files.restore(exported.file, now = 20_000L)

            assertEquals(1, report.restoredWorks)
            assertEquals(1, report.restoredUserPools)
            assertTrue(
                db.taggings.forTarget(TagTargetKind.Work, workId).any { it.tagId == tag.id },
            )
            assertEquals("backup note", db.userLayer.workNoteOf(workId)?.note)
            assertNotNull(db.pools.findById(poolId))
            assertEquals(listOf(assetId), db.pools.membersOf(poolId).map { it.assetId })
            assertEquals(exported.backup, files.read(exported.file))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `invalid backup file is rejected before touching database`() {
        val root = Files.createTempDirectory("nexus-user-backup-invalid-").toFile()
        try {
            val db = newDatabase()
            val workId = IdFactory.random()
            db.works.insert(
                Work(id = workId, title = "work", kind = WorkKind.Standalone, createdAt = 1L),
            )
            val tag = db.tags.resolveOrCreate("keep_tag", "general")!!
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
            val backups = File(root, "backups").apply { mkdirs() }
            val broken = File(backups, "user-data-broken.json").apply {
                writeText("""{"format":"not-nexus","schema":99}""")
            }
            val files = UserDataBackupFiles(db, root)

            val error = runCatching { files.restore(broken) }.exceptionOrNull()

            assertTrue(error is IllegalArgumentException)
            assertTrue("按文件名枚举会列出它，由 read() 负责拒绝损坏内容", files.list().contains(broken))
            assertEquals(1, db.taggings.forTarget(TagTargetKind.Work, workId).size)
            assertNotNull(db.tags.findById(tag.id))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun insertAsset(db: NexusDatabase, root: File): io.github.universalprogressions.nexus.model.Id {
        val id = IdFactory.random()
        val file = File(root, "asset.jpg").apply { writeBytes("asset".toByteArray()) }
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(ByteArray(32) { 1 }),
                indexedAt = 1L,
                byteSize = file.length(),
                fileSourceSite = "local",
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
