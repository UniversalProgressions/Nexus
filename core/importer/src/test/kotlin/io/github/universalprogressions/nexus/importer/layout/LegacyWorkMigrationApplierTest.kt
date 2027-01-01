package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.PoolAuthority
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyWorkMigrationApplierTest {

    @Test
    fun `applies multi page Work as shadow Pool and is idempotent`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val db = NexusDatabase(driver)
        val work = IdFactory.random()
        db.works.insert(
            Work(id = work, title = "illust", kind = WorkKind.Sequence, createdAt = 7L),
        )
        val a = insertAsset(db, 1)
        val b = insertAsset(db, 2)
        db.works.addAsset(work, a, position = 0)
        db.works.addAsset(work, b, position = 1)
        val source = db.works.addSource(
            work,
            site = "pixiv",
            sourceKind = "illust",
            sourceId = "123",
            metadataJson = """{"page_count":2}""",
            createdAt = 8L,
        )
        val rawTag = db.tags.resolveOrCreate("raw_tag", "general")!!
        db.works.addSourceTag(
            workSourceId = source.id,
            tagId = rawTag.id,
            rawName = "raw_tag",
            rawCategory = "general",
        )
        val userTag = db.tags.resolveOrCreate("待临摹", "general")!!
        db.taggings.upsert(
            Tagging(TagTargetKind.Work, work, userTag.id, TagSource.Manual, TagReview.Accepted, 9L),
        )
        db.taggings.upsert(
            Tagging(TagTargetKind.Work, work, rawTag.id, TagSource.Import, TagReview.Accepted, 9L),
        )
        db.artists.bindWorkArtist(work, artistId = 1L, origin = "pixiv_user_id", createdAt = 9L)
        db.artists.bindWorkArtist(work, artistId = 2L, origin = "manual", createdAt = 9L)

        val plan = LegacyWorkMigrationPlanner(db).plan(now = 100L)
        assertTrue(plan.applicable)
        val applier = LegacyWorkMigrationApplier(db)
        val report = applier.apply(plan)

        assertEquals(1, report.appliedPools)
        assertEquals(2, report.poolMembers)
        assertEquals(1, report.poolSources)
        assertEquals(1, report.poolSourceTags)
        assertEquals(1, report.poolSourceArtists)
        assertEquals(1, report.poolUserArtists)
        assertEquals(2, report.copiedTaggings)
        val pool = db.pools.findById(work)!!
        assertEquals(PoolKind.PixivIllust, pool.kind)
        assertEquals(PoolAuthority.Source, pool.authority)
        assertEquals(listOf(a, b), db.pools.membersOf(work).map { it.assetId })
        assertEquals("raw_tag", db.pools.tagsOfSource(source.id).single().rawName)
        assertEquals(listOf(1L), db.pools.sourceArtistsOf(work).map { it.artistId })
        assertEquals(listOf(2L), db.pools.userArtistsOf(work).map { it.artistId })
        assertEquals(
            setOf("待临摹", "raw_tag"),
            db.taggings.forTarget(TagTargetKind.Pool, work).mapNotNull {
                db.tags.findById(it.tagId)?.name
            }.toSet(),
        )
        // 影子迁移：旧 Work 及其来源/标签仍在，等待读写路径切换后清理。
        assertNotNull(db.works.findById(work))
        assertEquals(2, db.taggings.forTarget(TagTargetKind.Work, work).size)

        val second = applier.apply(plan)
        assertEquals(0, second.appliedPools)
        assertEquals(1, second.skippedExistingPools)
        assertEquals(2, db.pools.membersOf(work).size)
        assertEquals(2, db.taggings.forTarget(TagTargetKind.Pool, work).size)
    }

    @Test
    fun `refuses a plan with blockers`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        val db = NexusDatabase(driver)
        val work = IdFactory.random()
        db.works.insert(Work(id = work, title = "pixiv", kind = WorkKind.Sequence))
        db.works.addAsset(work, insertAsset(db, 1))
        db.works.addSource(work, site = "pixiv", sourceKind = "illust", sourceId = "1")
        val plan = LegacyWorkMigrationPlanner(db).plan()

        val result = runCatching { LegacyWorkMigrationApplier(db).apply(plan) }
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("blocking"))
        assertEquals(0L, db.pools.byAuthority(PoolAuthority.Source).size.toLong())
    }

    private fun insertAsset(db: NexusDatabase, seed: Int): io.github.universalprogressions.nexus.model.Id {
        val id = IdFactory.random()
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(ByteArray(32) { seed.toByte() }),
                indexedAt = 1L,
                fileSourceSite = "pixiv",
            ),
        )
        return id
    }
}
