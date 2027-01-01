package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolAndAssetReadRepositoryTest {

    @Test
    fun `pool search is tag AND and text search without mixing Work tags`() {
        val db = newTestDatabase()
        val a = asset(db, 1)
        val b = asset(db, 2)
        val sourceId = IdFactory.random()
        val userId = IdFactory.random()
        db.pools.insert(
            Pool(
                id = sourceId,
                title = "source title",
                kind = PoolKind.PixivIllust,
                authority = PoolAuthority.Source,
                createdAt = 10L,
            ),
        )
        db.pools.insert(
            Pool(
                id = userId,
                title = "本地合集",
                kind = PoolKind.LocalCollection,
                authority = PoolAuthority.User,
                createdAt = 20L,
            ),
        )
        db.pools.replaceMembers(sourceId, listOf(a, b))
        db.pools.replaceMembers(userId, listOf(b))
        db.pools.setUserNote(sourceId, "来源备注", "来源显示标题")
        db.pools.setUserNote(userId, "本地备注", null)

        val tagA = db.tags.resolveOrCreate("tag_a", "general")!!
        val tagB = db.tags.resolveOrCreate("tag_b", "general")!!
        db.taggings.upsert(
            Tagging(TagTargetKind.Pool, sourceId, tagA.id, TagSource.Import, TagReview.Accepted, 1L),
        )
        db.taggings.upsert(
            Tagging(TagTargetKind.Pool, sourceId, tagB.id, TagSource.Manual, TagReview.Accepted, 1L),
        )
        db.taggings.upsert(
            Tagging(TagTargetKind.Pool, userId, tagA.id, TagSource.Manual, TagReview.Accepted, 1L),
        )
        // Work 上的同标签不能把 Pool 拉进结果。
        val work = IdFactory.random()
        db.works.insert(Work(id = work, title = "work", createdAt = 1L))
        db.taggings.upsert(
            Tagging(TagTargetKind.Work, work, tagA.id, TagSource.Manual, TagReview.Accepted, 1L),
        )

        assertEquals(setOf(sourceId), db.poolSearch.idsWithAllTags(listOf("tag_a", "tag_b")))
        assertEquals(
            listOf(sourceId),
            db.poolSearch.search(tagNames = listOf("tag_a", "tag_b")).map { it.id },
        )
        assertEquals(
            setOf(sourceId, userId),
            db.poolSearch.search(tagNames = listOf("tag_a")).map { it.id }.toSet(),
        )
        assertEquals(listOf(sourceId), db.poolSearch.search(titleQuery = "来源显示").map { it.id })
        assertEquals(listOf(userId), db.poolSearch.search(titleQuery = "本地备注").map { it.id })
        assertEquals(emptyList<Id>(), db.poolSearch.search(tagNames = listOf("missing")))

        val source = db.poolSearch.all().first { it.id == sourceId }
        assertEquals(2L, source.memberCount)
        assertEquals(a, source.coverAssetId)
        assertEquals("来源显示标题", source.displayTitle)
        assertEquals("来源备注", source.note)
    }

    @Test
    fun `asset library reports total workless and unassigned counts`() {
        val db = newTestDatabase()
        val withWork = asset(db, 1)
        val poolOnly = asset(db, 2)
        val unassigned = asset(db, 3)
        val workId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "has work", createdAt = 1L))
        db.works.addAsset(workId, withWork)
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
        db.pools.replaceMembers(poolId, listOf(poolOnly))
        db.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = unassigned,
                deviceId = "local",
                path = "/Nexus/local/aa/bb/c.jpg",
                rootId = "root",
                size = 1L,
                mtimeSeconds = 1L,
                kind = LocationKind.Managed,
                isPrimary = true,
            ),
        )

        val stats = db.assetLibrary.stats()
        assertEquals(3L, stats.total)
        assertEquals(2L, stats.withoutWork)
        assertEquals(1L, stats.unassigned)
        assertEquals(setOf(poolOnly, unassigned), db.assetLibrary.withoutWork().map { it.id }.toSet())
        assertEquals(listOf(unassigned), db.assetLibrary.unassigned().map { it.id })
        assertEquals(
            "/Nexus/local/aa/bb/c.jpg",
            db.assetLibrary.all().first { it.id == unassigned }.path,
        )
        assertTrue(db.assetLibrary.all().first { it.id == withWork }.hasWork)
    }

    private fun asset(db: NexusDatabase, seed: Int): Id {
        val id = IdFactory.random()
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(ByteArray(32) { seed.toByte() }),
                indexedAt = seed.toLong(),
                fileSourceSite = "local",
            ),
        )
        return id
    }
}
