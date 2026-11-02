package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.gallerydl.DanbooruTree
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Properties

/**
 * 把 Danbooru 树写进 DB —— `docs/spec/gallerydl.md` §13。
 *
 * 要钉住的：
 *
 * 1. **一张图 = 一个 work**；
 * 2. **父子关系写成 `work_edge`**；
 * 3. **孪生从父子关系推导**（不单独存储）；
 * 4. **重复导入幂等**（不新建 work）。
 */
class DanbooruTreeImporterTest {

    private lateinit var database: NexusDatabase
    private lateinit var importer: DanbooruTreeImporter

    @Before
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = NexusDatabase(driver)
        importer = DanbooruTreeImporter(database, clock = { 1000L })
    }

    @Test
    fun `each node becomes one work`() = runTest {
        val result = importer.import(tree())

        assertEquals(4, result.totalNodes)
        assertEquals(4, result.created)
        assertEquals(0, result.reused)
        assertEquals(4, database.works.count())
    }

    @Test
    fun `works are addressable by source`() = runTest {
        importer.import(tree())

        listOf(1L, 2L, 3L, 4L).forEach { postId ->
            val work = database.works.findBySource("danbooru", postId.toString())
            assertNotNull("post $postId 应该有对应的 work", work)
            assertEquals("post id 应该存进 source_post", postId.toString(), work!!.source?.post)
        }
    }

    @Test
    fun `parent child edges are written`() = runTest {
        importer.import(tree())

        val w1 = workIdOf(1L)
        val w2 = workIdOf(2L)
        val w3 = workIdOf(3L)
        val w4 = workIdOf(4L)

        assertEquals(listOf(w2), database.works.childrenOf(w1))
        assertEquals(listOf(w1), database.works.parentsOf(w2))
        assertEquals(setOf(w3, w4), database.works.childrenOf(w2).toSet())
    }

    @Test
    fun `siblings are derived from shared parent`() = runTest {
        importer.import(tree())

        val w3 = workIdOf(3L)
        val w4 = workIdOf(4L)
        val w2 = workIdOf(2L)

        assertEquals(listOf(w4), database.works.siblingsOf(w3))
        assertEquals(listOf(w3), database.works.siblingsOf(w4))
        // 2 只有一个父，没有兄弟
        assertTrue(database.works.siblingsOf(w2).isEmpty())
        // 根没有父，也就没有兄弟
        assertTrue(database.works.siblingsOf(workIdOf(1L)).isEmpty())
    }

    @Test
    fun `reimport is idempotent`() = runTest {
        importer.import(tree())
        val countAfterFirst = database.works.count()

        val second = importer.import(tree())

        assertEquals("重导不该新建 work", countAfterFirst, database.works.count())
        assertEquals(0, second.created)
        assertEquals(4, second.reused)
        assertTrue(second.isFirstImport.not())
    }

    @Test
    fun `edge count matches parent links`() = runTest {
        val result = importer.import(tree())
        // 1→2, 2→3, 2→4
        assertEquals(3, result.edges)
    }

    @Test
    fun `title prefers copyright and artist`() = runTest {
        importer.import(tree())
        val work = database.works.findBySource("danbooru", "1")!!
        assertEquals("some_copyright · some_artist", work.title)
    }

    // ------------------------------------------------------------ helpers

    private suspend fun workIdOf(postId: Long) =
        database.works.findBySource("danbooru", postId.toString())!!.id

    /**
     * 树：
     * ```
     * 1
     * └─ 2
     *    ├─ 3
     *    └─ 4
     * ```
     */
    private fun tree(): DanbooruTree {
        val nodes = listOf(
            post(1, parentId = null),
            post(2, parentId = 1),
            post(3, parentId = 2),
            post(4, parentId = 2),
        )
        return DanbooruTree(rootId = 1L, nodes = nodes)
    }

    private fun post(id: Long, parentId: Long?) = DanbooruPostDto(
        id = id,
        parentId = parentId,
        fileUrl = "/data/original/aa/bb/abc$id.jpg",
        fileExt = "jpg",
        fileSize = 1234,
        tagStringArtist = "some_artist",
        tagStringCopyright = "some_copyright",
        tagStringGeneral = "1girl solo",
    )
}
