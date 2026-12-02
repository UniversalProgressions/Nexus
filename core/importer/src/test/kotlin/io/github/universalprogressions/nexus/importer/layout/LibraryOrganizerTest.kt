package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Hasher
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.Properties

/**
 * 「整理」：就地 → 托管。
 *
 * 见 `docs/spec/storage-layout.md` §6。这里钉住的核心行为：
 *
 * 1. 文件按 §3 的路径规则落到 Nexus 布局；
 * 2. sidecar 落盘；
 * 3. **源文件默认不删**；
 * 4. work 的 ownership / layout 被更新；
 * 5. 目标已存在时**中止，不动任何东西**。
 */
class LibraryOrganizerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var database: NexusDatabase
    private lateinit var organizer: LibraryOrganizer

    @Before
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = NexusDatabase(driver)
        organizer = LibraryOrganizer(database, LibraryWriter(RealHasher()))
    }

    // ------------------------------------------------------------ 正常路径

    @Test
    fun `organizes an nhentai work into its own folder`() = runTest {
        val source = tmp.newFolder("user-gallery")
        val a = file(source, "1.jpg", "aaa")
        val b = file(source, "2.jpg", "bbb")

        val workId = insertWork(
            ownership = Ownership.Original,
            layout = WorkLayout.Folder,
            folderPath = source.absolutePath,
            files = listOf(a, b),
        )

        val root = tmp.newFolder("Nexus")
        val result = organizer.organize(
            workId = workId,
            root = root,
            style = LibraryOrganizer.Style(
                site = "nhentai",
                workId = "691431",
                kind = "gallery",
            ),
        )

        assertTrue(result.toString(), result is LibraryOrganizer.Result.Success)
        result as LibraryOrganizer.Result.Success

        // 文件在 nhentai/691/691431/ 下
        assertEquals("aaa", File(root, "nhentai/691/691431/1.jpg").readText())
        assertEquals("bbb", File(root, "nhentai/691/691431/2.jpg").readText())

        // sidecar 在，且记录了成员
        val sidecarFile = File(root, "nhentai/691/691431/.nexus.json")
        assertTrue(sidecarFile.isFile)
        val sidecar = LibrarySidecar.decodeOrNull(sidecarFile.readText())!!
        assertEquals("nhentai", sidecar.site)
        assertEquals("691431", sidecar.workId)
        assertEquals(setOf("1.jpg", "2.jpg"), sidecar.files.map { it.name }.toSet())

        // 源文件**还在**（默认不删）
        assertTrue("整理不该删用户的源文件", a.exists())
        assertTrue(b.exists())
        assertFalse(result.sourceRemoved)
    }

    @Test
    fun `work becomes managed and points at the new location`() = runTest {
        val source = tmp.newFolder("user")
        val a = file(source, "1.jpg", "aaa")
        val workId = insertWork(
            ownership = Ownership.Original,
            layout = WorkLayout.Folder,
            folderPath = source.absolutePath,
            files = listOf(a),
        )

        val root = tmp.newFolder("Nexus")
        organizer.organize(
            workId = workId,
            root = root,
            style = LibraryOrganizer.Style(site = "nhentai", workId = "1", kind = "gallery"),
        )

        val work = database.works.findById(workId)!!
        assertEquals(Ownership.Managed, work.ownership)
        assertEquals(WorkLayout.Folder, work.layout)
        assertEquals(
            File(root, "nhentai/000/1").absolutePath,
            work.folderPath,
        )
        assertTrue(work.sidecarPath!!.endsWith(".nexus.json"))
    }

    @Test
    fun `locations move to managed kind`() = runTest {
        val source = tmp.newFolder("user")
        val a = file(source, "1.jpg", "aaa")
        val workId = insertWork(
            ownership = Ownership.Original,
            layout = WorkLayout.Folder,
            folderPath = source.absolutePath,
            files = listOf(a),
        )

        val root = tmp.newFolder("Nexus")
        organizer.organize(
            workId = workId,
            root = root,
            style = LibraryOrganizer.Style(site = "nhentai", workId = "1", kind = "gallery"),
        )

        val members = database.works.members(workId)
        assertEquals(1, members.size)

        val locations = database.assets.locationsOf(members.single().assetId)
        // 旧 original location 被删，新的 managed location 指向新路径
        assertTrue(
            "location 应全部是 managed：$locations",
            locations.all { it.kind == LocationKind.Managed },
        )
        assertTrue(
            "路径应指向 Nexus 布局：${locations.map { it.path }}",
            locations.any {
                it.path.contains("${File.separator}nhentai${File.separator}000${File.separator}1")
            },
        )
    }

    @Test
    fun `old managed copy is not marked missing while the file still exists`() = runTest {
        val source = tmp.newFolder("bucket")
        val a = file(source, "abc.jpg", "aaa")

        // 已经在托管布局里、但位置是“历史错误”的那种：
        // 整理器兜底曾经把 danbooru 作品放进 pixiv/unknown。
        //
        // 注意 ownership 仍是 Original —— 已经 managed 的作品 organize 会直接
        // 返回 AlreadyManaged，不会走到位置迁移。这里要复现的是
        // 「danbooru 导入的 location 是 Managed，但 work 还没整理」的状态。
        val workId = insertWork(
            ownership = Ownership.Original,
            layout = WorkLayout.Flat,
            folderPath = source.absolutePath,
            files = listOf(a),
            locationKind = LocationKind.Managed,
        )

        val root = tmp.newFolder("Nexus")
        organizer.organize(
            workId = workId,
            root = root,
            style = LibraryOrganizer.Style(
                site = "danbooru",
                workId = "7424449",
                kind = "artist_post",
            ),
        )

        val assetId = database.works.members(workId).single().assetId
        val locations = database.assets.locationsOf(assetId)

        // copy-first 不删源：文件还在磁盘上，那就不能标 missing，
        // 否则一致性检查会一直报一个并不存在的坏数据。
        val old = locations.first { it.path == a.absolutePath }
        assertFalse("源文件还在，不能标 missing", old.isMissing)

        // 新位置必须是 primary，否则 work 的成员路径还会解析到旧那份。
        val primary = locations.single { it.isPrimary }
        assertTrue("primary 应该是新位置：${'$'}{primary.path}", primary.path != a.absolutePath)
    }
    // ------------------------------------------------------------ 幂等 / 冲突
    @Test
    fun `already managed work is a no-op`() = runTest {
        val source = tmp.newFolder("user")
        val a = file(source, "1.jpg", "aaa")
        val workId = insertWork(
            ownership = Ownership.Managed,
            layout = WorkLayout.Folder,
            folderPath = source.absolutePath,
            files = listOf(a),
        )

        val root = tmp.newFolder("Nexus")
        val result = organizer.organize(
            workId = workId,
            root = root,
            style = LibraryOrganizer.Style(site = "nhentai", workId = "1", kind = "gallery"),
        )

        assertTrue(result is LibraryOrganizer.Result.AlreadyManaged)
        // 什么都没写
        assertFalse(File(root, "nhentai/000/1").exists())
    }

    @Test
    fun `existing target folder aborts without touching anything`() = runTest {
        val source = tmp.newFolder("user")
        val a = file(source, "1.jpg", "aaa")
        val workId = insertWork(
            ownership = Ownership.Original,
            layout = WorkLayout.Folder,
            folderPath = source.absolutePath,
            files = listOf(a),
        )

        val root = tmp.newFolder("Nexus")
        // 目标目录已经存在（比如之前整理过、或用户自己建的）
        File(root, "nhentai/000/1").mkdirs()

        val result = organizer.organize(
            workId = workId,
            root = root,
            style = LibraryOrganizer.Style(site = "nhentai", workId = "1", kind = "gallery"),
        )

        assertEquals(
            LibraryOrganizer.Result.Failed(LibraryOrganizer.Reason.TargetExists),
            result,
        )

        // DB 没动
        assertEquals(Ownership.Original, database.works.findById(workId)!!.ownership)
        // 源还在
        assertTrue(a.exists())
    }

    // ------------------------------------------------------------ 平铺

    @Test
    fun `single-file danbooru post is flat under the artist`() = runTest {
        val source = tmp.newFolder("user")
        val a = file(source, "__artist_danbooru_123.jpg", "aaa")
        val workId = insertWork(
            ownership = Ownership.Original,
            layout = WorkLayout.Folder,
            folderPath = source.absolutePath,
            files = listOf(a),
        )

        val root = tmp.newFolder("Nexus")
        val result = organizer.organize(
            workId = workId,
            root = root,
            style = LibraryOrganizer.Style(
                site = "danbooru",
                workId = "1234567",
                kind = "artist_post",
                artist = LibrarySidecar.Artist(id = "98765", name = "some_artist"),
            ),
        )

        assertTrue(result.toString(), result is LibraryOrganizer.Result.Success)

        // 平铺：不建 {work_id}/ 子目录
        val artistDir = File(root, "danbooru/artists/98765")
        assertTrue(File(artistDir, "__artist_danbooru_123.jpg").isFile)
        // sidecar 用 work_id 命名，不与图片同名
        assertTrue(File(artistDir, "1234567.json").isFile)
        assertFalse(File(artistDir, "1234567").exists())

        assertEquals(WorkLayout.Flat, database.works.findById(workId)!!.layout)
    }

    @Test
    fun `danbooru pool uses the renaming callback`() = runTest {
        val source = tmp.newFolder("user")
        val a = file(source, "__a_123.jpg", "aaa")
        val b = file(source, "__b_456.jpg", "bbb")
        val workId = insertWork(
            ownership = Ownership.Original,
            layout = WorkLayout.Folder,
            folderPath = source.absolutePath,
            files = listOf(a, b),
        )

        val root = tmp.newFolder("Nexus")
        val result = organizer.organize(
            workId = workId,
            root = root,
            style = LibraryOrganizer.Style(
                site = "danbooru",
                workId = "12345",
                kind = "pool",
                // Danbooru pool 的原始文件名不含顺序，必须加前缀（§4.4.1）
                renaming = { file, index -> "%04d_%s".format(index + 1, file.name) },
            ),
        )

        assertTrue(result.toString(), result is LibraryOrganizer.Result.Success)

        val poolDir = File(root, "danbooru/pools/12345")
        val names = poolDir.listFiles()!!
            .filter { it.name != ".nexus.json" }
            .map { it.name }
            .sorted()
        assertEquals(listOf("0001___a_123.jpg", "0002___b_456.jpg"), names)
    }

    // ------------------------------------------------------------ 失败

    @Test
    fun `work with no members fails cleanly`() = runTest {
        val workId = IdFactory.random()
        database.works.insert(
            Work(
                id = workId,
                title = "empty",
                kind = WorkKind.Sequence,
                createdAt = 1L,
                ownership = Ownership.Original,
                layout = WorkLayout.Folder,
            ),
        )

        val result = organizer.organize(
            workId = workId,
            root = tmp.newFolder("Nexus"),
            style = LibraryOrganizer.Style(site = "nhentai", workId = "1", kind = "gallery"),
        )

        assertEquals(
            LibraryOrganizer.Result.Failed(LibraryOrganizer.Reason.NoMembers),
            result,
        )
    }

    @Test
    fun `unknown work fails cleanly`() = runTest {
        val result = organizer.organize(
            workId = IdFactory.random(),
            root = tmp.newFolder("Nexus"),
            style = LibraryOrganizer.Style(site = "nhentai", workId = "1", kind = "gallery"),
        )
        assertEquals(
            LibraryOrganizer.Result.Failed(LibraryOrganizer.Reason.WorkNotFound),
            result,
        )
    }

    // ------------------------------------------------------------ helpers

    private fun file(dir: File, name: String, content: String): File =
        File(dir, name).apply { writeText(content) }

    private fun insertWork(
        ownership: Ownership,
        layout: WorkLayout,
        folderPath: String?,
        files: List<File>,
        locationKind: LocationKind = LocationKind.Original,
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
            ),
        )

        files.forEach { f ->
            val assetId = IdFactory.random()
            database.assets.insert(
                Asset(
                    id = assetId,
                    contentHash = RealHasher().hex(f.readBytes()),
                    indexedAt = 1L,
                    byteSize = f.length(),
                ),
            )
            database.assets.insertLocation(
                AssetLocation(
                    id = IdFactory.random(),
                    assetId = assetId,
                    deviceId = "local",
                    path = f.absolutePath,
                    rootId = "shared",
                    kind = locationKind,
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

    /** 真 SHA-256。整理要按 sha256 找回 asset，测试必须用真算法。 */
    private class RealHasher : Hasher {
        fun hex(bytes: ByteArray): ContentHash =
            ContentHash(MessageDigest.getInstance("SHA-256").digest(bytes))

        override suspend fun hash(
            file: File,
            onProgress: io.github.universalprogressions.nexus.common.Progress,
        ): ContentHash = hex(file.readBytes())

        override suspend fun hashAll(
            files: List<File>,
            concurrency: Int,
        ): io.github.universalprogressions.nexus.hashing.BatchResult {
            val ok = mutableMapOf<File, ContentHash>()
            val errs = mutableListOf<io.github.universalprogressions.nexus.hashing.HashError>()
            files.forEach { f ->
                runCatching { ok[f] = hash(f) }.onFailure {
                    errs += io.github.universalprogressions.nexus.hashing.HashError(
                        f,
                        io.github.universalprogressions.nexus.hashing.HashError.Reason.Io,
                        it.message ?: "",
                    )
                }
            }
            return io.github.universalprogressions.nexus.hashing.BatchResult(ok, errs)
        }
    }
}
