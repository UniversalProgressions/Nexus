package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.util.Properties
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryRecoveryV4Test {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `v4 Work recovery restores sources, tags, artists, parents and local Work`() = runTest {
        val db = newDb()
        val root = tmp.newFolder("Nexus")
        val dir = File(root, "danbooru/aa/bb").apply { mkdirs() }
        val parentFile = File(dir, "parent.jpg").apply { writeText("parent") }
        val childFile = File(dir, "child.jpg").apply { writeText("child") }
        val parentHash = Sha256Hasher().hash(parentFile).toHex()
        val childHash = Sha256Hasher().hash(childFile).toHex()
        val parentId = IdFactory.random()
        val childId = IdFactory.random()
        val parentSidecar = WorkSidecarV4(
            work = WorkSidecarV4.WorkRef(parentId.asUuidString(), "parent", 100L),
            asset = WorkSidecarV4.AssetRef("danbooru", parentHash, parentFile.name),
            sources = listOf(
                SidecarSourceV4(
                    site = "danbooru",
                    sourceKind = "post",
                    sourceId = "100",
                    url = "https://danbooru.donmai.us/posts/100",
                    fetchedAt = 100L,
                    metadata = buildJsonObject {
                        put("payload_schema", "danbooru.post.v1")
                    },
                    tags = listOf(
                        SidecarSourceTagV4(rawName = "artist_one", rawCategory = "artist"),
                    ),
                ),
            ),
            artists = listOf(SidecarArtistV4(42L, "danbooru_artist")),
        )
        val childSidecar = WorkSidecarV4(
            work = WorkSidecarV4.WorkRef(childId.asUuidString(), "child", 101L),
            asset = WorkSidecarV4.AssetRef("danbooru", childHash, childFile.name),
            sources = listOf(
                SidecarSourceV4(
                    site = "danbooru",
                    sourceKind = "post",
                    sourceId = "101",
                ),
            ),
            sourceParents = listOf(
                SidecarSourceParentV4("danbooru", "post", "100"),
            ),
        )
        File(dir, parentFile.name + WorkSidecarV4.FILE_SUFFIX)
            .writeText(WorkSidecarV4.encode(parentSidecar))
        File(dir, childFile.name + WorkSidecarV4.FILE_SUFFIX)
            .writeText(WorkSidecarV4.encode(childSidecar))
        // 旧 Danbooru post sidecar 与 v4 指向同一图片，不能再恢复出另一个 Work。
        File(dir, parentFile.name + ".json").writeText(
            DanbooruPostSidecar.encode(
                DanbooruPostSidecar(
                    postId = 999L,
                    file = parentFile.name,
                    sha256 = parentHash,
                    fetchedAt = 1L,
                ),
            ),
        )

        val localDir = File(root, "local/cc/dd").apply { mkdirs() }
        val localFile = File(localDir, "local-image.jpg").apply { writeText("local") }
        val localHash = Sha256Hasher().hash(localFile).toHex()
        val localId = IdFactory.random()
        File(localFile.absolutePath + WorkSidecarV4.FILE_SUFFIX).writeText(
            WorkSidecarV4.encode(
                WorkSidecarV4(
                    work = WorkSidecarV4.WorkRef(localId.asUuidString(), "local image", 200L),
                    asset = WorkSidecarV4.AssetRef("local", localHash, localFile.name),
                ),
            ),
        )

        val result = LibraryRecovery(
            database = db,
            hasher = Sha256Hasher(),
            deviceId = "test-device",
            rootId = "test-root",
            clock = { 1000L },
        ).recover(root, verifyContent = true)

        assertTrue(result.problems.toString(), result.problems.isEmpty())
        assertEquals(3, result.worksRecovered)
        assertEquals(0, result.poolsRecovered)
        assertEquals(3, result.assetsLinked)
        assertNotNull(db.works.findById(parentId))
        assertNotNull(db.works.findById(childId))
        assertNotNull(db.works.findById(localId))
        assertEquals(listOf(childId), db.works.childrenOf(parentId))
        assertTrue(db.works.childrenOf(childId).isEmpty())

        val parentSource = db.works.sources(parentId).single()
        assertEquals("100", parentSource.sourceId)
        assertTrue(parentSource.metadataJson.orEmpty().contains("danbooru.post.v1"))
        assertEquals(listOf("artist_one"), db.works.sourceTags(parentSource.id).map { it.rawName })
        assertTrue(
            db.taggings.forTarget(TagTargetKind.Work, parentId)
                .any { it.source == TagSource.Import },
        )
        assertEquals(listOf(42L), db.artists.workArtists(parentId).map { it.artistId })
        assertTrue(db.works.sources(childId).single().sourceId == "101")
        assertEquals(
            "child.jpg.nexus-work.json",
            File(db.works.findById(childId)!!.sidecarPath!!).name,
        )
        val localAsset = db.assets.findById(db.works.members(localId).single().assetId)!!
        assertEquals("local", localAsset.fileSourceSite)
        assertNotNull(db.assets.findByHash("local", localAsset.contentHash))
        assertTrue(db.works.sources(localId).isEmpty())
        // 旧 post sidecar 被 v4 跳过，不能产生 post 999 的 Work。
        assertTrue(db.works.findSource("danbooru", "post", "999") == null)
    }

    @Test
    fun `v4 Pool recovery restores ordered members and skips legacy gallery sidecar in same directory`() = runTest {
        val db = newDb()
        val root = tmp.newFolder("Nexus")
        val poolId = IdFactory.random()
        val dir = File(root, "gallery/${poolId.asUuidString().take(2)}/${poolId.asUuidString().drop(2).take(2)}/${poolId.asUuidString()}")
            .apply { mkdirs() }
        val p0 = File(dir, "0001.jpg").apply { writeText("page-one") }
        val p1 = File(dir, "0002.jpg").apply { writeText("page-two") }
        val p0Hash = Sha256Hasher().hash(p0).toHex()
        val p1Hash = Sha256Hasher().hash(p1).toHex()
        val sidecar = PoolSidecarV4(
            pool = PoolSidecarV4.PoolRef(
                id = poolId.asUuidString(),
                kind = "gallery",
                title = "Recovered Gallery",
                createdAt = 123L,
            ),
            sources = listOf(
                SidecarSourceV4(
                    site = "nhentai",
                    sourceKind = "gallery",
                    sourceId = "555",
                    url = "https://nhentai.net/g/555",
                    fetchedAt = 10L,
                    metadata = buildJsonObject {
                        put("payload_schema", "nhentai.gallery.v1")
                    },
                    tags = listOf(
                        SidecarSourceTagV4(rawName = "artist_tag", rawCategory = "artist"),
                    ),
                ),
            ),
            artists = listOf(SidecarArtistV4(77L, "nhentai_artist")),
            members = listOf(
                SidecarAssetRefV4("nhentai", p0Hash, p0.name),
                SidecarAssetRefV4("nhentai", p1Hash, p1.name),
            ),
        )
        val sidecarFile = File(dir, PoolSidecarV4.FILE_NAME)
            .apply { writeText(PoolSidecarV4.encode(sidecar)) }
        // 旧 v3 sidecar 即使内容不可解析，也被同目录 v4 Pool 覆盖跳过。
        File(dir, ".nexus.json").writeText("{}")

        val result = LibraryRecovery(
            database = db,
            hasher = Sha256Hasher(),
            deviceId = "test-device",
            rootId = "test-root",
            clock = { 1000L },
        ).recover(root, verifyContent = true)

        assertTrue(result.problems.toString(), result.problems.isEmpty())
        assertEquals(0, result.worksRecovered)
        assertEquals(1, result.poolsRecovered)
        assertEquals(2, result.assetsLinked)
        val pool = db.pools.findById(poolId)!!
        assertEquals("Recovered Gallery", pool.title)
        assertEquals(PoolKind.Gallery, pool.kind)
        assertEquals(PoolAuthority.Source, pool.authority)
        assertEquals(sidecarFile.absolutePath, pool.sidecarPath)
        val expectedMembers = listOf(
            db.assets.findByHash("nhentai", hex(p0Hash))!!.id,
            db.assets.findByHash("nhentai", hex(p1Hash))!!.id,
        )
        assertEquals(
            expectedMembers,
            db.pools.membersOf(poolId).map { it.assetId },
        )
        assertTrue(
            db.pools.sourcesOf(poolId).single().metadataJson.orEmpty().contains("nhentai.gallery.v1"),
        )
        val source = db.pools.sourcesOf(poolId).single()
        assertEquals(listOf("artist_tag"), db.pools.tagsOfSource(source.id).map { it.rawName })
        assertEquals(listOf(77L), db.pools.sourceArtistsOf(poolId).map { it.artistId })
        assertTrue(
            db.taggings.forTarget(TagTargetKind.Pool, poolId)
                .any { it.source == TagSource.Import },
        )
        assertTrue(db.works.all().isEmpty())
    }

    @Test
    fun `Danbooru pool sidecar links already recovered Work assets by source and hash`() = runTest {
        val db = newDb()
        val root = tmp.newFolder("Nexus")
        val dir = File(root, "danbooru/aa/bb").apply { mkdirs() }
        val a = File(dir, "post-a.jpg").apply { writeText("post-a") }
        val b = File(dir, "post-b.jpg").apply { writeText("post-b") }
        val hashA = Sha256Hasher().hash(a).toHex()
        val hashB = Sha256Hasher().hash(b).toHex()
        val workA = IdFactory.random()
        val workB = IdFactory.random()
        File(dir, a.name + WorkSidecarV4.FILE_SUFFIX).writeText(
            WorkSidecarV4.encode(
                WorkSidecarV4(
                    work = WorkSidecarV4.WorkRef(workA.asUuidString(), "A", 1L),
                    asset = WorkSidecarV4.AssetRef("danbooru", hashA, a.name),
                    sources = listOf(SidecarSourceV4("danbooru", "post", "200")),
                ),
            ),
        )
        File(dir, b.name + WorkSidecarV4.FILE_SUFFIX).writeText(
            WorkSidecarV4.encode(
                WorkSidecarV4(
                    work = WorkSidecarV4.WorkRef(workB.asUuidString(), "B", 1L),
                    asset = WorkSidecarV4.AssetRef("danbooru", hashB, b.name),
                    sources = listOf(SidecarSourceV4("danbooru", "post", "201")),
                ),
            ),
        )
        val poolId = IdFactory.random()
        val poolDir = File(root, "danbooru/pools/999").apply { mkdirs() }
        File(poolDir, PoolSidecarV4.FILE_NAME).writeText(
            PoolSidecarV4.encode(
                PoolSidecarV4(
                    pool = PoolSidecarV4.PoolRef(poolId.asUuidString(), "danbooru_pool", "Pool", 1L),
                    sources = listOf(SidecarSourceV4("danbooru", "pool", "999")),
                    members = listOf(
                        SidecarAssetRefV4("danbooru", hashB, b.name),
                        SidecarAssetRefV4("danbooru", hashA, a.name),
                    ),
                ),
            ),
        )

        val result = LibraryRecovery(
            database = db,
            hasher = Sha256Hasher(),
            deviceId = "test-device",
            rootId = "test-root",
            clock = { 1000L },
        ).recover(root, verifyContent = true)

        assertTrue(result.problems.toString(), result.problems.isEmpty())
        assertEquals(2, result.worksRecovered)
        assertEquals(1, result.poolsRecovered)
        assertNotNull(db.works.findById(workA))
        assertNotNull(db.works.findById(workB))
        assertEquals(
            listOf(
                db.assets.findByHash("danbooru", hex(hashB))!!.id,
                db.assets.findByHash("danbooru", hex(hashA))!!.id,
            ),
            db.pools.membersOf(poolId).map { it.assetId },
        )
        assertEquals("999", db.pools.sourcesOf(poolId).single().sourceId)
    }

    private fun hex(value: String): io.github.universalprogressions.nexus.model.ContentHash =
        io.github.universalprogressions.nexus.model.ContentHash(
            ByteArray(32) { index ->
                value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
            },
        )

    private fun newDb(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }
}
