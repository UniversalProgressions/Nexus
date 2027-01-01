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
import io.github.universalprogressions.nexus.model.PoolSourceRecord
import io.github.universalprogressions.nexus.model.PoolSourceTag
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.nio.file.Files
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolSidecarV4WriterTest {

    @Test
    fun `writes source Pool v4 sidecar next to members without user data`() {
        val root = Files.createTempDirectory("nexus-pool-sidecar-").toFile()
        try {
            val db = newDatabase()
            val a = insertAsset(db, root, "gallery/a1/b2/pool/p0.jpg", 1)
            val b = insertAsset(db, root, "gallery/a1/b2/pool/p1.jpg", 2)
            val poolId = IdFactory.random()
            db.pools.insert(
                Pool(
                    id = poolId,
                    title = "source pool",
                    kind = PoolKind.PixivIllust,
                    authority = PoolAuthority.Source,
                    createdAt = 10L,
                ),
            )
            db.pools.replaceMembers(poolId, listOf(a, b))
            val sourceId = IdFactory.random()
            db.pools.addSource(
                PoolSourceRecord(
                    id = sourceId,
                    poolId = poolId,
                    site = "pixiv",
                    sourceKind = "illust",
                    sourceId = "123",
                    url = "https://www.pixiv.net/artworks/123",
                    metadataJson = """{"page_count":2}""",
                    fetchedAt = 11L,
                    createdAt = 10L,
                ),
            )
            db.pools.addSourceTag(
                PoolSourceTag(
                    id = IdFactory.random(),
                    poolSourceId = sourceId,
                    rawName = "raw",
                    rawCategory = "general",
                ),
            )
            db.pools.bindSourceArtist(poolId, 1L, origin = "pixiv_user_id")
            db.pools.bindUserArtist(poolId, 2L)
            db.pools.setUserNote(poolId, "user note", "display")
            val tag = db.tags.resolveOrCreate("待临摹", "general")!!
            db.taggings.upsert(
                Tagging(TagTargetKind.Pool, poolId, tag.id, TagSource.Manual, TagReview.Accepted, 1L),
            )

            val added = sourceId
            assertEquals(added, db.pools.sourcesOf(poolId).single().id)
            val file = PoolSidecarV4Writer(db).write(poolId)

            assertEquals(File(root, "gallery/a1/b2/pool/.nexus-pool.json").absolutePath, file.absolutePath)
            assertTrue(file.isFile)
            val decoded = PoolSidecarV4.decodeOrNull(file.readText(Charsets.UTF_8))!!
            assertEquals(poolId.asUuidString(), decoded.pool.id)
            assertEquals("pixiv_illust", decoded.pool.kind)
            assertEquals(
                listOf(a, b).map { db.assets.findById(it)!!.contentHash.toHex() },
                decoded.members.map { it.sha256 },
            )
            assertEquals(listOf("p0.jpg", "p1.jpg"), decoded.members.map { it.name })
            assertEquals(listOf("raw"), decoded.sources.single().tags.map { it.rawName })
            assertEquals("pixiv.illust.v1", decoded.sources.single().metadata!!["payload_schema"].toString().trim('"'))
            assertEquals(listOf(1L), decoded.artists.map { it.artistId })
            assertFalse("user data must not enter Pool sidecar", "待临摹" in file.readText())
            assertFalse("user fields must not enter Pool sidecar", "user_tags" in file.readText())
            assertEquals(file.absolutePath, db.pools.findById(poolId)!!.sidecarPath)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `user Pool never writes sidecar`() {
        val db = newDatabase()
        val poolId = IdFactory.random()
        db.pools.insert(
            Pool(
                id = poolId,
                title = "user",
                kind = PoolKind.CustomCollection,
                authority = PoolAuthority.User,
                createdAt = 1L,
            ),
        )
        assertNull(PoolSidecarV4Builder.build(db, poolId))
        assertTrue(runCatching { PoolSidecarV4Writer(db).write(poolId) }.isFailure)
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
                fileSourceSite = "pixiv",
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
