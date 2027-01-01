package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserPoolServiceTest {

    @Test
    fun `creates custom Pool adds and removes Asset references then deletes Pool data`() {
        val db = newDatabase()
        val assetId = IdFactory.random()
        db.assets.insert(
            Asset(
                id = assetId,
                contentHash = ContentHash(ByteArray(32) { 1 }),
                indexedAt = 1L,
                fileSourceSite = "local",
            ),
        )
        val service = UserPoolService(db)
        val poolId = service.create("我的合集", now = 10L)
        service.rename(poolId, "改名后的合集")
        assertEquals("改名后的合集", db.pools.findById(poolId)!!.title)
        service.addAsset(poolId, assetId)
        assertEquals(listOf(assetId), db.pools.membersOf(poolId).map { it.assetId })

        val tag = db.tags.resolveOrCreate("训练", "general")!!
        db.taggings.upsert(
            Tagging(TagTargetKind.Pool, poolId, tag.id, TagSource.Manual, TagReview.Accepted, 1L),
        )
        assertEquals(1, db.taggings.forTarget(TagTargetKind.Pool, poolId).size)

        service.removeAsset(poolId, assetId)
        assertTrue(db.pools.membersOf(poolId).isEmpty())
        assertNotNull("removing a reference must keep the Asset", db.assets.findById(assetId))

        service.delete(poolId)
        assertNull(db.pools.findById(poolId))
        assertTrue(db.taggings.forTarget(TagTargetKind.Pool, poolId).isEmpty())
        assertNotNull("deleting a user Pool must keep the Asset", db.assets.findById(assetId))
    }

    @Test
    fun `source Pool cannot be modified and local Pool cannot use reference add`() {
        val db = newDatabase()
        val sourceId = IdFactory.random()
        db.pools.insert(
            Pool(
                id = sourceId,
                title = "source",
                kind = PoolKind.PixivIllust,
                authority = PoolAuthority.Source,
                createdAt = 1L,
            ),
        )
        val assetId = IdFactory.random()
        db.assets.insert(
            Asset(
                id = assetId,
                contentHash = ContentHash(ByteArray(32) { 2 }),
                indexedAt = 1L,
                fileSourceSite = "pixiv",
            ),
        )
        val service = UserPoolService(db)
        assertTrue(runCatching { service.rename(sourceId, "x") }.isFailure)
        assertTrue(runCatching { service.delete(sourceId) }.isFailure)
        assertTrue(runCatching { service.addAsset(sourceId, assetId) }.isFailure)

        val localPool = IdFactory.random()
        db.pools.insert(
            Pool(
                id = localPool,
                title = "local",
                kind = PoolKind.LocalCollection,
                authority = PoolAuthority.User,
                createdAt = 1L,
            ),
        )
        assertTrue(runCatching { service.addAsset(localPool, assetId) }.isFailure)
    }

    private fun newDatabase(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }
}
