package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.io.File
import java.util.Properties
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalImportServiceTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: NexusDatabase
    private val hasher = Sha256Hasher()

    @Before
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        db = NexusDatabase(driver)
    }

    @Test
    fun `single external file moves into local hash store as a Work with sidecar`() = runTest {
        val root = tmp.newFolder("Nexus")
        val source = tmp.newFolder("outside").let { dir ->
            File(dir, "my photo.png").apply { writeBytes("one".toByteArray()) }
        }
        val hash = hasher.hash(source)
        val hashHex = hash.toHex()

        val result = LocalImportService(db, hasher, clock = { 100L }).import(
            files = listOf(source),
            libraryRoot = root,
        )

        val item = result.items.single()
        assertEquals(1, result.workIds.size)
        assertNull(result.poolId)
        assertTrue(result.skipped.isEmpty())
        val target = LocalHashStore.targetFile(root, hashHex, "png")
        assertTrue(target.isFile)
        assertFalse("成功登记后源文件应已移入 local", source.exists())
        assertTrue(item.movedSource)
        assertFalse(item.reusedLocalFile)
        assertEquals(target.absolutePath, item.localFile.absolutePath)

        val asset = db.assets.findById(item.assetId)!!
        assertEquals("local", asset.fileSourceSite)
        assertEquals(hash, asset.contentHash)
        val location = db.assets.locationsOf(item.assetId).single()
        assertEquals(target.absolutePath, location.path)
        assertEquals(LocationKind.Managed, location.kind)
        assertTrue(location.isPrimary)

        val workId = item.workId!!
        val work = db.works.findById(workId)!!
        assertEquals("my photo", work.title)
        assertEquals(listOf(item.assetId), db.works.members(workId).map { it.assetId })
        val sidecarFile = LocalHashStore.workSidecarFile(target)
        assertTrue(sidecarFile.isFile)
        val sidecar = WorkSidecarV4.decodeOrNull(sidecarFile.readText(Charsets.UTF_8))!!
        assertEquals(workId.asUuidString(), sidecar.work.id)
        assertEquals("my photo", sidecar.work.title)
        assertEquals("local", sidecar.asset.fileSourceSite)
        assertEquals(hashHex, sidecar.asset.sha256)
        assertEquals(target.name, sidecar.asset.name)
        assertTrue(db.pools.byAuthority(PoolAuthority.User).isEmpty())
        assertFalse(root.walkTopDown().any { it.name == ".nexus-pool.json" })
    }

    @Test
    fun `multi file import creates bare assets and optional DB-only user Pool`() = runTest {
        val root = tmp.newFolder("Nexus")
        val dir = tmp.newFolder("outside")
        val a = File(dir, "a.jpg").apply { writeBytes("aaa".toByteArray()) }
        val b = File(dir, "b.jpg").apply { writeBytes("bbb".toByteArray()) }
        val service = LocalImportService(db, hasher, clock = { 100L })

        val first = service.import(listOf(a, b), root)

        assertEquals(2, first.items.size)
        assertTrue(first.workIds.isEmpty())
        assertNull(first.poolId)
        assertTrue(first.items.all { it.workId == null && it.movedSource })
        assertTrue(db.works.all().isEmpty())
        assertTrue(db.pools.byAuthority(PoolAuthority.User).isEmpty())
        assertFalse(root.walkTopDown().any { it.name.endsWith(".nexus-work.json") })
        assertFalse(root.walkTopDown().any { it.name == ".nexus-pool.json" })

        val c = File(dir, "c.jpg").apply { writeBytes("ccc".toByteArray()) }
        val d = File(dir, "d.jpg").apply { writeBytes("ddd".toByteArray()) }
        val second = service.import(
            files = listOf(c, d),
            libraryRoot = root,
            createPool = true,
            poolTitle = "我的本地合集",
        )

        assertEquals(2, second.items.size)
        assertTrue("多图导入仍不自动创建 Work", second.workIds.isEmpty())
        assertTrue(db.works.all().isEmpty())
        val pool = db.pools.findById(second.poolId!!)!!
        assertEquals(PoolKind.LocalCollection, pool.kind)
        assertEquals(PoolAuthority.User, pool.authority)
        assertEquals("我的本地合集", pool.title)
        assertNull("本地多图 Pool 不写 sidecar", pool.sidecarPath)
        assertEquals(
            second.items.map { it.assetId },
            db.pools.membersOf(pool.id).map { it.assetId },
        )
        assertFalse(root.walkTopDown().any { it.name == ".nexus-pool.json" })
    }

    @Test
    fun `external duplicate reuses local asset and single import promotes it to Work`() = runTest {
        val root = tmp.newFolder("Nexus")
        val dir = tmp.newFolder("outside")
        val first = File(dir, "first.jpg").apply { writeBytes("same".toByteArray()) }
        val second = File(dir, "second.jpg").apply { writeBytes("other".toByteArray()) }
        val service = LocalImportService(db, hasher, clock = { 100L })
        val multi = service.import(listOf(first, second), root)
        val originalAssetId = multi.items.first().assetId
        assertNull(multi.items.first().workId)
        val localTarget = multi.items.first().localFile

        val duplicate = File(dir, "duplicate.jpg").apply { writeBytes("same".toByteArray()) }
        val single = service.import(listOf(duplicate), root, now = 200L)

        val item = single.items.single()
        assertTrue(duplicate.isFile)
        assertFalse("命中 local 已有内容时不能删除库外文件", item.movedSource)
        assertTrue(item.reusedLocalFile)
        assertEquals(originalAssetId, item.assetId)
        assertEquals(localTarget.absolutePath, item.localFile.absolutePath)
        assertEquals("local 域不应新增 Asset", 2L, db.assets.count())
        assertNotNull(item.workId)
        assertEquals("duplicate", db.works.findById(item.workId!!)!!.title)
        assertTrue(LocalHashStore.workSidecarFile(localTarget).isFile)
        assertTrue(db.pools.byAuthority(PoolAuthority.User).isEmpty())
    }

    @Test
    fun `same content in danbooru domain is never reused by local import`() = runTest {
        val root = tmp.newFolder("Nexus")
        val source = tmp.newFolder("outside").let { dir ->
            File(dir, "local.jpg").apply { writeBytes("shared".toByteArray()) }
        }
        val hash = hasher.hash(source)
        val danbooruAssetId = IdFactory.random()
        db.assets.insert(
            Asset(
                id = danbooruAssetId,
                contentHash = hash,
                indexedAt = 1L,
                byteSize = source.length(),
                fileSourceSite = "danbooru",
            ),
        )

        val result = LocalImportService(db, hasher, clock = { 100L }).import(
            files = listOf(source),
            libraryRoot = root,
        )

        val localAssetId = result.items.single().assetId
        assertTrue(localAssetId != danbooruAssetId)
        assertEquals("danbooru", db.assets.findById(danbooruAssetId)!!.fileSourceSite)
        assertEquals("local", db.assets.findById(localAssetId)!!.fileSourceSite)
        assertNotNull(db.assets.findByHash("local", hash))
        assertEquals(hash, db.assets.findByHash("danbooru", hash)!!.contentHash)
        assertEquals(2L, db.assets.count())
        assertTrue(db.works.worksContaining(danbooruAssetId).isEmpty())
        assertTrue(LocalHashStore.workSidecarFile(result.items.single().localFile).isFile)
    }

    @Test
    fun `duplicate content within one multi file batch stays external after first copy`() = runTest {
        val root = tmp.newFolder("Nexus")
        val dir = tmp.newFolder("outside")
        val first = File(dir, "one.png").apply { writeBytes("duplicate".toByteArray()) }
        val second = File(dir, "two.png").apply { writeBytes("duplicate".toByteArray()) }

        val result = LocalImportService(db, hasher).import(listOf(first, second), root)

        assertEquals(2, result.items.size)
        assertEquals(result.items[0].assetId, result.items[1].assetId)
        assertTrue(result.items[0].movedSource)
        assertFalse(result.items[1].movedSource)
        assertTrue(result.items[1].reusedLocalFile)
        assertFalse(first.exists())
        assertTrue("批内第二个同内容文件留在库外", second.exists())
        assertTrue(result.workIds.isEmpty())
        assertEquals(1L, db.assets.count())
        assertTrue(db.works.all().isEmpty())
    }

    @Test
    fun `non media file is skipped while supported media imports`() = runTest {
        val root = tmp.newFolder("Nexus")
        val dir = tmp.newFolder("outside")
        val text = File(dir, "notes.txt").apply { writeText("hello") }
        val image = File(dir, "image.webp").apply { writeBytes("webp".toByteArray()) }

        val result = LocalImportService(db, hasher).import(listOf(text, image), root)

        assertEquals(listOf("notes.txt"), result.skipped.map { it.file.name })
        assertEquals(1, result.items.size)
        assertTrue(text.isFile)
        assertFalse(image.exists())
        assertTrue("多文件批次中的有效文件仍不自动创建 Work", result.workIds.isEmpty())
    }

}
