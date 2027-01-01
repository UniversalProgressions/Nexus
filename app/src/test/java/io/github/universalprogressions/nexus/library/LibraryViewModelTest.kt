package io.github.universalprogressions.nexus.library

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.LibraryScanner
import io.github.universalprogressions.nexus.importer.WorkDeleter
import io.github.universalprogressions.nexus.importer.WorkMemberDeleter
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkSource
import io.github.universalprogressions.nexus.sqlite.NexusDb
import io.github.universalprogressions.nexus.storage.FileStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Properties

/**
 * LibraryViewModel 的状态机：真实内存 SQLite + 真实 repository。
 *
 * 这里不重测 LibraryCards/ViewerNavigation 的纯规则，而是验证 ViewModel
 * 把它们接到 `reload` / `applySearch` / `setSort` / `deleteSelected` / `openWork`
 * 后，状态流对用户操作给出了正确结果。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `reload groups a danbooru tree into one series card`() = runBlocking {
        val env = env()
        val root = env.insertWork(postId = 100, title = "root")
        val child = env.insertWork(postId = 101, title = "child")
        env.db.works.addEdge(root, child)
        val vm = env.vm()

        val state = vm.awaitLoaded()

        assertEquals(1, state.cards.size)
        assertTrue(state.cards.single().isSeries)
        assertEquals(listOf(root, child), state.cards.single().members.map { it.id })
    }

    @Test
    fun `pool-backed projection work is hidden from Work library`() = runBlocking {
        val env = env()
        env.insertWork(postId = 1, title = "single work")
        val projected = env.insertWork(postId = 2, title = "pool projection")
        env.db.pools.insert(
            Pool(
                id = projected,
                title = "pool",
                kind = PoolKind.Gallery,
                authority = PoolAuthority.Source,
                createdAt = 1L,
            ),
        )

        val state = env.vm().awaitLoaded()

        assertEquals(listOf("single work"), state.cards.map { it.root.title })
        assertEquals(1, state.allWorks.size)
    }

    @Test
    fun `applySearch title filters cards and trims the query`() = runBlocking {
        val env = env()
        env.insertWork(postId = 1, title = "alpha book")
        env.insertWork(postId = 2, title = "beta book")
        val vm = env.vm()
        vm.awaitLoaded()

        vm.applySearch("  alpha  ", emptyList())

        val state = vm.state.value
        assertEquals("alpha", state.query)
        assertEquals(listOf("alpha book"), state.cards.map { it.root.title })
    }

    @Test
    fun `prepareRoute shows preparing immediately then exposes filtered cards`() = runBlocking {
        val env = env()
        val alpha = env.insertWork(postId = 1, title = "alpha book")
        env.insertWork(postId = 2, title = "beta book")
        val tag = env.tag("t")
        env.tagWork(alpha, tag)
        val vm = env.vm()
        vm.awaitLoaded()

        vm.prepareRoute(listOf("t"), setOf("danbooru"))

        assertTrue("进入过滤库路由后应立即进入 preparing", vm.state.value.preparing)
        val state = withTimeout(5_000) { vm.state.first { !it.preparing } }
        assertEquals(listOf("t"), state.tagFilters)
        assertEquals(setOf("danbooru"), state.sourceFilters)
        assertEquals(listOf("alpha book"), state.cards.map { it.root.title })

        // 已准备好的同一过滤页再次进入（例如从查看器返回）不重播加载动画。
        vm.prepareRoute(listOf("t"), setOf("danbooru"))
        assertTrue("same route filters must not re-enter preparing", !vm.state.value.preparing)
        assertEquals(listOf("alpha book"), vm.state.value.cards.map { it.root.title })
    }

    @Test
    fun `source filters are OR within sources and AND with tags and title`() = runBlocking {
        val env = env()
        val danbooru = env.insertWork(
            postId = 1,
            title = "shared",
            source = WorkSource(site = "danbooru", post = "1"),
        )
        val nhentai = env.insertWork(
            postId = 2,
            title = "shared",
            source = WorkSource(site = "nhentai", post = "2"),
        )
        val pixiv = env.insertWork(
            postId = 3,
            title = "shared",
            source = WorkSource(site = "pixiv", post = "3"),
        )
        val futureSource = env.insertWork(
            postId = 4,
            title = "shared",
            source = WorkSource(site = "future_site", post = "x"),
        )
        val manual = env.insertWork(postId = 5, title = "shared", source = null)
        val tag = env.tag("t")
        env.tagWork(danbooru, tag)
        env.tagWork(nhentai, tag)
        env.tagWork(manual, tag)
        val vm = env.vm()
        vm.awaitLoaded()

        val options = vm.state.value.sourceOptions
        assertEquals(
            listOf("danbooru", "nhentai", "pixiv", "future_site", MANUAL_SOURCE_FILTER),
            options.map { it.key },
        )
        assertEquals(
            listOf("Danbooru", "nhentai", "Pixiv", "future_site", "手动 / 无来源"),
            options.map { it.label },
        )
        assertEquals(listOf(1, 1, 1, 1, 1), options.map { it.workCount })
        assertEquals(
            setOf(danbooru, nhentai, pixiv, futureSource, manual),
            vm.state.value.cards.map { it.key }.toSet(),
        )

        vm.applySearch("", emptyList(), setOf("danbooru", "nhentai"))
        assertEquals(setOf(danbooru, nhentai), vm.state.value.cards.map { it.key }.toSet())

        vm.applySearch("", listOf("t"), setOf("danbooru", "nhentai"))
        assertEquals(setOf(danbooru, nhentai), vm.state.value.cards.map { it.key }.toSet())

        vm.setSourceFilters(setOf(MANUAL_SOURCE_FILTER))
        assertEquals(setOf(manual), vm.state.value.cards.map { it.key }.toSet())
        assertEquals(setOf("t"), vm.state.value.tagFilters.toSet())

        vm.applySearch("", listOf("t"), setOf("pixiv"))
        assertTrue(vm.state.value.cards.isEmpty())

        vm.applySearch("shared", emptyList(), setOf("future_site"))
        assertEquals(setOf(futureSource), vm.state.value.cards.map { it.key }.toSet())
    }

    @Test
    fun `four tag AND keeps the matching member of a series visible`() = runBlocking {
        val env = env()
        val root = env.insertWork(postId = 10, title = "root")
        val child = env.insertWork(postId = 11, title = "child")
        val other = env.insertWork(postId = 12, title = "other")
        env.db.works.addEdge(root, child)

        val tags = listOf("t1", "t2", "t3", "t4").map { env.tag(it) }
        tags.forEach { env.tagWork(root, it) }
        tags.take(3).forEach { env.tagWork(child, it) }
        tags.filterIndexed { index, _ -> index != 2 }.forEach { env.tagWork(other, it) }

        val vm = env.vm()
        vm.awaitLoaded()
        vm.applySearch("", listOf("t1", "t2", "t3", "t4"))

        val state = vm.state.value
        assertEquals(listOf(root), state.cards.map { it.key })
        assertEquals(setOf(root), state.cards.single().matchedWorkIds)
        assertEquals(listOf("t1", "t2", "t3", "t4"), state.tagFilters)
    }

    @Test
    fun `sort by danbooru root post id orders series cards by their root`() = runBlocking {
        val env = env()
        val olderSeries = env.insertWork(postId = 100, title = "series 100")
        val newerChild = env.insertWork(postId = 500, title = "child 500")
        env.db.works.addEdge(olderSeries, newerChild)
        env.insertWork(postId = 200, title = "single 200")
        val vm = env.vm()
        vm.awaitLoaded()

        vm.setSort(LibrarySort.POST_ID_NEWEST)

        val state = vm.state.value
        assertEquals(LibrarySort.POST_ID_NEWEST, state.sort)
        // 系列按根 post 100 排序，不能拿 child 的 500 排到 single 200 前面。
        assertEquals(
            listOf(200L, 100L),
            state.cards.map { it.postId },
        )
    }

    @Test
    fun `deleting a selected series card previews every member work`() = runBlocking {
        val env = env()
        val root = env.insertWork(postId = 10, title = "root")
        val child = env.insertWork(postId = 11, title = "child")
        env.insertWork(postId = 12, title = "other")
        env.db.works.addEdge(root, child)
        val vm = env.vm()
        vm.awaitLoaded()

        vm.startSelecting(root)
        vm.deleteSelected()
        val pending = withTimeout(5_000) {
            vm.state.first { it.pendingBatchDelete != null }
        }

        assertEquals(setOf(root, child), pending.pendingBatchDelete!!.map { it.id }.toSet())
        // 取消确认：只清预演，不改数据库。
        vm.cancelBatchDelete()
        assertNull(vm.state.value.pendingBatchDelete)
        assertNotNull(env.db.works.findById(root))
        assertNotNull(env.db.works.findById(child))
    }

    @Test
    fun `confirming a series deletion removes every expanded member work`() = runBlocking {
        val env = env()
        val root = env.insertWork(postId = 10, title = "root")
        val child = env.insertWork(postId = 11, title = "child")
        env.db.works.addEdge(root, child)
        val vm = env.vm()
        vm.awaitLoaded()

        vm.startSelecting(root)
        vm.deleteSelected()
        withTimeout(5_000) { vm.state.first { it.pendingBatchDelete != null } }
        vm.confirmBatchDelete()
        val state = withTimeout(5_000) {
            vm.state.first { it.deleteReport != null && !it.deleting }
        }

        assertEquals(2, state.deleteReport!!.deleted)
        assertNull(env.db.works.findById(root))
        assertNull(env.db.works.findById(child))
    }

    @Test
    fun `openWork loads the viewer tree sequence for a series`() = runBlocking {
        val env = env()
        val root = env.insertWork(postId = 10, title = "root")
        val a = env.insertWork(postId = 11, title = "a")
        val b = env.insertWork(postId = 12, title = "b")
        env.db.works.addEdge(root, a)
        env.db.works.addEdge(root, b)
        val vm = env.vm()
        vm.awaitLoaded()

        vm.openWork(root)
        val sequence = withTimeout(5_000) {
            vm.viewerSequence.first { it != null && root in it }
        }

        assertEquals(listOf(root, a, b), sequence)
    }

    // ------------------------------------------------------------------ helpers

    private suspend fun LibraryViewModel.awaitLoaded(): LibraryUiState =
        withTimeout(5_000) { state.first { !it.loading } }

    private class Env(val db: NexusDatabase) {
        fun vm(): LibraryViewModel {
            val scanner = LibraryScanner(
                database = db,
                storage = FileStorage(),
                hasher = Sha256Hasher(),
                deviceId = "test-device",
                rootId = "test-root",
            )
            return LibraryViewModel(
                database = db,
                refresher = WorkRefresher(db, scanner, "test-device", "test-root"),
                deleter = WorkDeleter(db),
                memberDeleter = WorkMemberDeleter(db),
            )
        }

        fun insertWork(
            postId: Long,
            title: String,
            source: WorkSource? = WorkSource(site = "danbooru", post = postId.toString()),
        ): Id {
            val id = IdFactory.random()
            db.works.insert(
                Work(
                    id = id,
                    title = title,
                    createdAt = 0L,
                    source = source,
                ),
            )
            return id
        }

        fun tag(name: String): Id {
            val id = IdFactory.forTagName(name)
            db.db.tagQueries.insertTagIfAbsent(id.toByteArray(), name, "general", 0, 0)
            return id
        }

        fun tagWork(workId: Id, tagId: Id) {
            db.taggings.upsert(
                Tagging(
                    targetKind = TagTargetKind.Work,
                    targetId = workId,
                    tagId = tagId,
                    source = TagSource.Import,
                    review = TagReview.Accepted,
                    createdAt = 0L,
                ),
            )
        }
    }

    private fun env(): Env {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return Env(NexusDatabase(driver))
    }
}
