package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.model.IdFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.StringReader

class TagVocabularyImporterTest {

    private fun importer(db: NexusDatabase) = TagVocabularyImporter(db)

    private fun csv(text: String) = StringReader(text).buffered()

    // ---------------------------------------------------------------- 基本导入

    @Test
    fun `imports tags and aliases`() {
        val db = newTestDatabase()

        val result = importer(db).import(
            csv(
                """
                1girl,0,8570570,"sole_female,1girls"
                highres,5,8353990,"high_resolution,high_res,hires"
                """.trimIndent(),
            ),
            version = "2026-10-22",
        )

        assertEquals(2, result.total)
        assertEquals(2L, result.inserted)
        assertEquals(5, result.aliases)
        assertEquals(2L, db.tags.count())
        assertEquals(5L, db.tags.countAliases())
    }

    @Test
    fun `tag id is deterministic from the name`() {
        val db = newTestDatabase()

        importer(db).import(csv("1girl,0,100,"), version = "v1")

        val tag = db.tags.findByName("1girl")
        assertNotNull(tag)
        assertEquals(IdFactory.forTagName("1girl"), tag!!.id)
    }

    @Test
    fun `category and post count are stored`() {
        val db = newTestDatabase()

        importer(db).import(csv("highres,5,8353990,"), version = "v1")

        val tag = db.tags.findByName("highres")!!
        assertEquals(TagCategory.Meta, tag.category)
        assertEquals(8_353_990L, tag.postCount)
    }

    // ---------------------------------------------------------------- 幂等

    @Test
    fun `reimporting the same version does not duplicate rows`() {
        val db = newTestDatabase()
        val text = "1girl,0,100,a\nsolo,0,200,b"

        importer(db).import(csv(text), version = "v1")
        val second = importer(db).import(csv(text), version = "v1")

        assertEquals(0L, second.inserted)
        assertEquals(2L, second.updated)
        assertEquals(2L, db.tags.count())
    }

    @Test
    fun `reimport updates stats without changing the id`() {
        val db = newTestDatabase()

        importer(db).import(csv("1girl,0,100,"), version = "v1")
        val firstId = db.tags.findByName("1girl")!!.id

        importer(db).import(csv("1girl,0,999,"), version = "v2")

        val after = db.tags.findByName("1girl")!!
        assertEquals(firstId, after.id)
        assertEquals(999L, after.postCount)
    }

    @Test
    fun `needsImport reflects the stored version`() {
        val db = newTestDatabase()
        val imp = importer(db)

        assertTrue(imp.needsImport("v1"))

        imp.import(csv("1girl,0,100,"), version = "v1")

        assertEquals(false, imp.needsImport("v1"))
        assertTrue(imp.needsImport("v2"))
    }

    // ---------------------------------------------------------------- 解析容错

    @Test
    fun `malformed rows are skipped but counted`() {
        val db = newTestDatabase()

        val result = importer(db).import(
            csv("good,0,1,\nbroken\nalso_bad\nlast,1,2,"),
            version = "v1",
        )

        assertEquals(2, result.total)
        assertEquals(2, result.skippedRows)
        assertEquals(2L, db.tags.count())
    }

    @Test
    fun `quoted tag names survive the round trip`() {
        val db = newTestDatabase()
        val q = "\""

        importer(db).import(
            csv("${q}don't_say_${q}${q}lazy${q}${q}${q},3,1104,don't_say_lazy"),
            version = "v1",
        )

        val tag = db.tags.findByName("don't_say_${q}lazy$q")
        assertNotNull("quoted name must round trip through the DB", tag)
        assertEquals(TagCategory.Copyright, tag!!.category)
    }

    // ---------------------------------------------------------------- 解析

    @Test
    fun `resolve finds a tag by its current name`() {
        val db = newTestDatabase()
        importer(db).import(csv("1girl,0,100,\"one_girl\""), version = "v1")

        assertEquals("1girl", db.tags.resolve("1girl")?.name)
    }

    @Test
    fun `resolve finds a tag by its alias`() {
        val db = newTestDatabase()
        importer(db).import(csv("1girl,0,100,\"one_girl\""), version = "v1")

        assertEquals("1girl", db.tags.resolve("one_girl")?.name)
    }

    @Test
    fun `resolve returns null for unknown input`() {
        val db = newTestDatabase()
        importer(db).import(csv("1girl,0,100,"), version = "v1")

        // 不存在的标签要能被识别出来，而不是静默返回空结果
        assertEquals(null, db.tags.resolve("nonexistent_tag"))
    }

    @Test
    fun `prefix suggestion is ordered by post count`() {
        val db = newTestDatabase()
        importer(db).import(
            csv("blue_eyes,0,10,\nblue_sky,0,9999,\nblue,0,500,"),
            version = "v1",
        )

        val suggestions = db.tags.suggestByPrefix("blue")

        assertEquals(
            listOf("blue_sky", "blue", "blue_eyes"),
            suggestions.map { it.name },
        )
    }

    // ---------------------------------------------------------------- 与真实 CSV

    @Test
    fun `imports the shipped csv`() {
        val file = listOf(
            "app/src/main/assets/danbooru_tags.csv",
            "../app/src/main/assets/danbooru_tags.csv",
            "../../app/src/main/assets/danbooru_tags.csv",
        ).map(::File).firstOrNull { it.exists() } ?: return

        val db = newTestDatabase()

        val result = file.bufferedReader().use { importer(db).import(it, version = "2026-10-22") }

        assertEquals("every row imported", 126_884L, result.total)
        assertEquals("no row skipped", 0, result.skippedRows)
        assertEquals(126_884L, db.tags.count())
        assertTrue("aliases imported", db.tags.countAliases() > 10_000)

        // 抽查
        assertEquals(TagCategory.General, db.tags.findByName("1girl")?.category)
        assertEquals(8_570_570L, db.tags.findByName("1girl")?.postCount)
        assertEquals("1girl", db.tags.resolve("sole_female")?.name)

        // 性能回归：全量导入约 6.7 秒（JVM + 内存库）。
        // 上限放到 20 秒，只用于捕捉「从秒级裂变成分钟级」的回归，
        // 不是精确基准 —— 改算法后请自己对比报告里的实际值。
        assertTrue(
            "full import took ${result.elapsedMillis}ms, expected < 20000ms",
            result.elapsedMillis < 20_000,
        )
    }

    @Test
    fun `import reports version and elapsed time`() {
        val db = newTestDatabase()

        val result = importer(db).import(csv("1girl,0,100,"), version = "v1")

        assertEquals("v1", result.version)
        assertTrue("elapsed should be measured", result.elapsedMillis >= 0)
    }
}
