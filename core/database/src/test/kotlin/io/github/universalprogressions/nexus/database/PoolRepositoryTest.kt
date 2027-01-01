package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.PoolSourceRecord
import io.github.universalprogressions.nexus.model.PoolSourceTag
import io.github.universalprogressions.nexus.model.Work
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolRepositoryTest {

    @Test
    fun `pool keeps ordered Asset members and enforces one membership per Asset`() {
        val db = newTestDatabase()
        val a = asset(db, 1)
        val b = asset(db, 2)
        val poolId = IdFactory.random()
        db.pools.insert(
            Pool(
                id = poolId,
                title = "我的合集",
                kind = PoolKind.LocalCollection,
                authority = PoolAuthority.User,
                createdAt = 10L,
            ),
        )

        assertEquals(0, db.pools.addMember(poolId, a))
        assertEquals(1, db.pools.addMember(poolId, b))
        assertEquals("already a member must not append a second position", 0, db.pools.addMember(poolId, a))
        assertEquals(listOf(a, b), db.pools.membersOf(poolId).map { it.assetId })
        assertTrue(db.pools.hasMember(poolId, a))
        assertNull(db.pools.findById(IdFactory.random()))

        assertTrue(db.pools.removeMember(poolId, a))
        assertFalse(db.pools.hasMember(poolId, a))
        assertEquals(listOf(b), db.pools.membersOf(poolId).map { it.assetId })

        db.pools.replaceMembers(poolId, listOf(b, a))
        assertEquals(listOf(b, a), db.pools.membersOf(poolId).map { it.assetId })
        db.pools.delete(poolId)
        assertNull(db.pools.findById(poolId))
    }

    @Test
    fun `source and user layers remain separate`() {
        val db = newTestDatabase()
        val poolId = IdFactory.random()
        db.pools.insert(
            Pool(
                id = poolId,
                title = "Pixiv 来源",
                kind = PoolKind.PixivIllust,
                authority = PoolAuthority.Source,
                createdAt = 10L,
                sidecarPath = "gallery/aa/bb/cc/.nexus-pool.json",
            ),
        )
        val source = PoolSourceRecord(
            id = IdFactory.random(),
            poolId = poolId,
            site = "pixiv",
            sourceKind = "illust",
            sourceId = "123",
            createdAt = 10L,
        )
        db.pools.addSource(source)
        assertEquals(poolId, db.pools.findBySource("pixiv", "illust", "123")?.id)

        val sourceTag = PoolSourceTag(
            id = IdFactory.random(),
            poolSourceId = source.id,
            rawName = "狐耳",
            rawCategory = "general",
        )
        db.pools.addSourceTag(sourceTag)
        assertEquals("狐耳", db.pools.tagsOfSource(source.id).single().rawName)

        db.pools.setUserNote(poolId, "用户注释", "用户标题")
        db.pools.bindSourceArtist(poolId, 88L, origin = "pixiv_user_id")
        db.pools.bindUserArtist(poolId, 99L)
        assertEquals("用户注释", db.pools.userNoteOf(poolId)!!.note)
        assertEquals("用户标题", db.pools.userNoteOf(poolId)!!.displayTitle)
        assertEquals(
            listOf(88L to "pixiv_user_id"),
            db.pools.sourceArtistsOf(poolId).map { it.artistId to it.origin },
        )
        assertEquals(listOf(99L), db.pools.userArtistsOf(poolId).map { it.artistId })
    }

    @Test
    fun `Work user notes and user edges use separate tables from source edges`() {
        val db = newTestDatabase()
        val parent = IdFactory.random()
        val child = IdFactory.random()
        db.works.insert(Work(id = parent, title = "parent", createdAt = 1L))
        db.works.insert(Work(id = child, title = "child", createdAt = 1L))

        db.userLayer.setWorkNote(parent, "note", "title")
        assertEquals("note", db.userLayer.workNoteOf(parent)!!.note)
        assertEquals("title", db.userLayer.workNoteOf(parent)!!.displayTitle)

        db.userLayer.setWorkEdge(parent, child, positionHint = 3)
        val edge = db.userLayer.workEdges().single()
        assertEquals(parent, edge.parentId)
        assertEquals(child, edge.childId)
        assertEquals(3, edge.positionHint)
        assertTrue(db.works.allEdges().none { it.parentId == parent && it.childId == child })
        assertNotNull(db.userLayer.workEdgesFrom(parent).single())

        db.userLayer.removeWorkEdge(parent, child)
        assertTrue(db.userLayer.workEdges().isEmpty())
    }

    private fun asset(db: NexusDatabase, seed: Int): io.github.universalprogressions.nexus.model.Id {
        val id = IdFactory.random()
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(ByteArray(32) { seed.toByte() }),
                indexedAt = 1L,
                fileSourceSite = "local",
            ),
        )
        return id
    }
}
