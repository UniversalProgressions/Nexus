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
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDataBackupExporterTest {

    private val hash = "ab".repeat(32)

    @Test
    fun `exports only user layer and keeps source objects out of user artists`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val db = NexusDatabase(driver)
        val workId = IdFactory.random()
        val childId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "work", createdAt = 1L))
        db.works.insert(Work(id = childId, title = "child", createdAt = 1L))
        val assetId = insertAsset(db)
        val sourcePoolId = IdFactory.random()
        db.pools.insert(
            Pool(
                id = sourcePoolId,
                title = "source",
                kind = PoolKind.PixivIllust,
                authority = PoolAuthority.Source,
                createdAt = 1L,
            ),
        )
        val userPoolId = IdFactory.random()
        db.pools.insert(
            Pool(
                id = userPoolId,
                title = "user pool",
                kind = PoolKind.CustomCollection,
                authority = PoolAuthority.User,
                createdAt = 30L,
            ),
        )
        db.pools.replaceMembers(userPoolId, listOf(assetId))
        db.userLayer.setWorkNote(workId, "work note", "display")
        db.pools.setUserNote(sourcePoolId, "source note", "source display")
        db.pools.setUserNote(userPoolId, "user note", null)
        val tag = db.tags.resolveOrCreate("待临摹", "general")!!
        db.taggings.upsert(
            Tagging(TagTargetKind.Work, workId, tag.id, TagSource.Manual, TagReview.Accepted, 1L),
        )
        db.taggings.upsert(
            Tagging(TagTargetKind.Pool, sourcePoolId, tag.id, TagSource.Manual, TagReview.Accepted, 1L),
        )
        db.taggings.upsert(
            Tagging(TagTargetKind.Pool, userPoolId, tag.id, TagSource.Manual, TagReview.Accepted, 1L),
        )
        db.artists.bindWorkArtist(workId, 10L, origin = "manual")
        db.artists.bindWorkArtist(workId, 11L, origin = "danbooru_tag")
        db.pools.bindSourceArtist(sourcePoolId, 12L, origin = "pixiv_user_id")
        db.pools.bindUserArtist(sourcePoolId, 13L)
        db.userLayer.setWorkEdge(workId, childId, 2)

        val backup = UserDataBackupExporter(db).export(now = 555L)

        assertEquals(555L, backup.exportedAt)
        val work = backup.works.single()
        assertEquals(workId.asUuidString(), work.id)
        assertEquals("work note", work.note)
        assertEquals("display", work.displayTitle)
        assertEquals(listOf("待临摹"), work.userTags.map { it.name })
        assertEquals(listOf(10L), work.userArtists.map { it.artistId })
        assertFalse(work.userArtists.any { it.artistId == 11L })

        val sourcePool = backup.sourcePools.single()
        assertEquals(sourcePoolId.asUuidString(), sourcePool.id)
        assertEquals("source note", sourcePool.note)
        assertEquals("source display", sourcePool.displayTitle)
        assertEquals(listOf(13L), sourcePool.userArtists.map { it.artistId })
        assertFalse(sourcePool.userArtists.any { it.artistId == 12L })

        val userPool = backup.userPools.single()
        assertEquals(userPoolId.asUuidString(), userPool.id)
        assertEquals("user pool", userPool.title)
        assertEquals(PoolKind.CustomCollection.wireName, userPool.kind)
        assertEquals(30L, userPool.createdAt)
        assertEquals(listOf(hash), userPool.members.map { it.sha256 })
        assertEquals("user note", userPool.note)
        assertEquals(listOf("待临摹"), userPool.userTags.map { it.name })

        val edge = backup.workEdges.single()
        assertEquals(workId.asUuidString(), edge.parentId)
        assertEquals(childId.asUuidString(), edge.childId)
        assertEquals(2, edge.positionHint)
        assertTrue(backup.works.none { it.id == childId.asUuidString() })
    }

    private fun insertAsset(db: NexusDatabase): io.github.universalprogressions.nexus.model.Id {
        val id = IdFactory.random()
        val hashBytes = hash.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(hashBytes),
                indexedAt = 1L,
                fileSourceSite = "local",
            ),
        )
        return id
    }
}
