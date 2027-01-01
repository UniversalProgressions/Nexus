package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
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
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolUserLayerServiceTest {

    @Test
    fun `adds and removes only user tags and user artists on a source Pool`() {
        val db = newDatabase()
        val poolId = IdFactory.random()
        db.pools.insert(
            Pool(
                id = poolId,
                title = "source pool",
                kind = PoolKind.PixivIllust,
                authority = PoolAuthority.Source,
                createdAt = 1L,
            ),
        )
        val sourceTag = db.tags.resolveOrCreate("source_tag", "general")!!
        db.taggings.upsert(
            Tagging(
                TagTargetKind.Pool,
                poolId,
                sourceTag.id,
                TagSource.Import,
                TagReview.Accepted,
                1L,
            ),
        )
        db.pools.bindSourceArtist(poolId, 10L, origin = "pixiv_user_id", createdAt = 1L)

        val service = PoolUserLayerService(db)
        service.addTag(poolId, "user_tag", now = 2L)
        service.addUserArtist(poolId, 20L, now = 2L)

        assertEquals(listOf("user_tag"), service.userTags(poolId).map { it.name })
        assertEquals(listOf(20L), service.userArtists(poolId).map { it.artistId })
        assertEquals(listOf(10L), service.sourceArtists(poolId).map { it.artistId })
        assertEquals("作者 #20", service.userArtists(poolId).single().name)
        // 来源 tag 仍在，用户标签不会覆盖它。
        assertTrue(
            db.taggings.forTarget(TagTargetKind.Pool, poolId)
                .any { it.tagId == sourceTag.id && it.source == TagSource.Import },
        )

        val userTag = service.userTags(poolId).single()
        service.removeTag(poolId, userTag.tagId)
        service.removeUserArtist(poolId, 20L)

        assertTrue(service.userTags(poolId).isEmpty())
        assertTrue(service.userArtists(poolId).isEmpty())
        assertTrue(service.sourceArtists(poolId).single().artistId == 10L)
        assertTrue(
            db.taggings.forTarget(TagTargetKind.Pool, poolId)
                .any { it.tagId == sourceTag.id && it.source == TagSource.Import },
        )
    }

    @Test
    fun `service works for user Pool tags without touching members`() {
        val db = newDatabase()
        val poolId = IdFactory.random()
        db.pools.insert(
            Pool(
                id = poolId,
                title = "user pool",
                kind = PoolKind.CustomCollection,
                authority = PoolAuthority.User,
                createdAt = 1L,
            ),
        )
        val service = PoolUserLayerService(db)
        service.addTag(poolId, "manual_tag")

        assertEquals(listOf("manual_tag"), service.userTags(poolId).map { it.name })
        assertTrue(db.pools.membersOf(poolId).isEmpty())
    }

    private fun newDatabase(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }
}
