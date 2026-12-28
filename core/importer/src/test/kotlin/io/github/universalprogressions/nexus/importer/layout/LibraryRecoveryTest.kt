package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Hasher
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.sqlite.NexusDb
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
        val workDir = File(root, "nhentai/691/691431").apply { mkdirs() }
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
        assertEquals(
            setOf(LocationKind.Managed),
            database.works.locationKindsByWork()[work.id],
        )
        assertEquals(WorkLayout.Folder, work.layout)
        assertEquals(workDir.absolutePath, work.folderPath)

        // 成员是两个
        assertEquals(2, database.works.members(work.id).size)
        // files[] 的顺序恢复成显式 position
        val recoveredMembers = database.works.members(work.id)
        assertEquals(listOf("1.jpg", "2.jpg"), recoveredMembers.map { File(it.path!!).name })
        assertEquals(listOf(0, 1), recoveredMembers.map { it.position })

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
        val workDir = File(root, "nhentai/000/1").apply { mkdirs() }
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
        // 词表里没有的名字现在会作为来源标签落库（importer.md §2.2）
        val tags = database.works.tags(work.id)
        assertEquals(1, tags.size)
        assertEquals("definitely_not_a_real_tag_xyz", tags.single().first)
    }

    // ------------------------------------------------------------ 幂等

    @Test
    fun `running twice does not duplicate anything`() = runTest {
        val root = tmp.newFolder("Nexus")
        val workDir = File(root, "nhentai/000/1").apply { mkdirs() }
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
        val workDir = File(root, "nhentai/000/1").apply { mkdirs() }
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
        val workDir = File(root, "nhentai/000/1").apply { mkdirs() }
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
        val badDir = File(root, "nhentai/000/1").apply { mkdirs() }
        file(badDir, ".nexus.json", "{ this is not json")
        file(badDir, "1.jpg", "aaa")

        val goodDir = File(root, "nhentai/000/2").apply { mkdirs() }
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

    @Test
    fun `root whose directory cannot be listed is a problem not a silent zero`() = runTest {
        val root = tmp.newFolder("Nexus")
        // 模拟重装后没有「所有文件访问」：目录和路径能 stat，但列不出来。
        val denied = object : File(root.absolutePath) {
            override fun listFiles(): Array<File>? = null
        }

        val result = recovery.recover(denied)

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

    // ------------------------------------------------------------ danbooru（post 级 sidecar）

    @Test
    fun `recovers a danbooru post from its post-level sidecar`() = runTest {
        val root = tmp.newFolder("Nexus")
        val dir = File(root, "danbooru/52/65").apply { mkdirs() }
        val image = file(dir, "5265958887.jpg", "danbooru-image")
        val hash = RealHasher().hex(image.readBytes()).toHex()

        writePostSidecar(
            dir,
            hash,
            DanbooruPostSidecar(
                postId = 12201100,
                title = "blue_archive · akita_hika",
                url = "https://danbooru.donmai.us/posts/12201100",
                sha256 = hash,
                size = image.length(),
                file = image.name,
            ),
        )

        val result = recovery.recover(root)

        assertEquals(1, result.worksRecovered)
        assertEquals(1, result.assetsLinked)
        assertTrue("不该再有无法解析的 sidecar：${result.problems}", result.problems.isEmpty())

        // 身份与导入一致：source = (danbooru, post_id)
        val work = database.works.findBySource("danbooru", "12201100")
        assertNotNull(work)
        assertEquals("blue_archive · akita_hika", work!!.title)
        // 恢复出来的 danbooru 文件在 Nexus 布局下，location 应为 Managed
        assertEquals(
            setOf(LocationKind.Managed),
            database.works.locationKindsByWork()[work.id],
        )
        assertEquals(WorkLayout.Flat, work.layout)
        assertEquals(1, database.works.members(work.id).size)
    }

    @Test
    fun `重建 parent 与 child 的边`() = runTest {
        val root = tmp.newFolder("Nexus")
        val dir = File(root, "danbooru/aa/bb").apply { mkdirs() }
        val parentImage = file(dir, "parent.jpg", "parent-bytes")
        val childImage = file(dir, "child.jpg", "child-bytes")
        val parentHash = RealHasher().hex(parentImage.readBytes()).toHex()
        val childHash = RealHasher().hex(childImage.readBytes()).toHex()

        writePostSidecar(
            dir,
            parentHash,
            DanbooruPostSidecar(
                postId = 1,
                sha256 = parentHash,
                file = parentImage.name,
            ),
        )
        // 子帖的 sidecar 故意写在父帖之后：连边必须等所有 work 都建好
        writePostSidecar(
            dir,
            childHash,
            DanbooruPostSidecar(
                postId = 2,
                parentId = 1,
                sha256 = childHash,
                file = childImage.name,
            ),
        )

        val result = recovery.recover(root)

        assertEquals(2, result.worksRecovered)
        val parent = database.works.findBySource("danbooru", "1")!!
        val child = database.works.findBySource("danbooru", "2")!!
        assertEquals(listOf(child.id), database.works.childrenOf(parent.id))
        assertEquals(listOf(parent.id), database.works.parentsOf(child.id))
    }

    @Test
    fun `post 的标签写进 tagging，词表里没有的建为来源标签`() = runTest {
        // 词表里只放 1girl
        database.db.tagQueries.insertTagIfAbsent(ByteArray(16) { 7 }, "1girl", "general", 0L, 0L)

        val root = tmp.newFolder("Nexus")
        val dir = File(root, "danbooru/cc/dd").apply { mkdirs() }
        val image = file(dir, "tagged.jpg", "tagged")
        val hash = RealHasher().hex(image.readBytes()).toHex()

        writePostSidecar(
            dir,
            hash,
            DanbooruPostSidecar(
                postId = 9,
                sha256 = hash,
                file = image.name,
                tags = listOf(
                    DanbooruPostSidecar.Tag("1girl", "general"),
                    DanbooruPostSidecar.Tag("not_in_vocabulary", "general"),
                ),
            ),
        )

        recovery.recover(root)

        val work = database.works.findBySource("danbooru", "9")!!
        val taggings = database.taggings.forTarget(TagTargetKind.Work, work.id)
        assertEquals("两个标签都写进去", 2, taggings.size)
        assertNotNull(database.tags.findByName("not_in_vocabulary"))
    }

    @Test
    fun `sha256 不符的 post 不建 work`() = runTest {
        val root = tmp.newFolder("Nexus")
        val dir = File(root, "danbooru/ee/ff").apply { mkdirs() }
        val image = file(dir, "replaced.jpg", "actual-content")

        writePostSidecar(
            dir,
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            DanbooruPostSidecar(
                postId = 5,
                sha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                file = image.name,
            ),
        )

        val result = recovery.recover(root)

        assertEquals(0, result.worksRecovered)
        assertNull(database.works.findBySource("danbooru", "5"))
        assertTrue(
            "内容被替换必须报出来：${result.problems}",
            result.problems.any { it is RecoveryProblem.ContentMismatch },
        )
    }

    @Test
    fun `图片缺失的 post 记一条缺失问题`() = runTest {
        val root = tmp.newFolder("Nexus")
        val dir = File(root, "danbooru/11/22").apply { mkdirs() }

        writePostSidecar(
            dir,
            "abcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcd",
            DanbooruPostSidecar(
                postId = 6,
                sha256 = "abcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcd",
                file = "gone.jpg",
            ),
        )

        val result = recovery.recover(root)

        assertEquals(0, result.worksRecovered)
        assertTrue(
            "成员缺失必须报出来：${result.problems}",
            result.problems.any { it is RecoveryProblem.MissingMember },
        )
    }

    @Test
    fun `danbooru 与 library sidecar 共存时各走各的`() = runTest {
        val root = tmp.newFolder("Nexus")

        // ① danbooru post
        val danbooruDir = File(root, "danbooru/33/44").apply { mkdirs() }
        val postImage = file(danbooruDir, "post.jpg", "post-bytes")
        val postHash = RealHasher().hex(postImage.readBytes()).toHex()
        writePostSidecar(
            danbooruDir,
            postHash,
            DanbooruPostSidecar(postId = 77, sha256 = postHash, file = postImage.name),
        )

        // ② nhentai 的 work 级 sidecar
        val workDir = File(root, "nhentai/000/555").apply { mkdirs() }
        val page = file(workDir, "01.jpg", "page-bytes")
        writeSidecar(
            workDir,
            LibraryPath.SIDECAR_FOLDER_NAME,
            LibrarySidecar(
                site = "nhentai",
                workId = "555",
                kind = "gallery",
                files = listOf(ref(page)),
            ),
        )

        val result = recovery.recover(root)

        assertEquals("两种格式各恢复一个 work", 2, result.worksRecovered)
        assertTrue("不该有解析失败：${result.problems}", result.problems.isEmpty())
        assertNotNull(database.works.findBySource("danbooru", "77"))
        assertNotNull(database.works.findBySource("nhentai", "555"))
    }

    @Test
    fun `重跑恢复仍然报告作品数，且不重复建 work`() = runTest {
        val root = tmp.newFolder("Nexus")
        val dir = File(root, "danbooru/77/88").apply { mkdirs() }
        val image = file(dir, "twice.jpg", "twice-bytes")
        val hash = RealHasher().hex(image.readBytes()).toHex()
        writePostSidecar(
            dir,
            hash,
            DanbooruPostSidecar(postId = 88, sha256 = hash, file = image.name),
        )

        val first = recovery.recover(root)
        assertEquals(1, first.worksRecovered)

        // 第二次：work 已存在、会被复用，但**仍然算恢复成功了 1 个**。
        // 早期实现只统计「新建」，重跑时报告会显示「恢复了 0 个」，误导用户以为没生效。
        val second = recovery.recover(root)
        assertEquals("重跑不该显示 0 个", 1, second.worksRecovered)
        assertEquals("不能因为重跑多建一个 work", 1, database.works.summaries().size)
    }

    @Test
    fun `重跑恢复会把“文件还在但标了 missing”的位置纠正回来`() = runTest {
        val root = tmp.newFolder("Nexus")
        val dir = File(root, "danbooru/aa/bb").apply { mkdirs() }
        val image = file(dir, "fix.jpg", "fix-bytes")
        val hash = RealHasher().hex(image.readBytes()).toHex()
        writePostSidecar(
            dir,
            hash,
            DanbooruPostSidecar(postId = 55, sha256 = hash, file = image.name),
        )

        recovery.recover(root)

        val work = database.works.findBySource("danbooru", "55")!!
        val assetId = database.works.members(work.id).single().assetId
        val location = database.assets.locationsOf(assetId).single()

        // 模拟真机上的漂移：文件明明在，DB 却标成丢了
        database.assets.setMissing(location.id, missing = true)

        recovery.recover(root)

        val after = database.assets.locationsOf(assetId).single()
        assertFalse("文件还在，重跑恢复该把 missing 纠正回来", after.isMissing)
    }
    // ------------------------------------------------------------ helpers

    private fun writePostSidecar(dir: File, sha: String, post: DanbooruPostSidecar) {
        File(dir, "$sha.json").writeText(DanbooruPostSidecar.encode(post))
    }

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
