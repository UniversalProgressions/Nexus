package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.PoolSearchRepository
import io.github.universalprogressions.nexus.gallerydl.DanbooruPoolDto
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DanbooruPoolRecorderTest {

    @Test
    fun `records ordered assets as a source Pool with sidecar and tag search`() {
        val root = Files.createTempDirectory("nexus-danbooru-pool-").toFile()
        try {
            val db = newDatabase()
            val asset2 = insertPost(db, root, postId = 2, seed = 2, md5 = "bb")
            val asset1 = insertPost(db, root, postId = 1, seed = 1, md5 = "aa")
            val pool = DanbooruPoolDto(
                id = 32863,
                name = "Test Pool",
                postCount = 2,
                postIds = listOf(2, 1),
                category = "series",
                description = "desc",
                tagString = "foo bar",
                createdAt = "2024-01-01",
                updatedAt = "2024-02-01",
            )

            val outcome = DanbooruPoolRecorder(db, clock = { 100L }).record(
                pool = pool,
                orderedPosts = listOf(post(2, "bb"), post(1, "aa")),
                libraryRoot = root,
            )

            assertTrue(outcome.created)
            assertEquals(2, outcome.memberCount)
            assertTrue(outcome.skippedPostIds.isEmpty())
            val stored = db.pools.findById(outcome.poolId)!!
            assertEquals(PoolKind.DanbooruPool, stored.kind)
            assertEquals(PoolAuthority.Source, stored.authority)
            assertEquals("Test Pool", stored.title)
            assertEquals(
                listOf(asset2, asset1),
                db.pools.membersOf(outcome.poolId).map { it.assetId },
            )

            val sidecar = File(root, "danbooru/pools/32863/.nexus-pool.json")
            assertTrue(sidecar.isFile)
            assertEquals(sidecar.absolutePath, db.pools.findById(outcome.poolId)?.sidecarPath)
            val decoded = PoolSidecarV4.decodeOrNull(sidecar.readText(Charsets.UTF_8))!!
            assertEquals(outcome.poolId.asUuidString(), decoded.pool.id)
            assertEquals("danbooru_pool", decoded.pool.kind)
            assertEquals("Test Pool", decoded.pool.title)
            assertEquals("32863", decoded.sources.single().sourceId)
            assertEquals(
                "danbooru.pool.v1",
                decoded.sources.single().metadata?.get("payload_schema")?.jsonPrimitive?.content,
            )
            assertEquals("2024-02-01", decoded.sources.single().metadata?.get("updated_at")?.jsonPrimitive?.content)
            assertEquals(
                listOf("bar", "foo"),
                decoded.sources.single().tags.map { it.rawName }.sorted(),
            )
            assertEquals("p2.jpg", decoded.members[0].name)
            assertEquals("p1.jpg", decoded.members[1].name)
            assertEquals(
                listOf(outcome.poolId),
                PoolSearchRepository(db.db).search(tagNames = listOf("foo", "bar")).map { it.id },
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `reimport refreshes order, source tags and dedupes md5 without touching user layer`() {
        val root = Files.createTempDirectory("nexus-danbooru-pool-refresh-").toFile()
        try {
            val db = newDatabase()
            val asset2 = insertPost(db, root, postId = 2, seed = 2, md5 = "bb")
            val asset1 = insertPost(db, root, postId = 1, seed = 1, md5 = "aa")
            val asset3 = insertPost(db, root, postId = 3, seed = 3, md5 = "cc")
            val recorder = DanbooruPoolRecorder(db, clock = { 100L })
            val first = recorder.record(
                pool = DanbooruPoolDto(
                    id = 32863,
                    name = "Test Pool",
                    postCount = 2,
                    postIds = listOf(2, 1),
                    tagString = "foo bar",
                ),
                orderedPosts = listOf(post(2, "bb"), post(1, "aa")),
                libraryRoot = root,
            )

            val userTag = db.tags.resolveOrCreate("user tag", "general")!!
            db.taggings.upsert(
                Tagging(
                    TagTargetKind.Pool,
                    first.poolId,
                    userTag.id,
                    TagSource.Manual,
                    TagReview.Accepted,
                    1L,
                ),
            )
            db.pools.setUserNote(first.poolId, "note", "display")
            db.pools.bindUserArtist(first.poolId, 77L)

            val second = recorder.record(
                pool = DanbooruPoolDto(
                    id = 32863,
                    name = "Renamed Pool",
                    postCount = 4,
                    postIds = listOf(1, 2, 3, 4),
                    tagString = "bar baz",
                ),
                orderedPosts = listOf(
                    post(1, "aa"),
                    post(2, "bb"),
                    post(3, "cc"),
                    // 没有自己的 Work，但 md5 与 post 1 相同 → 复用同一个 Asset，只保留一次。
                    post(4, "aa"),
                    post(99, null),
                ),
                libraryRoot = root,
                now = 200L,
            )

            assertFalse(second.created)
            assertEquals(first.poolId, second.poolId)
            assertEquals(
                listOf(asset1, asset2, asset3),
                db.pools.membersOf(second.poolId).map { it.assetId },
            )
            assertEquals(listOf(99L), second.skippedPostIds)
            assertEquals("Renamed Pool", db.pools.findById(second.poolId)?.title)
            val source = db.pools.sourcesOf(second.poolId).single()
            assertEquals(
                listOf("bar", "baz"),
                db.pools.tagsOfSource(source.id).map { it.rawName }.sorted(),
            )
            assertEquals(
                "user layer note stays",
                "note",
                db.pools.userNoteOf(second.poolId)?.note,
            )
            assertEquals(
                listOf(77L),
                db.pools.userArtistsOf(second.poolId).map { it.artistId },
            )
            assertEquals(
                listOf(userTag.id),
                db.taggings.forTarget(TagTargetKind.Pool, second.poolId)
                    .filter { it.source == TagSource.Manual }
                    .map { it.tagId },
            )
            val sidecarText = File(root, "danbooru/pools/32863/.nexus-pool.json")
                .readText(Charsets.UTF_8)
            assertTrue("\"baz\"" in sidecarText)
            assertFalse("\"foo\"" in sidecarText)
            val search = PoolSearchRepository(db.db)
            assertTrue("被移除的来源标签不能再命中池搜索", search.search(tagNames = listOf("foo")).isEmpty())
            assertEquals(
                listOf(second.poolId),
                search.search(tagNames = listOf("baz")).map { it.id },
            )
        } finally {
            root.deleteRecursively()
        }
    }

    private fun post(id: Long, md5: String?): DanbooruPostDto =
        DanbooruPostDto(id = id, md5 = md5)

    private fun insertPost(
        db: NexusDatabase,
        root: File,
        postId: Long,
        seed: Int,
        md5: String,
    ): Id {
        val dir = File(root, "danbooru/posts")
        dir.mkdirs()
        val file = File(dir, "p$postId.jpg")
        file.writeBytes("img$seed".toByteArray())
        val workId = IdFactory.random()
        db.works.insert(
            Work(
                id = workId,
                title = "post $postId",
                kind = WorkKind.Standalone,
                createdAt = 1L,
            ),
        )
        val assetId = IdFactory.random()
        db.assets.insert(
            Asset(
                id = assetId,
                contentHash = ContentHash(ByteArray(32) { seed.toByte() }),
                indexedAt = 1L,
                byteSize = file.length(),
                md5 = md5,
                fileSourceSite = "danbooru",
            ),
        )
        db.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = assetId,
                deviceId = "local",
                path = file.absolutePath,
                rootId = "shared",
                size = file.length(),
                mtimeSeconds = 1L,
                kind = LocationKind.Managed,
                isPrimary = true,
            ),
        )
        db.works.addAsset(workId, assetId)
        db.works.addSource(
            workId,
            site = "danbooru",
            sourceKind = "post",
            sourceId = postId.toString(),
        )
        return assetId
    }

    private fun newDatabase(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }
}
