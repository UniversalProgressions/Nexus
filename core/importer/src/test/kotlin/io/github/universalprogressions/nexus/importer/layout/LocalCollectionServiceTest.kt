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
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalCollectionServiceTest {

    @Test
    fun `copies source Asset into local hash store using local-only dedup`() {
        val libraryRoot = Files.createTempDirectory("nexus-local-collection-").toFile()
        try {
            val db = newDatabase()
            val poolId = localPool(db)
            val sourceFile = File(libraryRoot, "source/p0.jpg")
            sourceFile.parentFile.mkdirs()
            sourceFile.writeBytes("hello local".toByteArray())
            val sourceAsset = insertAsset(db, "danbooru", sourceFile, primary = true)
            val service = LocalCollectionService(db)

            val first = service.addSourceAsset(poolId, sourceAsset, libraryRoot, now = 10L)

            assertTrue(first.copiedFile)
            val localAsset = db.assets.findById(first.localAssetId)!!
            assertEquals("local", localAsset.fileSourceSite)
            assertNotNull(db.assets.findByHash("local", localAsset.contentHash))
            val copied = db.assets.locationsOf(localAsset.id).single()
            assertTrue(File(copied.path).isFile)
            assertTrue(copied.path.replace('\\', '/').contains("/local/"))
            assertEquals("hello local", File(copied.path).readText())
            assertTrue("source file must stay", sourceFile.isFile)
            assertEquals(listOf(first.localAssetId), db.pools.membersOf(poolId).map { it.assetId })
            assertTrue(db.works.worksContaining(first.localAssetId).isEmpty())
            assertEquals(2, db.db.assetQueries.countAssets().executeAsOne().toInt())

            val second = service.addSourceAsset(poolId, sourceAsset, libraryRoot, now = 11L)
            assertFalse(second.copiedFile)
            assertEquals(first.localAssetId, second.localAssetId)
            assertEquals(1, db.pools.membersOf(poolId).size)
            assertEquals(2, db.db.assetQueries.countAssets().executeAsOne().toInt())
        } finally {
            libraryRoot.deleteRecursively()
        }
    }

    @Test
    fun `local domain source is referenced directly and wrong Pool kind is rejected`() {
        val libraryRoot = Files.createTempDirectory("nexus-local-collection-").toFile()
        try {
            val db = newDatabase()
            val poolId = localPool(db)
            val localFile = File(libraryRoot, "elsewhere/a.png")
            localFile.parentFile.mkdirs()
            localFile.writeBytes("local".toByteArray())
            val localAsset = insertAsset(db, "local", localFile, primary = true)
            val service = LocalCollectionService(db)

            val result = service.addSourceAsset(poolId, localAsset, libraryRoot)

            assertFalse(result.copiedFile)
            assertEquals(localAsset, result.localAssetId)
            assertEquals(listOf(localAsset), db.pools.membersOf(poolId).map { it.assetId })

            val custom = IdFactory.random()
            db.pools.insert(
                Pool(
                    id = custom,
                    title = "custom",
                    kind = PoolKind.CustomCollection,
                    authority = PoolAuthority.User,
                    createdAt = 1L,
                ),
            )
            assertTrue(runCatching { service.addSourceAsset(custom, localAsset, libraryRoot) }.isFailure)
        } finally {
            libraryRoot.deleteRecursively()
        }
    }

    private fun localPool(db: NexusDatabase): io.github.universalprogressions.nexus.model.Id {
        val id = IdFactory.random()
        db.pools.insert(
            Pool(
                id = id,
                title = "local collection",
                kind = PoolKind.LocalCollection,
                authority = PoolAuthority.User,
                createdAt = 1L,
            ),
        )
        return id
    }

    private fun insertAsset(
        db: NexusDatabase,
        site: String,
        file: File,
        primary: Boolean,
    ): io.github.universalprogressions.nexus.model.Id {
        val id = IdFactory.random()
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(4096)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        val bytes = digest.digest()
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(bytes),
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
                rootId = "root",
                size = file.length(),
                mtimeSeconds = 1L,
                kind = LocationKind.Managed,
                isPrimary = primary,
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
