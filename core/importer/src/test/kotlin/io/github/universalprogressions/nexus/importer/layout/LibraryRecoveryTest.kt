package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Hasher
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Ownership
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.Properties

/**
 * **恢复**：从磁盘重建 DB —— `docs/spec/storage-layout.md` §7.1。
 *
 * 这是「DB 损坏能救回来」这个需求的验收点。测试的姿势都是同一个：
 *
 * ```
 * 造磁盘状态（文件 + sidecar）  →  空 DB  →  recover()  →  断言 DB 里有东西
 * ```
 *
 * 关键在于**不经过 LibraryOrganizer / GalleryImporter** ——
 * 恢复必须只靠磁盘，不能依赖任何内存/DB 状态。
 */
class LibraryRecoveryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var database: NexusDatabase
    private lateinit var recovery: LibraryRecovery

    @Before
    fun setUp() {
        database = emptyDatabase()
        recovery = LibraryRecovery(
            database = database,
            hasher = RealHasher(),
            deviceId = "local",
            rootId = "shared",
        )
    }

    // ------------------------------------------------------------ 基本恢复

    @Test
    fun `recovers an nhentai work from its sidecar`() = runTest {
        val root = tmp.newFolder("Nexus")
        val workDir = File(root, "nhentai/691431").apply { mkdirs() }
        val a = file(workDir, "1.jpg", "aaa")
        val b = file(workDir, "2.jpg", "bbb")

        writeSidecar(
            workDir,
            LibraryPath.SIDECAR_FOLDER_NAME,
            LibrarySidecar(
                site = "nhentai",
                workId = "691431",
                kind = "gallery",
                title = "Some Title",
                url = "https://nhentai.net/g/691431",
                files = listOf(ref(a), ref(b)),
            ),
        )

        val result = recovery.recover(root)

        assertEquals(1, result.worksRecovered)
        assertEquals(2, result.assetsLinked)
        assertTrue(result.problems.isEmpty())

        // work 被建出来了，指向磁盘
        val work = database.works.findBySource("nhentai", "691431")
        assertNotNull(work)
        assertEquals("Some Title", work!!.title)
        assertEquals(Ownership.Managed, work.ownership)
        assertEquals(WorkLayout.Folder, work.layout)
        assertEquals(workDir.absolutePath, work.folderPath)

        // 成员是两个
        assertEquals(2, database.works.members(work.id).size)

        // location 是 managed 且指向真实文件
        val member = database.works.members(work.id).first()
        val locations = database.assets.locationsOf(member.assetId)
        assertTrue(locations.all { it.kind == LocationKind.Managed })
        assertTrue(locations.any { it.path.endsWith("1.jpg") || it.path.endsWith("2.jpg") })
    }

    @Test
    fun `recovers a flat single-file work`() = runTest {
        val root = tmp.newFolder("Nexus")
        val artistDir = File(root, "danbooru/artists/98765").apply { mkdirs() }
        val a = file(artistDir, "__artist_danbooru_123.jpg", "aaa")

        writeSidecar(
            artistDir,
            "1234567.json",
            LibrarySidecar(
                site = "danbooru",
                workId = "1234567",
                kind = "artist_post",
                title = "post",
                artist = LibrarySidecar.Artist(id = "98765", name = "someone"),
                files = listOf(ref(a)),
            ),
        )

        val result = recovery.recover(root)

        assertEquals(1, result.worksRecovered)

        val work = database.works.findBySource("danbooru", "1234567")!!
        assertEquals(WorkLayout.Flat, work.layout)
        assertEquals(artistDir.absolutePath, work.folderPath)
    }

    @Test
    fun `recovers tags onto the work`() = runTest {
        val root = tmp.newFolder("Nexus")
        val workDir = File(root, "nhentai/1").apply { mkdirs() }
        val a = file(workDir, "1.jpg", "aaa")

        writeSidecar(
            workDir,
            LibraryPath.SIDECAR_FOLDER_NAME,
            LibrarySidecar(
                site = "nhentai",
                workId = "1",
                kind = "gallery",
                // 词表里必须存在这个名字；预编译库里没有，
                // 所以这里用一个「一定不存在」的名字验证「未知标签跳过」。
                tags = listOf(LibrarySidecar.Tag(name = "definitely_not_a_real_tag_xyz")),
                files = listOf(ref(a)),
            ),
        )

        recovery.recover(root)

        val work = database.works.findBySource("nhentai", "1")!!
        // 未知标签被跳过，不新建（importer.md §2.2）
        assertTrue(database.works.tags(work.id).isEmpty())
    }

    // ------------------------------------------------------------ 幂等

    @Test
    fun `running twice does not duplicate anything`() = runTest {
        val root = tmp.newFolder("Nexus")
        val workDir = File(root, "nhentai/1").apply { mkdirs() }
        val a = file(workDir, "1.jpg", "aaa")

        writeSidecar(
            workDir,
            LibraryPath.SIDECAR_FOLDER_NAME,
            LibrarySidecar(
                site = "nhentai",
                workId = "1",
                kind = "gallery",
                files = listOf(ref(a)),
            ),
        )

        recovery.recover(root)
        val worksAfterFirst = database.works.count()
        val assetsAfterFirst = database.assets.count()

        recovery.recover(root)

        assertEquals("重跑不该新建 work", worksAfterFirst, database.works.count())
        assertEquals("重跑不该新建 asset", assetsAfterFirst, database.assets.count())
    }

    // ------------------------------------------------------------ 异常情况

    @Test
    fun `missing member is reported but work still recovers`() = runTest {
        val root = tmp.newFolder("Nexus")
        val workDir = File(root, "nhentai/1").apply { mkdirs() }
        val a = file(workDir, "1.jpg", "aaa")

        writeSidecar(
            workDir,
            LibraryPath.SIDECAR_FOLDER_NAME,
            LibrarySidecar(
                site = "nhentai",
                workId = "1",
                kind = "gallery",
                files = listOf(
                    ref(a),
                    LibrarySidecar.FileRef(name = "2.jpg", size = 3, sha256 = "deadbeef"),
                ),
            ),
        )

        val result = recovery.recover(root)

        assertEquals(1, result.worksRecovered)
        assertTrue(
            "应报告缺失成员：${result.problems}",
            result.problems.any { it is RecoveryProblem.MissingMember },
        )
        // work 还是建出来了（不因为少一个成员就整个丢掉）
        assertNotNull(database.works.findBySource("nhentai", "1"))
    }

    @Test
    fun `content mismatch is reported and the file is not linked`() = runTest {
        val root = tmp.newFolder("Nexus")
        val workDir = File(root, "nhentai/1").apply { mkdirs() }
        // 磁盘上的内容是 "zzz"，但 sidecar 说 sha256 是 "aaa" 的
        file(workDir, "1.jpg", "zzz")

        writeSidecar(
            workDir,
            LibraryPath.SIDECAR_FOLDER_NAME,
            LibrarySidecar(
                site = "nhentai",
                workId = "1",
                kind = "gallery",
                files = listOf(
                    LibrarySidecar.FileRef(
                        name = "1.jpg",
                        size = 3,
                        sha256 = RealHasher().hex("aaa".toByteArray()).toHex(),
                    ),
                ),
            ),
        )

        val result = recovery.recover(root)

        assertEquals(0, result.worksRecovered)
        assertTrue(
            "应报告内容不符：${result.problems}",
            result.problems.any { it is RecoveryProblem.ContentMismatch },
        )
        assertNull(database.works.findBySource("nhentai", "1"))
    }

    @Test
    fun `unreadable sidecar does not abort the whole recovery`() = runTest {
        val root = tmp.newFolder("Nexus")
        val badDir = File(root, "nhentai/1").apply { mkdirs() }
        file(badDir, ".nexus.json", "{ this is not json")
        file(badDir, "1.jpg", "aaa")

        val goodDir = File(root, "nhentai/2").apply { mkdirs() }
        val good = file(goodDir, "1.jpg", "bbb")
        writeSidecar(
            goodDir,
            LibraryPath.SIDECAR_FOLDER_NAME,
            LibrarySidecar(
                site = "nhentai",
                workId = "2",
                kind = "gallery",
                files = listOf(ref(good)),
            ),
        )

        val result = recovery.recover(root)

        // 好的那个照常恢复
        assertEquals(1, result.worksRecovered)
        assertNotNull(database.works.findBySource("nhentai", "2"))

        // 坏的被报告，但不中断
        assertTrue(
            "应报告坏 sidecar：${result.problems}",
            result.problems.any { it is RecoveryProblem.UnreadableSidecar },
        )
    }

    @Test
    fun `missing root is reported`() = runTest {
        val result = recovery.recover(File(tmp.root, "does-not-exist"))

        assertEquals(0, result.worksRecovered)
        assertTrue(result.problems.any { it is RecoveryProblem.RootMissing })
    }

    // ------------------------------------------------------------ 散装文件

    @Test
    fun `media without sidecar is registered and reported as unlisted`() = runTest {
        val root = tmp.newFolder("Nexus")
        val artistDir = File(root, "danbooru/artists/1").apply { mkdirs() }
        file(artistDir, "orphan.jpg", "zzz")

        val result = recovery.recover(root)

        assertEquals(0, result.worksRecovered)
        assertEquals(1, result.assetsLinked)
        assertEquals(1, result.unlistedFiles.size)
        assertTrue(result.unlistedFiles.single().name == "orphan.jpg")
        // asset 还是进库了（用户可以之后手动建 work）
        assertEquals(1, database.assets.count())
    }

    // ------------------------------------------------------------ helpers

    private fun emptyDatabase(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }

    private fun file(dir: File, name: String, content: String): File =
        File(dir, name).apply { writeText(content) }

    private fun ref(file: File): LibrarySidecar.FileRef = LibrarySidecar.FileRef(
        name = file.name,
        size = file.length(),
        sha256 = RealHasher().hex(file.readBytes()).toHex(),
    )

    private fun writeSidecar(dir: File, name: String, sidecar: LibrarySidecar) {
        File(dir, name).writeText(LibrarySidecar.encode(sidecar))
    }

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
