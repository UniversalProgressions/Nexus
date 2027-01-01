package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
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

class AssetDeleterTest {

    @Test
    fun `bare managed asset deletes database rows and files`() {
        val root = Files.createTempDirectory("nexus-asset-delete-").toFile()
        try {
            val db = newDatabase()
            val assetId = insertAsset(db, root, "a.jpg", 1, LocationKind.Managed)
            val file = File(root, "a.jpg")
            assertTrue(file.isFile)

            val deleter = AssetDeleter(db)
            val plan = deleter.plan(assetId)!!

            assertTrue(plan.blockers.toString(), plan.canDelete)
            assertEquals(listOf(file.absolutePath), plan.files.map { it.absolutePath })
            val result = deleter.execute(plan)

            assertTrue(result.deletedDatabaseRows)
            assertEquals(1, result.deletedFiles)
            assertTrue(result.failedFiles.isEmpty())
            assertFalse(file.exists())
            assertNull(db.assets.findById(assetId))
            assertTrue(db.assets.locationsOf(assetId).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `asset in user Pool is blocked and untouched`() {
        val root = Files.createTempDirectory("nexus-asset-delete-pool-").toFile()
        try {
            val db = newDatabase()
            val assetId = insertAsset(db, root, "a.jpg", 1, LocationKind.Managed)
            val poolId = IdFactory.random()
            db.pools.insert(
                Pool(
                    id = poolId,
                    title = "pool",
                    kind = PoolKind.CustomCollection,
                    authority = PoolAuthority.User,
                    createdAt = 1L,
                ),
            )
            db.pools.addMember(poolId, assetId)

            val deleter = AssetDeleter(db)
            val plan = deleter.plan(assetId)!!

            assertFalse(plan.canDelete)
            assertEquals(listOf(poolId), plan.poolIds)
            assertTrue(plan.blockers.any { "Pool 引用" in it })
            assertTrue(runCatching { deleter.execute(plan) }.isFailure)
            assertTrue(File(root, "a.jpg").isFile)
            assertTrue(db.assets.findById(assetId) != null)
            assertEquals(listOf(assetId), db.pools.membersOf(poolId).map { it.assetId })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `asset owned by a Work is blocked`() {
        val root = Files.createTempDirectory("nexus-asset-delete-work-").toFile()
        try {
            val db = newDatabase()
            val assetId = insertAsset(db, root, "a.jpg", 1, LocationKind.Managed)
            val workId = IdFactory.random()
            db.works.insert(
                Work(id = workId, title = "work", kind = WorkKind.Standalone, createdAt = 1L),
            )
            db.works.addAsset(workId, assetId)

            val deleter = AssetDeleter(db)
            val plan = deleter.plan(assetId)!!

            assertFalse(plan.canDelete)
            assertTrue(plan.blockers.any { "属于 Work" in it })
            assertTrue(runCatching { deleter.execute(plan) }.isFailure)
            assertTrue(db.works.findById(workId) != null)
            assertTrue(db.assets.findById(assetId) != null)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `original location file is never deleted`() {
        val root = Files.createTempDirectory("nexus-asset-delete-original-").toFile()
        try {
            val db = newDatabase()
            val assetId = insertAsset(db, root, "a.jpg", 1, LocationKind.Original)
            val file = File(root, "a.jpg")

            val deleter = AssetDeleter(db)
            val plan = deleter.plan(assetId)!!

            assertTrue(plan.canDelete)
            assertTrue(plan.files.isEmpty())
            assertEquals(1, plan.keptOriginalLocations)
            val result = deleter.execute(plan)

            assertEquals(0, result.deletedFiles)
            assertTrue("Original 文件是用户自己的文件，必须保留", file.isFile)
            assertNull(db.assets.findById(assetId))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun insertAsset(
        db: NexusDatabase,
        dir: File,
        name: String,
        seed: Int,
        kind: LocationKind,
    ): Id {
        val id = IdFactory.random()
        val file = File(dir, name)
        file.writeBytes("img$seed".toByteArray())
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(ByteArray(32) { seed.toByte() }),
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
                kind = kind,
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
