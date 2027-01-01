package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDataRestoreServiceTest {

    private val hashA = "ab".repeat(32)
    private val hashB = "cd".repeat(32)

    @Test
    fun `restores Work Pool user layers and user edges without touching source layers`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val db = NexusDatabase(driver)
        val assetA = insertAsset(db, "local", hashA)
        val assetB = insertAsset(db, "local", hashB)
        val work1 = IdFactory.random()
        val work2 = IdFactory.random()
        db.works.insert(Work(id = work1, title = "one", createdAt = 1L))
        db.works.insert(Work(id = work2, title = "two", createdAt = 1L))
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
        val backup = UserDataBackupV1(
            exportedAt = 50L,
            works = listOf(
                UserDataBackupV1.WorkUserData(
                    id = work1.asUuidString(),
                    userTags = listOf(UserDataBackupV1.UserTag("待临摹")),
                    note = "work note",
                    displayTitle = "display title",
                    userArtists = listOf(UserDataBackupV1.UserArtist(99L, confirmed = true)),
                ),
            ),
            sourcePools = listOf(
                UserDataBackupV1.SourcePoolUserData(
                    id = sourcePoolId.asUuidString(),
                    userTags = listOf(UserDataBackupV1.UserTag("待复盘")),
                    note = "pool note",
                    userArtists = listOf(UserDataBackupV1.UserArtist(77L, confirmed = false)),
                ),
            ),
            userPools = listOf(
                UserDataBackupV1.UserPoolData(
                    id = userPoolId.asUuidString(),
                    kind = PoolKind.LocalCollection.wireName,
                    title = "本地合集",
                    createdAt = 30L,
                    userTags = listOf(UserDataBackupV1.UserTag("训练")),
                    note = "local note",
                    members = listOf(
                        SidecarAssetRefV4("local", hashB, "two.jpg"),
                        SidecarAssetRefV4("local", hashA, "one.jpg"),
                    ),
                ),
            ),
            workEdges = listOf(
                UserDataBackupV1.UserWorkEdge(work1.asUuidString(), work2.asUuidString(), 2),
            ),
        )

        val report = UserDataRestoreService(db).restore(backup, now = 100L)

        assertEquals(1, report.restoredWorks)
        assertEquals(1, report.restoredWorkTags)
        assertEquals(1, report.restoredWorkArtists)
        assertEquals(1, report.restoredSourcePools)
        assertEquals(1, report.restoredSourcePoolTags)
        assertEquals(1, report.restoredPoolArtists)
        assertEquals(1, report.restoredUserPools)
        assertEquals(1, report.restoredUserPoolTags)
        assertEquals(1, report.restoredWorkEdges)
        assertTrue(report.unresolvedWorkIds.isEmpty())
        assertTrue(report.unresolvedSourcePoolIds.isEmpty())
        assertTrue(report.skippedUserPoolIds.isEmpty())

        assertEquals("work note", db.userLayer.workNoteOf(work1)!!.note)
        assertEquals("display title", db.userLayer.workNoteOf(work1)!!.displayTitle)
        assertEquals(
            listOf("待临摹"),
            db.taggings.forTarget(TagTargetKind.Work, work1).mapNotNull { tagging ->
                db.tags.findById(tagging.tagId)?.name
            },
        )
        assertEquals("manual", db.artists.findWorkArtist(work1, 99L)!!.origin)
        assertEquals("pool note", db.pools.userNoteOf(sourcePoolId)!!.note)
        assertEquals(listOf(77L), db.pools.userArtistsOf(sourcePoolId).map { it.artistId })
        assertEquals("本地合集", db.pools.findById(userPoolId)!!.title)
        assertEquals(
            listOf(assetB, assetA),
            db.pools.membersOf(userPoolId).map { it.assetId },
        )
        assertEquals(
            listOf("训练"),
            db.taggings.forTarget(TagTargetKind.Pool, userPoolId).mapNotNull { tagging ->
                db.tags.findById(tagging.tagId)?.name
            },
        )
        assertEquals(2, db.userLayer.workEdges().single().positionHint)
        assertTrue(db.works.allEdges().isEmpty())
        assertNull(db.pools.userNoteOf(IdFactory.random()))
    }

    @Test
    fun `missing references are reported and user Pool keeps only resolved members`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val db = NexusDatabase(driver)
        val assetId = insertAsset(db, "local", hashA)
        val missingWork = IdFactory.random()
        val userPoolId = IdFactory.random()
        val backup = UserDataBackupV1(
            works = listOf(UserDataBackupV1.WorkUserData(id = missingWork.asUuidString())),
            sourcePools = listOf(
                UserDataBackupV1.SourcePoolUserData(id = IdFactory.random().asUuidString()),
            ),
            userPools = listOf(
                UserDataBackupV1.UserPoolData(
                    id = userPoolId.asUuidString(),
                    kind = PoolKind.CustomCollection.wireName,
                    title = "部分恢复",
                    members = listOf(
                        SidecarAssetRefV4("local", hashA, "a.jpg"),
                        SidecarAssetRefV4("local", hashB, "missing.jpg"),
                    ),
                ),
            ),
            workEdges = listOf(
                UserDataBackupV1.UserWorkEdge(
                    parentId = missingWork.asUuidString(),
                    childId = IdFactory.random().asUuidString(),
                ),
            ),
        )

        val report = UserDataRestoreService(db).restore(backup, now = 100L)

        assertEquals(0, report.restoredWorks)
        assertEquals(1, report.unresolvedWorkIds.size)
        assertEquals(1, report.unresolvedSourcePoolIds.size)
        assertEquals(1, report.restoredUserPools)
        assertEquals(0, report.restoredWorkEdges)
        assertEquals(1, report.skippedPoolMembers)
        assertEquals(listOf("local:$hashB"), report.unresolvedAssets)
        assertEquals(1, report.unresolvedWorkEdgeEndpoints.size)
        assertEquals(listOf(assetId), db.pools.membersOf(userPoolId).map { it.assetId })
    }

    @Test
    fun `restoring an existing user Pool merges ordered members without deleting extras`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val db = NexusDatabase(driver)
        val a = insertAsset(db, "local", hashA)
        val b = insertAsset(db, "local", hashB)
        val c = IdFactory.random()
        db.assets.insert(
            Asset(
                id = c,
                contentHash = ContentHash(ByteArray(32) { 3 }),
                indexedAt = 1L,
                fileSourceSite = "local",
            ),
        )
        val poolId = IdFactory.random()
        db.pools.insert(
            Pool(
                id = poolId,
                title = "old",
                kind = PoolKind.CustomCollection,
                authority = PoolAuthority.User,
                createdAt = 1L,
            ),
        )
        db.pools.replaceMembers(poolId, listOf(c))
        val backup = UserDataBackupV1(
            userPools = listOf(
                UserDataBackupV1.UserPoolData(
                    id = poolId.asUuidString(),
                    kind = PoolKind.CustomCollection.wireName,
                    title = "new",
                    members = listOf(
                        SidecarAssetRefV4("local", hashA, "a.jpg"),
                        SidecarAssetRefV4("local", hashB, "b.jpg"),
                    ),
                ),
            ),
        )

        UserDataRestoreService(db).restore(backup, now = 100L)

        assertEquals(listOf(a, b, c), db.pools.membersOf(poolId).map { it.assetId })
        assertEquals("new", db.pools.findById(poolId)!!.title)
    }

    private fun insertAsset(
        db: NexusDatabase,
        site: String,
        hex: String,
    ): Id {
        val id = IdFactory.random()
        db.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()),
                indexedAt = 1L,
                fileSourceSite = site,
            ),
        )
        return id
    }
}
