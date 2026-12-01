package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.importer.layout.DanbooruPostSidecar
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Ownership
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties

/**
 * 归属 × 形态的二维删除语义 —— `docs/spec/storage-layout.md` §1。
 *
 * 这个测试存在的理由：以前的 `WorkLayout` 把「能不能删文件」和「文件怎么摆」
 * 混成一个枚举，导致 `original + folder` 这种组合**无法表达**。
 * 拆开后必须验证四种组合都正确。
 *
 * | 归属 | 形态 | 期望 |
 * |---|---|---|
 * | Original | Flat | 不删文件 |
 * | Original | Folder | 不删文件（**旧枚举表达不了这个**） |
 * | Managed | Flat | 只删成员文件，父目录保留 |
 * | Managed | Folder | 删整个目录 |
 */
class WorkDeleterOwnershipTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var database: NexusDatabase
    private lateinit var deleter: WorkDeleter

    private fun setUpDatabase() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = NexusDatabase(driver)
        deleter = WorkDeleter(database)
    }

    @After
    fun tearDown() {
        // 内存库随 driver 一起消失，无需显式关闭
    }

    // ------------------------------------------------------------ Original

    @Test
    fun `original flat work never deletes files`() = runTest {
        setUpDatabase()

        val dir = tmp.newFolder("user")
        val a = file(dir, "1.jpg", "aaa")

        val workId = insertWork(
            ownership = Ownership.Original,
            layout = WorkLayout.Flat,
            folderPath = dir.absolutePath,
            files = listOf(a),
        )

        val plan = deleter.plan(workId)!!
        assertFalse("original 不该碰文件", plan.deletesFiles)
        assertTrue(plan.files.isEmpty())
        assertTrue(plan.folders.isEmpty())
        assertTrue(plan.canDelete)
    }

    @Test
    fun `original folder work never deletes files either`() = runTest {
        setUpDatabase()

        // 这是旧枚举**表达不了**的组合：用户指定的一个目录，形态是 folder。
        // 旧版只能写成 folder_per_work，那会被当成「可以删目录」。
        val dir = tmp.newFolder("user-gallery")
        val a = file(dir, "1.jpg", "aaa")
        val b = file(dir, "2.jpg", "bbb")

        val workId = insertWork(
            ownership = Ownership.Original,
            layout = WorkLayout.Folder,
            folderPath = dir.absolutePath,
            files = listOf(a, b),
        )

        val plan = deleter.plan(workId)!!
        assertFalse("就地登记的目录，删 work 不能删目录", plan.deletesFiles)
        assertTrue(plan.folders.isEmpty())

        // 执行后文件还在
        deleter.execute(plan)
        assertTrue(a.exists())
        assertTrue(b.exists())
    }

    // ------------------------------------------------------------ Original + 主动删文件

    @Test
    fun `original work deletes files only when explicitly asked`() = runTest {
        setUpDatabase()

        val dir = tmp.newFolder("danbooru-bucket")
        val image = file(dir, "abc.jpg", "img")
        val sidecar = file(
            dir,
            "abc.json",
            DanbooruPostSidecar.encode(
                DanbooruPostSidecar(postId = 7, sha256 = "x", file = "abc.jpg"),
            ),
        )

        val workId = insertWork(
            ownership = Ownership.Original,
            layout = WorkLayout.Flat,
            folderPath = dir.absolutePath,
            files = listOf(image),
        )

        // 默认：一个文件都不碰（这是那个"安全"的默认动作）
        assertFalse(deleter.plan(workId)!!.deletesFiles)

        // 明确要求后才删：图 + 我们写的 sidecar，目录仍保留
        val plan = deleter.plan(workId, includeFiles = true)!!
        assertTrue(plan.deletesFiles)
        assertTrue("Original 永远不删目录", plan.folders.isEmpty())

        deleter.execute(plan)
        assertFalse(image.exists())
        assertFalse("sidecar 必须一起删，否则「从磁盘恢复」会把它建回来", sidecar.exists())
        assertTrue("目录不是我们的，必须保留", dir.isDirectory)
    }

    @Test
    fun `json beside the image is only deleted when it is our sidecar`() = runTest {
        setUpDatabase()

        val dir = tmp.newFolder("user")
        val image = file(dir, "photo.jpg", "img")
        // 同名 json，但不是我们的格式 —— 可能是用户自己的元数据
        val userJson = file(dir, "photo.json", """{"exif":"whatever"}""")

        val workId = insertWork(
            ownership = Ownership.Original,
            layout = WorkLayout.Flat,
            folderPath = dir.absolutePath,
            files = listOf(image),
        )

        val plan = deleter.plan(workId, includeFiles = true)!!
        assertEquals(1, plan.files.size) // 只认领图片

        deleter.execute(plan)
        assertFalse(image.exists())
        assertTrue("不认识的 json 不能删", userJson.exists())
    }

    // ------------------------------------------------------------ Managed

    @Test
    fun `managed flat work deletes its files but keeps the parent dir`() = runTest {
        setUpDatabase()

        val dir = tmp.newFolder("artists")
        val artistDir = File(dir, "1").apply { mkdirs() }
        val mine = file(artistDir, "123.jpg", "aaa")
        val neighbour = file(artistDir, "456.jpg", "bbb") // 别的 work 的
        val sidecar = file(artistDir, "123.json", "{}")

        val workId = insertWork(
            ownership = Ownership.Managed,
            layout = WorkLayout.Flat,
            folderPath = artistDir.absolutePath,
            sidecarPath = sidecar.absolutePath,
            files = listOf(mine),
        )

        val plan = deleter.plan(workId)!!
        assertTrue(plan.deletesFiles)
        assertTrue(plan.folders.isEmpty())

        deleter.execute(plan)

        assertFalse("自己的文件该删", mine.exists())
        assertFalse("sidecar 也该删", sidecar.exists())
        assertTrue("父目录必须保留", artistDir.isDirectory)
        assertTrue("别人的文件必须保留", neighbour.exists())
    }

    @Test
    fun `managed folder work deletes the whole directory`() = runTest {
        setUpDatabase()

        val dir = tmp.newFolder("nhentai")
        val workDir = File(dir, "691431").apply { mkdirs() }
        file(workDir, "1.jpg", "aaa")
        file(workDir, "2.jpg", "bbb")
        file(workDir, ".nexus.json", "{}")

        val workId = insertWork(
            ownership = Ownership.Managed,
            layout = WorkLayout.Folder,
            folderPath = workDir.absolutePath,
            sidecarPath = File(workDir, ".nexus.json").absolutePath,
            files = listOf(File(workDir, "1.jpg"), File(workDir, "2.jpg")),
        )

        val plan = deleter.plan(workId)!!
        assertTrue(plan.deletesFiles)
        assertEquals(listOf(workDir), plan.folders)

        deleter.execute(plan)
        assertFalse("目录应该被删掉", workDir.exists())
        assertTrue("上级目录保留", dir.isDirectory)
    }

    // ------------------------------------------------------------ 防护

    @Test
    fun `managed folder with foreign files is blocked`() = runTest {
        setUpDatabase()

        val dir = tmp.newFolder("nhentai")
        val workDir = File(dir, "1").apply { mkdirs() }
        file(workDir, "1.jpg", "aaa")
        file(workDir, "notes.txt", "not ours")

        val workId = insertWork(
            ownership = Ownership.Managed,
            layout = WorkLayout.Folder,
            folderPath = workDir.absolutePath,
            files = listOf(File(workDir, "1.jpg")),
        )

        val plan = deleter.plan(workId)!!
        assertFalse("目录里有别人的文件，不该允许删", plan.canDelete)
        assertEquals(1, plan.blockers.size)

        // 文件一个都没少
        assertTrue(File(workDir, "notes.txt").exists())
        assertTrue(File(workDir, "1.jpg").exists())
    }

    // ------------------------------------------------------------ helpers

    private fun file(dir: File, name: String, content: String): File =
        File(dir, name).apply {
            parentFile?.mkdirs()
            writeText(content)
        }

    private fun insertWork(
        ownership: Ownership,
        layout: WorkLayout,
        folderPath: String?,
        files: List<File>,
        sidecarPath: String? = null,
    ): Id {
        val workId = IdFactory.random()
        database.works.insert(
            Work(
                id = workId,
                title = "t",
                kind = WorkKind.Sequence,
                createdAt = 1L,
                ownership = ownership,
                layout = layout,
                folderPath = folderPath,
                sidecarPath = sidecarPath,
            ),
        )

        files.forEach { f ->
            val assetId = IdFactory.random()
            database.assets.insert(
                Asset(
                    id = assetId,
                    contentHash = ContentHash(ByteArray(32) { (f.name.hashCode() + it).toByte() }),
                    indexedAt = 1L,
                    byteSize = f.length(),
                ),
            )
            database.assets.insertLocation(
                AssetLocation(
                    id = IdFactory.random(),
                    assetId = assetId,
                    deviceId = "test",
                    path = f.absolutePath,
                    rootId = "test",
                    kind = LocationKind.Managed,
                    isPrimary = true,
                    isMissing = false,
                    size = f.length(),
                    mtimeSeconds = 1L,
                ),
            )
            database.works.addAsset(workId, assetId)
        }

        return workId
    }
}
