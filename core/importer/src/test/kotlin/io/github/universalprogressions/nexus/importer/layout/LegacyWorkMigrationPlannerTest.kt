package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyWorkMigrationPlannerTest {

    @Test
    fun `multi page Pixiv becomes ordered Pool and keeps user layer in backup`() {
        val db = newDatabase()
        val work = insertWork(db, WorkKind.Sequence)
        val a = insertAsset(db, "pixiv", 1)
        val b = insertAsset(db, "pixiv", 2)
        db.works.addAsset(work, a, position = 0)
        db.works.addAsset(work, b, position = 1)
        db.works.addSource(
            work,
            site = "pixiv",
            sourceKind = "illust",
            sourceId = "123",
            metadataJson = """{"page_count":2}""",
        )
        val tag = db.tags.resolveOrCreate("待临摹", "general")!!
        db.taggings.upsert(
            Tagging(TagTargetKind.Work, work, tag.id, TagSource.Manual, TagReview.Accepted, 1L),
        )
        db.artists.bindWorkArtist(work, artistId = 42L, origin = "manual")
        db.artists.bindWorkArtist(work, artistId = 43L, origin = "pixiv_user_id")

        val plan = LegacyWorkMigrationPlanner(db).plan(now = 100L)

        assertTrue(plan.applicable)
        val pool = plan.pools.single()
        assertEquals(work, pool.id)
        assertEquals(PoolKind.PixivIllust, pool.kind)
        assertEquals(listOf(a, b), pool.assetIds)
        val userPool = plan.userData.sourcePools.single()
        assertEquals("待临摹", userPool.userTags.single().name)
        assertEquals(listOf(42L), userPool.userArtists.map { it.artistId })
        assertTrue(plan.userData.works.isEmpty())
    }

    @Test
    fun `single page Pixiv and Danbooru posts remain Work and source edges stay valid`() {
        val db = newDatabase()
        val pixiv = insertWork(db, WorkKind.Sequence)
        val pixivAsset = insertAsset(db, "pixiv", 1)
        db.works.addAsset(pixiv, pixivAsset)
        db.works.addSource(
            pixiv,
            site = "pixiv",
            sourceKind = "illust",
            sourceId = "1",
            metadataJson = """{"page_count":1}""",
        )
        val postParent = insertWork(db, WorkKind.Standalone)
        val childAsset = insertAsset(db, "danbooru", 3)
        db.works.addAsset(postParent, childAsset)
        db.works.addSource(
            postParent,
            site = "danbooru",
            sourceKind = "post",
            sourceId = "10",
        )
        val postChild = insertWork(db, WorkKind.Standalone)
        val parentAsset = insertAsset(db, "danbooru", 4)
        db.works.addAsset(postChild, parentAsset)
        db.works.addSource(
            postChild,
            site = "danbooru",
            sourceKind = "post",
            sourceId = "11",
        )
        db.works.addEdge(postParent, postChild)

        val plan = LegacyWorkMigrationPlanner(db).plan(now = 100L)

        assertTrue(plan.applicable)
        assertTrue(plan.pools.isEmpty())
        assertEquals(setOf(pixiv, postParent, postChild), plan.works.map { it.id }.toSet())
    }

    @Test
    fun `nhentai one page is still Gallery Pool`() {
        val db = newDatabase()
        val work = insertWork(db, WorkKind.Sequence)
        db.works.addAsset(work, insertAsset(db, "nhentai", 1))
        db.works.addSource(work, site = "nhentai", sourceKind = "gallery", sourceId = "1")

        val plan = LegacyWorkMigrationPlanner(db).plan(now = 100L)

        assertEquals(PoolKind.Gallery, plan.pools.single().kind)
        assertTrue(plan.works.isEmpty())
        assertTrue(plan.applicable)
    }

    @Test
    fun `Pixiv without page count blocks migration instead of guessing`() {
        val db = newDatabase()
        val work = insertWork(db, WorkKind.Sequence)
        db.works.addAsset(work, insertAsset(db, "pixiv", 1))
        db.works.addSource(work, site = "pixiv", sourceKind = "illust", sourceId = "1")

        val plan = LegacyWorkMigrationPlanner(db).plan(now = 100L)

        assertFalse(plan.applicable)
        assertEquals(work, plan.blockers.single().workId)
        assertTrue(plan.blockers.single().message.contains("page_count"))
    }

    @Test
    fun `two Work targets sharing one Asset are blocking conflicts`() {
        val db = newDatabase()
        val asset = insertAsset(db, "pixiv", 1)
        val one = insertWork(db, WorkKind.Sequence)
        val two = insertWork(db, WorkKind.Sequence)
        db.works.addAsset(one, asset)
        db.works.addAsset(two, asset)
        listOf("1" to one, "2" to two).forEach { (sourceId, workId) ->
            db.works.addSource(
                workId,
                site = "pixiv",
                sourceKind = "illust",
                sourceId = sourceId,
                metadataJson = """{"page_count":1}""",
            )
        }

        val plan = LegacyWorkMigrationPlanner(db).plan(now = 100L)

        assertFalse(plan.applicable)
        assertEquals(2, plan.blockers.count { it.message.contains("违反每 Asset") })
        assertEquals(setOf(one, two), plan.blockers.mapNotNull { it.workId }.toSet())
    }

    private fun newDatabase(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }

    private fun insertWork(db: NexusDatabase, kind: WorkKind): Id {
        val id = IdFactory.random()
        db.works.insert(Work(id = id, title = kind.wireName, kind = kind, createdAt = 1L))
        return id
    }

    private fun insertAsset(db: NexusDatabase, site: String, seed: Int): Id {
        val id = IdFactory.random()
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(ByteArray(32) { seed.toByte() }),
                indexedAt = 1L,
                fileSourceSite = site,
            ),
        )
        return id
    }
}
