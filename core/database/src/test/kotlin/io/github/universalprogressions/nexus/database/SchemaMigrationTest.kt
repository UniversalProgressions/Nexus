package io.github.universalprogressions.nexus.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.sqlite.NexusDb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Properties

/**
 * schema 迁移的集成测试。
 *
 * ## 为什么必须测
 *
 * `verifyMigrations = true` 只验证「迁移跑完后的结构与 `.sq` 的期望一致」，
 * 那是**纯结构**比对 —— 它不会告诉你数据有没有搬对。
 * 而 schema 迁移出错 = 用户的库报废。
 *
 * ## 这里测什么
 *
 * 1. 新建库的 `user_version` 等于 `NexusDb.Schema.version`；
 * 2. `work` 表同时有 `ownership` 与 `layout`，且默认值是最保守的那个；
 * 3. `sidecar_path` 能被查出来（生成的 row 类型包含它）。
 *
 * 真正的 v1→v2 数据搬迁要等有遗留库才写（见 schema-migration.md §6）。
 */
class SchemaMigrationTest {

    private fun freshDatabase(): NexusDatabase {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return NexusDatabase(driver)
    }

    @Test
    fun `fresh database gets current schema version`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)

        val version = driver.executeQuery(
            null,
            "PRAGMA user_version",
            { cursor ->
                cursor.next()
                QueryResult.Value(cursor.getLong(0))
            },
            0,
        ).value

        assertEquals(NexusDb.Schema.version, version)
        assertTrue(
            "schema 版本应 >= 3（1.sqm + 2.sqm），实际 ${NexusDb.Schema.version}",
            NexusDb.Schema.version >= 3L,
        )
    }

    @Test
    fun `asset table has md5 column`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)

        val columns = driver.executeQuery(
            null,
            "PRAGMA table_info(asset)",
            { cursor ->
                val names = mutableListOf<String>()
                while (cursor.next().value) {
                    names += cursor.getString(1).orEmpty()
                }
                QueryResult.Value(names)
            },
            0,
        ).value

        assertTrue("asset 应有 md5 列，实际：$columns", "md5" in columns)
    }

    @Test
    fun `work table defaults to original plus flat`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)

        // 只插必需列，让 ownership / layout 走默认值
        driver.execute(
            null,
            """
            INSERT INTO work(id, title, work_kind, created_at)
            VALUES (X'00112233445566778899aabbccddeeff', 't', 'sequence', 1)
            """.trimIndent(),
            0,
        )

        driver.executeQuery(
            null,
            "SELECT ownership, layout FROM work",
            { cursor ->
                cursor.next()
                // 默认「就地的平铺」＝最保守：即使判断错了也不会删用户文件
                assertEquals("original", cursor.getString(0))
                assertEquals("flat", cursor.getString(1))
                QueryResult.Unit
            },
            0,
        )
    }

    @Test
    fun `sidecar path is queryable from work summaries`() {
        val db = freshDatabase()

        // 空库能查出空列表，说明列与查询都存在
        assertTrue(db.works.summaries().isEmpty())

        db.db.workQueries.insertWork(
            id = ByteArray(16) { it.toByte() },
            title = "T",
            work_kind = "sequence",
            created_at = 1L,
            source_site = null,
            source_post = null,
            layout = "folder",
            folder_path = "/a/b",
            sidecar_path = "/a/b/.nexus.json",
        )

        val summary = db.works.summaries().single()
        assertEquals("T", summary.title)
        assertEquals("/a/b/.nexus.json", summary.sidecarPath)
    }

    @Test
    fun `phase one schema has artist, provenance and tag identity fields`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)

        val tables = driver.executeQuery(
            null,
            "SELECT name FROM sqlite_master WHERE type = 'table'",
            { cursor ->
                val names = mutableListOf<String>()
                while (cursor.next().value) names += cursor.getString(0).orEmpty()
                QueryResult.Value(names)
            },
            0,
        ).value

        for (table in listOf(
            "danbooru_artist",
            "danbooru_artist_url",
            "work_artist",
            "tagging_origin",
        )) {
            assertTrue("$table should exist", table in tables)
        }

        fun columns(table: String): List<String> = driver.executeQuery(
            null,
            "PRAGMA table_info($table)",
            { cursor ->
                val names = mutableListOf<String>()
                while (cursor.next().value) names += cursor.getString(1).orEmpty()
                QueryResult.Value(names)
            },
            0,
        ).value

        assertTrue("tag.danbooru_tag_id should exist", "danbooru_tag_id" in columns("tag"))
        assertTrue("tag_alias.status should exist", "status" in columns("tag_alias"))
        assertTrue("tag_alias.updated_at should exist", "updated_at" in columns("tag_alias"))
    }

    @Test
    fun `only active tag aliases resolve`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        val tagId = "00112233445566778899aabbccddeeff"

        driver.execute(
            null,
            """
            INSERT INTO tag(id, name, category, post_count, is_deprecated)
            VALUES (X'$tagId', 'current_tag', 'general', 0, 0)
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            """
            INSERT INTO tag_alias(alias, tag_id, status)
            VALUES ('active_old_name', X'$tagId', 'active')
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            """
            INSERT INTO tag_alias(alias, tag_id, status)
            VALUES ('retired_old_name', X'$tagId', 'retired')
            """.trimIndent(),
            0,
        )

        val db = NexusDatabase(driver)
        assertEquals("current_tag", db.tags.resolve("active_old_name")?.name)
        assertNull(db.tags.resolve("retired_old_name"))
    }
}
