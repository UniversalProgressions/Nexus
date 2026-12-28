package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkAssetRole
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.model.WorkSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssetSourceScopeTest {

    @Test
    fun `same hash in different sources stays as separate assets`() {
        val db = newTestDatabase()
        val hash = ContentHash(ByteArray(32) { 7 })

        val danbooru = Asset(
            id = IdFactory.random(),
            contentHash = hash,
            indexedAt = 1L,
            md5 = "same-md5",
            fileSourceSite = "danbooru",
        )
        val nhentai = Asset(
            id = IdFactory.random(),
            contentHash = hash,
            indexedAt = 1L,
            md5 = "same-md5",
            fileSourceSite = "nhentai",
        )
        db.assets.insert(danbooru)
        db.assets.insert(nhentai)

        assertEquals(danbooru.id, db.assets.findByHash("danbooru", hash)?.id)
        assertEquals(nhentai.id, db.assets.findByHash("nhentai", hash)?.id)
        assertNull("cross-source md5 lookup must not match", db.assets.findByMd5("e-hentai", "same-md5"))
        assertTrue(
            "same source + same hash must stay unique",
            runCatching { db.assets.insert(danbooru.copy(id = IdFactory.random())) }.isFailure,
        )
    }

    @Test
    fun `insertIfAbsent dedupes only within the same file source`() {
        val db = newTestDatabase()
        val hash = ContentHash(ByteArray(32) { 9 })
        val first = db.assets.insertIfAbsent(
            Asset(id = IdFactory.random(), contentHash = hash, indexedAt = 1L, fileSourceSite = "danbooru"),
        )
        val sameAgain = db.assets.insertIfAbsent(
            Asset(id = IdFactory.random(), contentHash = hash, indexedAt = 2L, fileSourceSite = "danbooru"),
        )
        val otherSource = db.assets.insertIfAbsent(
            Asset(id = IdFactory.random(), contentHash = hash, indexedAt = 2L, fileSourceSite = "nhentai"),
        )

        assertEquals(first.id, sameAgain.id)
        assertEquals("nhentai", otherSource.fileSourceSite)
        assertTrue(otherSource.id != first.id)
    }

    @Test
    fun `work insert creates a work source and supports a second metadata source`() {
        val db = newTestDatabase()
        val workId = IdFactory.random()
        db.works.insert(
            Work(
                id = workId,
                title = "gallery",
                createdAt = 10L,
                source = WorkSource("danbooru", "11955188"),
            ),
        )

        val first = db.works.sources(workId).single()
        assertEquals("danbooru", first.site)
        assertEquals("post", first.sourceKind)
        assertEquals("11955188", first.sourceId)
        assertEquals(10L, first.createdAt)

        val nhentai = db.works.addSource(
            workId = workId,
            site = "nhentai",
            sourceKind = "gallery",
            sourceId = "691431",
            createdAt = 20L,
        )
        assertEquals(2, db.works.sources(workId).size)
        assertEquals(
            setOf("nhentai", "danbooru"),
            db.works.summaries().single { it.id == workId }.sources.map { it.site }.toSet(),
        )
        assertEquals(nhentai.id, db.works.findSource("nhentai", "gallery", "691431")?.id)

        // same remote identity is already owned by this work: idempotent same work returns it
        val sameWork = db.works.addSource(
            workId = workId,
            site = "nhentai",
            sourceKind = "gallery",
            sourceId = "691431",
        )
        assertEquals(nhentai.id, sameWork.id)

        // but another work cannot silently claim that identity
        val otherWork = IdFactory.random()
        db.works.insert(Work(id = otherWork, title = "other", createdAt = 30L))
        assertTrue(
            "same remote identity must be rejected for another work",
            runCatching {
                db.works.addSource(
                    workId = otherWork,
                    site = "nhentai",
                    sourceKind = "gallery",
                    sourceId = "691431",
                )
            }.isFailure,
        )
        assertEquals(2, db.works.sources(workId).size)
    }

    @Test
    fun `explicit work asset positions decide page order`() {
        val db = newTestDatabase()
        val workId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "pages", createdAt = 1L, layout = WorkLayout.Folder))

        addMember(db, workId, "z-first.jpg", position = 0)
        addMember(db, workId, "a-third.jpg", position = 2)
        addMember(db, workId, "m-second.jpg", position = 1)

        assertEquals(
            listOf("z-first.jpg", "m-second.jpg", "a-third.jpg"),
            db.works.members(workId).map { it.path!!.substringAfterLast('/') },
        )
    }

    @Test
    fun `schema has source tables and asset source column`() {
        val db = newTestDatabase()
        val hash = ContentHash(ByteArray(32) { 1 })
        db.assets.insert(Asset(id = IdFactory.random(), contentHash = hash, indexedAt = 1L, fileSourceSite = "e-hentai"))
        assertNotNull(db.assets.findByHash("e-hentai", hash))

        val workId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "new"))
        assertTrue(db.works.sources(workId).isEmpty())
    }

    private fun addMember(
        db: NexusDatabase,
        workId: io.github.universalprogressions.nexus.model.Id,
        name: String,
        position: Int,
    ) {
        val assetId = IdFactory.random()
        val hash = ContentHash(ByteArray(32) { (name.hashCode().toByte().toInt() xor it).toByte() })
        db.assets.insert(Asset(id = assetId, contentHash = hash, indexedAt = 1L, byteSize = 1L))
        db.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = assetId,
                deviceId = "test",
                path = "/lib/gallery/$name",
                rootId = "test",
                size = 1L,
                mtimeSeconds = 1L,
                kind = LocationKind.Managed,
                isPrimary = true,
                isMissing = false,
                lastSeenRun = 1L,
            ),
        )
        db.works.addAsset(workId, assetId, WorkAssetRole.Page, position = position)
    }
}
