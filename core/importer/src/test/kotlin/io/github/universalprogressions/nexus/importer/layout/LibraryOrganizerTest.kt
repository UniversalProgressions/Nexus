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
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.model.WorkAssetRole
import io.github.universalprogressions.nexus.model.WorkSource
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
 * 4. 成员 location 被更新为 Managed、layout 被更新；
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
            layout = WorkLayout.Folder,
            folderPath = source.absolutePath,
            files = listOf(a, b),
            source = WorkSource("nhentai", "691431"),
            fileSourceSite = "nhentai",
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

        // e-hentai/nhentai 共用来源中立的 gallery/<内部 workId>/（不再用 gallery_id）
        val workDir = galleryDir(root, workId)
        assertEquals("aaa", File(workDir, "1.jpg").readText())
        assertEquals("bbb", File(workDir, "2.jpg").readText())

        // sidecar 在，且记录了成员
        val sidecarFile = File(workDir, ".nexus.json")
        assertTrue(sidecarFile.isFile)
        val sidecar = GallerySidecarV3.decodeOrNull(sidecarFile.readText())!!
        assertEquals(3, sidecar.schema)
        assertEquals("nhentai", sidecar.fileSourceSite)
        assertEquals("nhentai", sidecar.sources.single().site)
        assertEquals(workId.asUuidString(), sidecar.work.id)
        assertEquals(setOf("1.jpg", "2.jpg"), sidecar.files.map { it.name }.toSet())
        val sourceRef = sidecar.sources.single()
        assertEquals("nhentai", sourceRef.site)
        assertEquals("gallery", sourceRef.sourceKind)
        assertEquals("691431", sourceRef.sourceId)
        assertEquals(listOf(0, 1), database.works.members(workId).map { it.position })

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
        assertEquals(
            setOf(LocationKind.Managed),
            database.works.locationKindsByWork()[workId],
        )
        assertEquals(WorkLayout.Folder, work.layout)
        assertEquals(
            galleryDir(root, workId).absolutePath,
            work.folderPath,
        )
        assertTrue(work.sidecarPath!!.endsWith(".nexus.json"))
    }

    @Test
    fun `locations move to managed kind`() = runTest {
        val source = tmp.newFolder("user")
        val a = file(source, "1.jpg", "aaa")
        val workId = insertWork(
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
                it.path.startsWith(galleryDir(root, workId).absolutePath + File.separator)
            },
        )
    }

    // ------------------------------------------------------------ 幂等 / 冲突
    @Test
    fun `already managed work is a no-op`() = runTest {
        val source = tmp.newFolder("user")
        val a = file(source, "1.jpg", "aaa")
        val workId = insertWork(
            layout = WorkLayout.Folder,
            folderPath = source.absolutePath,
            files = listOf(a),
            locationKind = LocationKind.Managed,
        )

        val root = tmp.newFolder("Nexus")
        val result = organizer.organize(
            workId = workId,
            root = root,
            style = LibraryOrganizer.Style(site = "nhentai", workId = "1", kind = "gallery"),
        )

        assertTrue(result is LibraryOrganizer.Result.AlreadyManaged)
        // 什么都没写
        assertFalse(galleryDir(root, workId).exists())
    }

    @Test
    fun `existing target folder aborts without touching anything`() = runTest {
        val source = tmp.newFolder("user")
        val a = file(source, "1.jpg", "aaa")
        val workId = insertWork(
            layout = WorkLayout.Folder,
            folderPath = source.absolutePath,
            files = listOf(a),
        )

        val root = tmp.newFolder("Nexus")
        // 目标目录已经存在（比如之前整理过、或用户自己建的）
        galleryDir(root, workId).mkdirs()

        val result = organizer.organize(
            workId = workId,
            root = root,
            style = LibraryOrganizer.Style(site = "nhentai", workId = "1", kind = "gallery"),
        )

        assertEquals(
            LibraryOrganizer.Result.Failed(LibraryOrganizer.Reason.TargetExists),
            result,
        )

        // DB 没动：location 仍是外部位置
        val kinds = database.works.locationKindsByWork()[workId]
        assertEquals(setOf(LocationKind.Original), kinds)
        // 源还在
        assertTrue(a.exists())
    }

    // ------------------------------------------------------------ 平铺

    @Test
    fun `single-file danbooru post is flat under the artist`() = runTest {
        val source = tmp.newFolder("user")
        val a = file(source, "__artist_danbooru_123.jpg", "aaa")
        val workId = insertWork(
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
            layout = WorkLayout.Folder,
            folderPath = source.absolutePath,
            files = listOf(a, b),
            fileSourceSite = "danbooru",
        )
        database.works.addSource(
            workId,
            site = "danbooru",
            sourceKind = "pool",
            sourceId = "12345",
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
        assertTrue(
            "整理到最终目录后应写出来源 Pool v4 sidecar",
            File(poolDir, ".nexus-pool.json").isFile,
        )
        val names = poolDir.listFiles()!!
            .filter { it.extension == "jpg" }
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

    @Test
    fun `reordering members with unique position index does not collide`() = runTest {
        val source = tmp.newFolder("user-reorder")
        val x10 = file(source, "x10.jpg", "ten")
        val x2 = file(source, "x2.jpg", "two")
        val x1 = file(source, "x1.jpg", "one")
        val workId = IdFactory.random()
        database.works.insert(
            Work(
                id = workId,
                title = "t",
                kind = WorkKind.Sequence,
                createdAt = 1L,
                source = WorkSource("nhentai", "1"),
                layout = WorkLayout.Folder,
                folderPath = source.absolutePath,
            ),
        )
        val realHasher = RealHasher()
        listOf(x10, x2, x1).forEachIndexed { index, f ->
            val assetId = IdFactory.random()
            database.assets.insert(
                Asset(
                    id = assetId,
                    contentHash = realHasher.hex(f.readBytes()),
                    indexedAt = 1L,
                    byteSize = f.length(),
                    fileSourceSite = "nhentai",
                ),
            )
            database.assets.insertLocation(
                AssetLocation(
                    id = IdFactory.random(),
                    assetId = assetId,
                    deviceId = "local",
                    path = f.absolutePath,
                    rootId = "shared",
                    kind = LocationKind.Original,
                    size = f.length(),
                    mtimeSeconds = 1L,
                ),
            )
            database.works.addAsset(workId, assetId, WorkAssetRole.Page, position = index)
        }
        // 真机上 WorkMemberPositionBackfill 会建这个唯一索引。
        database.driver.execute(
            null,
            "CREATE UNIQUE INDEX work_asset_order ON work_asset(work_id, role, position)",
            0,
        )
        val root = tmp.newFolder("Nexus")

        val result = organizer.organize(
            workId = workId,
            root = root,
            style = LibraryOrganizer.Style(site = "nhentai", workId = "1", kind = "gallery"),
            deleteSource = true,
        )

        assertTrue(result.toString(), result is LibraryOrganizer.Result.Success)
        val members = database.works.members(workId)
        assertEquals(listOf("x1.jpg", "x2.jpg", "x10.jpg"), members.map { File(it.path!!).name })
        assertEquals(listOf(0, 1, 2), members.map { it.position })
        assertFalse("DB 迁移成功后才删除源文件", x1.exists() || x2.exists() || x10.exists())
        val sidecar = GallerySidecarV3.decodeOrNull(
            File(galleryDir(root, workId), ".nexus.json").readText(),
        )!!
        assertEquals(listOf("x1.jpg", "x2.jpg", "x10.jpg"), sidecar.files.map { it.name })
    }

    @Test
    fun `target with same work sidecar is resumed instead of rejected`() = runTest {
        val source = tmp.newFolder("user-resume")
        val image = file(source, "1.jpg", "aaa")
        val workId = insertWork(
            layout = WorkLayout.Folder,
            folderPath = source.absolutePath,
            files = listOf(image),
            source = WorkSource("nhentai", "1"),
            fileSourceSite = "nhentai",
        )
        val root = tmp.newFolder("Nexus")
        val target = LibraryPath.Gallery(root, workId.asUuidString())
        target.workDir.mkdirs()
        File(target.workDir, "1.jpg").writeText("aaa")
        target.sidecarFile.writeText(
            GallerySidecarV3.encode(
                GallerySidecarV3(
                    work = GallerySidecarV3.WorkRef(
                        id = workId.asUuidString(),
                        title = "t",
                        kind = "sequence",
                    ),
                    fileSourceSite = "nhentai",
                    files = listOf(GallerySidecarV3.FileRef("1.jpg", "previous")),
                    sources = listOf(GallerySidecarV3.Source("nhentai", "gallery", "1")),
                ),
            ),
        )

        val result = organizer.organize(
            workId = workId,
            root = root,
            style = LibraryOrganizer.Style(site = "nhentai", workId = "1", kind = "gallery"),
            deleteSource = true,
        )

        assertTrue(result.toString(), result is LibraryOrganizer.Result.Success)
        assertFalse("成功提交后源文件删除", image.exists())
        val sidecar = GallerySidecarV3.decodeOrNull(target.sidecarFile.readText())!!
        assertEquals(listOf("1.jpg"), sidecar.files.map { it.name })
        assertEquals(1, database.works.members(workId).size)
    }

    // ------------------------------------------------------------ helpers

    private fun file(dir: File, name: String, content: String): File =
        File(dir, name).apply { writeText(content) }

    private fun galleryDir(root: File, workId: Id): File {
        val uuid = workId.asUuidString()
        return File(root, "gallery/${uuid.take(2)}/${uuid.drop(2).take(2)}/$uuid")
    }

    private fun insertWork(
        layout: WorkLayout,
        folderPath: String?,
        files: List<File>,
        locationKind: LocationKind = LocationKind.Original,
        source: WorkSource? = null,
        fileSourceSite: String = "unknown",
    ): Id {
        val workId = IdFactory.random()
        database.works.insert(
            Work(
                id = workId,
                title = "t",
                kind = WorkKind.Sequence,
                createdAt = 1L,
                source = source,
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
                    fileSourceSite = fileSourceSite,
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
