package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.gallerydl.DanbooruTreeFetcher
import io.github.universalprogressions.nexus.gallerydl.TreeScope
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes

/**
 * **联网端到端测试** —— 真实拉树 + 真实下载 + 真实落盘 + 写 DB。
 *
 * 用用户提供的链接：
 * ```
 * https://danbooru.donmai.us/posts/12177412?q=parent%3A12175617
 * ```
 *
 * ## 它不在默认的 `test` 里
 *
 * 一次约 50 秒，还依赖外网与特定帖子存在 —— 放进默认测试会让每次改代码都多等一分钟。
 * 单独跑（模块及其依赖没变时会被 Gradle 判 UP-TO-DATE，零耗时）：
 *
 * ```
 * ./gradlew :core:importer:networkTest
 * ```
 *
 * 强制重跑加 `--rerun-tasks`。
 */
class DanbooruEndToEndTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val hasher = Sha256Hasher()

    /** 会落盘的扩展名：普通图片、视频回退、ugoira 原 zip。旁车是 `.json`，不算。 */
    private val MEDIA_EXTENSIONS =
        setOf("jpg", "jpeg", "png", "webp", "gif", "zip", "webm", "mp4")

    private fun client() = DanbooruClient(
        httpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build(),
        minIntervalMillis = 1_000,
    )

    /**
     * ## 为什么超时给到 5 分钟
     *
     * 这是**真实联网**的端到端测试：拉整棵关系树（多次 API 调用）
     * + 逐张下载图片 + 落盘 + 写库。而 [client] 里有 1 秒节流
     * （`minIntervalMillis`），光请求间隔就够可观了。
     *
     * `runTest` 默认只等 60 秒 —— 全部模块一起跑、机器负载高的时候会
     * 报 `UncompletedCoroutinesError: After waiting for 1m`（实测过：
     * 单独跑必过，跑全量时偶发）。这不是逻辑错，是超时太紧。
     *
     * 正常情况这个测试 20–40 秒就结束，5 分钟只在真的卡住时才会命中。
     *
     * > 它**已经**从默认 `test` 任务里排除（见 `core/importer/build.gradle.kts`），
     * > 改用 `./gradlew :core:importer:networkTest` 单独跑。
     */
    @Test
    fun `full pipeline fetch tree download write db`() = runTest(timeout = 5.minutes) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val database = NexusDatabase(driver)

        val c = client()
        val root = tmp.newFolder("Nexus")

        // ── 1. 拉树 ────────────────────────────────────────────
        // 显式要整棵树 —— 默认只拉一张
        val tree = DanbooruTreeFetcher(c).fetchTree(12177412L, scope = TreeScope.WholeTree)
        println("=== tree ===")
        println("root=${tree.rootId} nodes=${tree.nodes.size}")
        tree.nodes.forEach { println("  post ${it.id} parent=${it.parentId} ext=${it.fileExt}") }

        assertTrue("至少应有根 + 叶子", tree.nodes.size >= 2)
        assertEquals(12175617L, tree.rootId)

        // ── 2. 写 DB ───────────────────────────────────────────
        val dbResult = DanbooruTreeImporter(database).import(tree)
        println("=== db ===")
        println("created=${dbResult.created} reused=${dbResult.reused} edges=${dbResult.edges}")
        assertEquals(tree.nodes.size, dbResult.created)

        // ── 3. 下载 + 落盘 + 入库 ─────────────────────────────
        //
        // 三步都要做：光落盘不够，还要写 asset/location/work_asset，
        // 否则 UI 显示「无封面、0 页」。
        val writer = DanbooruLibraryWriter(hasher)
        val postImporter = DanbooruPostImporter(database, "test", "test", clock = { 2000L })
        var ok = 0
        var failed = 0

        for (post in tree.downloadable) {
            val url = post.resolveUrl("https://danbooru.donmai.us") ?: continue
            val resp = runCatching { c.openDownload(url) }.getOrNull()
            if (resp == null) {
                failed++
                continue
            }
            val bytes = resp.use { it.body?.bytes() }
            if (bytes == null) {
                failed++
                continue
            }

            when (val r = writer.write(post, bytes, root, url)) {
                is DanbooruLibraryWriter.Result.Success -> {
                    val assetId = postImporter.import(post, r)
                    if (assetId == null) {
                        failed++
                        println("  FAILED post ${post.id}: work missing")
                    } else {
                        ok++
                        println("  saved ${r.imageFile.parentFile?.name}/${r.imageFile.name} (${r.size}B)")
                    }
                }

                is DanbooruLibraryWriter.Result.Failed -> {
                    failed++
                    println("  FAILED post ${post.id}: ${r.reason}")
                }
            }
        }

        println("=== download ===")
        println("ok=$ok failed=$failed")
        assertTrue("应该至少下载成功一张", ok > 0)

        // ── 3.5 库列表能看到封面与页数 ──────────────────────────
        val summaries = database.works.summaries()
        println("=== library ===")
        summaries.forEach { s ->
            println("  ${s.title} members=${s.memberCount} cover=${s.coverPath?.substringAfterLast('/')}")
        }
        assertTrue("库里应该有作品", summaries.isNotEmpty())
        assertEquals(
            "成功下载的作品都应有封面（这正是之前「无封面」bug 的反面）",
            ok,
            summaries.count { it.coverPath != null },
        )
        assertTrue("成员数不该全为 0", summaries.any { it.memberCount > 0 })

        // ── 4. 校验磁盘结构 ────────────────────────────────────
        val danbooruDir = File(root, "danbooru")
        assertTrue("应有 danbooru 目录", danbooruDir.isDirectory)

        val files = danbooruDir.walkTopDown()
            .filter { it.isFile && it.extension in MEDIA_EXTENSIONS }
            .toList()
        assertEquals("磁盘上文件数应等于成功下载数", ok, files.size)

        files.forEach { f ->
            val hash = f.nameWithoutExtension
            val bucket2 = f.parentFile!!.name
            val bucket1 = f.parentFile!!.parentFile!!.name
            assertEquals("第一级应为 sha256 前 2 位", hash.substring(0, 2), bucket1)
            assertEquals("第二级应为 sha256 次 2 位", hash.substring(2, 4), bucket2)

            val sidecar = File(f.parentFile, "$hash.json")
            assertTrue("每张图都应有 sidecar：${f.name}", sidecar.isFile)
        }
    }
}
