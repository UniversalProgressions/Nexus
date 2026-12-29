package io.github.universalprogressions.nexus.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.sqlite.NexusDb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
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
                QueryResult.Value(cursor.getLong(0) ?: 0L)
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
    fun `work table defaults to flat layout`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)

        // 只插必需列，让 layout 走默认值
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
            "SELECT layout FROM work",
            { cursor ->
                cursor.next()
                assertEquals("flat", cursor.getString(0))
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

    @Test
    fun `work source tags migrate to independent rows with optional mapping`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        driver.execute(
            null,
            """
            CREATE TABLE tag(
                id BLOB NOT NULL PRIMARY KEY,
                name TEXT NOT NULL
            )
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            """
            CREATE TABLE work_source(
                id BLOB NOT NULL PRIMARY KEY
            )
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            """
            CREATE TABLE work_source_tag(
                work_source_id BLOB NOT NULL REFERENCES work_source(id) ON DELETE CASCADE,
                tag_id BLOB NOT NULL REFERENCES tag(id) ON DELETE CASCADE,
                raw_name TEXT NOT NULL,
                raw_category TEXT,
                PRIMARY KEY (work_source_id, tag_id)
            )
            """.trimIndent(),
            0,
        )

        val sourceId = "00112233445566778899aabbccddeeff"
        val tagId = "ffeeddccbbaa99887766554433221100"
        driver.execute(null, "INSERT INTO tag VALUES (X'$tagId', 'fox_ears')", 0)
        driver.execute(null, "INSERT INTO work_source VALUES (X'$sourceId')", 0)
        driver.execute(
            null,
            """
            INSERT INTO work_source_tag(work_source_id, tag_id, raw_name, raw_category)
            VALUES (X'$sourceId', X'$tagId', '狐耳', 'tag')
            """.trimIndent(),
            0,
        )

        NexusDb.Schema.migrate(driver, 5, 6).value

        driver.executeQuery(
            null,
            """
            SELECT id, raw_name, raw_category, translated_name, source_tag_id, mapped_tag_id
            FROM work_source_tag
            """.trimIndent(),
            { cursor ->
                assertTrue(cursor.next().value)
                assertNotNull(cursor.getBytes(0))
                assertEquals("狐耳", cursor.getString(1))
                assertEquals("tag", cursor.getString(2))
                assertNull(cursor.getString(3))
                assertNull(cursor.getString(4))
                assertEquals(tagId, cursor.getBytes(5)?.joinToString("") { "%02x".format(it) })
                QueryResult.Unit
            },
            0,
        )

        // 同一来源内 raw_name 唯一，但未映射标签可以合法存在。
        driver.execute(
            null,
            """
            INSERT INTO work_source_tag(
                id, work_source_id, raw_name, mapped_tag_id
            ) VALUES (randomblob(16), X'$sourceId', '未映射标签', NULL)
            """.trimIndent(),
            0,
        )
        driver.execute(null, "DELETE FROM tag WHERE id = X'$tagId'", 0)
        driver.executeQuery(
            null,
            "SELECT mapped_tag_id FROM work_source_tag WHERE raw_name = '狐耳'",
            { cursor ->
                assertTrue(cursor.next().value)
                assertNull(cursor.getBytes(0))
                QueryResult.Unit
            },
            0,
        )
    }

    @Test
    fun `v7 data migrates to the clean schema without cascading deletes`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        createV7LegacySchema(driver)

        val workId = "00000000000000000000000000000101"
        val childWorkId = "00000000000000000000000000000102"
        val assetId = "00000000000000000000000000000201"
        val locationId = "00000000000000000000000000000301"
        val sourceId = "00000000000000000000000000000401"
        val sourceTagId = "00000000000000000000000000000501"
        val tagId = "00000000000000000000000000000601"
        val collectionId = "00000000000000000000000000000701"

        fun exec(sql: String) = driver.execute(null, sql.trimIndent(), 0)
        exec("INSERT INTO tag(id, name, category, post_count, is_deprecated, danbooru_tag_id) VALUES (X'$tagId', 'fox_ears', 'general', 0, 0, 42)")
        exec("INSERT INTO work VALUES (X'$workId', 'parent', 'sequence', 1, 'danbooru', '101', 'managed', 'folder', '/a', '/a/.nexus.json')")
        exec("INSERT INTO work VALUES (X'$childWorkId', 'child', 'standalone', 2, NULL, NULL, 'original', 'flat', NULL, NULL)")
        exec("INSERT INTO asset VALUES (X'$assetId', X'${"11".repeat(32)}', 3, 99, 123, 'image', 'abc123', 'danbooru')")
        exec("INSERT INTO asset_location VALUES (X'$locationId', X'$assetId', 'dev', '/a/1.jpg', 'root', 'managed', 1, 0, 123, 5, 7)")
        exec("INSERT INTO work_asset VALUES (X'$workId', X'$assetId', 'page', 0)")
        exec("INSERT INTO work_edge VALUES (X'$workId', X'$childWorkId', 0)")
        exec("INSERT INTO work_source VALUES (X'$sourceId', X'$workId', 'danbooru', 'post', '101', 'https://danbooru/posts/101', '{\"payload_schema\":\"danbooru.post.v1\"}', 4, 1)")
        exec("INSERT INTO work_source_tag VALUES (X'$sourceTagId', X'$sourceId', 'fox_ears', 'general', NULL, NULL, X'$tagId')")
        exec("INSERT INTO work_artist VALUES (X'$workId', 148975, 'danbooru_tag', 1, 1)")
        exec("INSERT INTO tagging_origin VALUES ('work', X'$workId', X'$tagId', 'import', X'$sourceId')")
        exec("INSERT INTO external_ref VALUES ('danbooru', '101', 0, X'$assetId', 'https://danbooru/posts/101', NULL, 1)")
        exec("INSERT INTO collection VALUES (X'$collectionId', 'test', X'$assetId', 1)")
        exec("INSERT INTO collection_member VALUES (X'$collectionId', 'work', X'$workId', 1)")

        NexusDb.Schema.migrate(driver, 7, 8).value

        fun tableNames(): List<String> = driver.executeQuery(
            null,
            "SELECT name FROM sqlite_master WHERE type = 'table'",
            { cursor ->
                val names = mutableListOf<String>()
                while (cursor.next().value) names += cursor.getString(0).orEmpty()
                QueryResult.Value(names)
            },
            0,
        ).value
        val tables = tableNames()
        for (legacy in listOf("external_ref", "collection", "collection_member")) {
            assertTrue("$legacy should be removed", legacy !in tables)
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
        assertTrue("source_site" !in columns("work"))
        assertTrue("source_post" !in columns("work"))
        assertTrue("ownership" !in columns("work"))
        assertTrue("forgotten_at" !in columns("asset"))
        assertTrue("device_id" !in columns("asset_location"))
        assertTrue("root_id" !in columns("asset_location"))
        assertTrue("size" !in columns("asset_location"))

        fun count(table: String): Long = driver.executeQuery(
            null,
            "SELECT COUNT(*) FROM $table",
            { cursor ->
                cursor.next()
                QueryResult.Value(cursor.getLong(0) ?: 0L)
            },
            0,
        ).value
        assertEquals(2L, count("work"))
        assertEquals(1L, count("asset"))
        assertEquals(1L, count("asset_location"))
        assertEquals(1L, count("work_asset"))
        assertEquals(1L, count("work_edge"))
        assertEquals(1L, count("work_source"))
        assertEquals(1L, count("work_source_tag"))
        assertEquals(1L, count("work_artist"))
        assertEquals(1L, count("tagging_origin"))

        driver.executeQuery(
            null,
            "SELECT title, layout, folder_path FROM work WHERE id = X'$workId'",
            { cursor ->
                assertTrue(cursor.next().value)
                assertEquals("parent", cursor.getString(0))
                assertEquals("folder", cursor.getString(1))
                assertEquals("/a", cursor.getString(2))
                QueryResult.Unit
            },
            0,
        )
        driver.executeQuery(
            null,
            "SELECT md5, file_source_site FROM asset WHERE id = X'$assetId'",
            { cursor ->
                assertTrue(cursor.next().value)
                assertEquals("abc123", cursor.getString(0))
                assertEquals("danbooru", cursor.getString(1))
                QueryResult.Unit
            },
            0,
        )
        driver.executeQuery(
            null,
            "SELECT path, mtime_sec, last_seen_run, is_primary FROM asset_location WHERE id = X'$locationId'",
            { cursor ->
                assertTrue(cursor.next().value)
                assertEquals("/a/1.jpg", cursor.getString(0))
                assertEquals(5L, cursor.getLong(1))
                assertEquals(7L, cursor.getLong(2))
                assertEquals(1L, cursor.getLong(3))
                QueryResult.Unit
            },
            0,
        )
    }

    /**
     * 7.sqm 之前的表结构最小子集。测试只关心 7.sqm 会读取/删除的表；
     * 不参与重建的 tag_alias/tagging 等不在这里补，迁移本身不会访问它们。
     */
    private fun createV7LegacySchema(driver: JdbcSqliteDriver) {
        fun exec(sql: String) = driver.execute(null, sql.trimIndent(), 0)
        exec(
            """
            CREATE TABLE tag (
                id BLOB NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                category TEXT NOT NULL DEFAULT 'general',
                post_count INTEGER NOT NULL DEFAULT 0,
                is_deprecated INTEGER NOT NULL DEFAULT 0,
                danbooru_tag_id INTEGER
            ) WITHOUT ROWID
            """,
        )
        exec(
            """
            CREATE TABLE work (
                id BLOB NOT NULL PRIMARY KEY,
                title TEXT NOT NULL,
                work_kind TEXT NOT NULL DEFAULT 'standalone',
                created_at INTEGER NOT NULL,
                source_site TEXT,
                source_post TEXT,
                ownership TEXT NOT NULL DEFAULT 'original',
                layout TEXT NOT NULL DEFAULT 'flat',
                folder_path TEXT,
                sidecar_path TEXT
            ) WITHOUT ROWID
            """,
        )
        exec(
            """
            CREATE TABLE asset (
                id BLOB NOT NULL PRIMARY KEY,
                content_hash BLOB NOT NULL,
                indexed_at INTEGER NOT NULL,
                forgotten_at INTEGER,
                byte_size INTEGER NOT NULL DEFAULT 0,
                media_kind TEXT NOT NULL DEFAULT 'image',
                md5 TEXT,
                file_source_site TEXT NOT NULL DEFAULT 'unknown'
            ) WITHOUT ROWID
            """,
        )
        exec(
            """
            CREATE TABLE asset_location (
                id BLOB NOT NULL PRIMARY KEY,
                asset_id BLOB NOT NULL REFERENCES asset(id) ON DELETE CASCADE,
                device_id TEXT NOT NULL,
                path TEXT NOT NULL,
                root_id TEXT NOT NULL,
                kind TEXT NOT NULL DEFAULT 'original',
                is_primary INTEGER NOT NULL DEFAULT 0,
                is_missing INTEGER NOT NULL DEFAULT 0,
                size INTEGER NOT NULL,
                mtime_sec INTEGER NOT NULL,
                last_seen_run INTEGER NOT NULL DEFAULT 0
            ) WITHOUT ROWID
            """,
        )
        exec(
            """
            CREATE TABLE work_asset (
                work_id BLOB NOT NULL REFERENCES work(id) ON DELETE CASCADE,
                asset_id BLOB NOT NULL REFERENCES asset(id) ON DELETE CASCADE,
                role TEXT NOT NULL DEFAULT 'page',
                position INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (work_id, asset_id, role)
            ) WITHOUT ROWID
            """,
        )
        exec(
            """
            CREATE TABLE work_edge (
                parent_id BLOB NOT NULL REFERENCES work(id) ON DELETE CASCADE,
                child_id BLOB NOT NULL REFERENCES work(id) ON DELETE CASCADE,
                position_hint INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (parent_id, child_id)
            ) WITHOUT ROWID
            """,
        )
        exec(
            """
            CREATE TABLE work_source (
                id BLOB NOT NULL PRIMARY KEY,
                work_id BLOB NOT NULL REFERENCES work(id) ON DELETE CASCADE,
                site TEXT NOT NULL,
                source_kind TEXT NOT NULL,
                source_id TEXT NOT NULL,
                url TEXT,
                metadata_json TEXT,
                fetched_at INTEGER,
                created_at INTEGER NOT NULL
            ) WITHOUT ROWID
            """,
        )
        exec(
            """
            CREATE TABLE work_source_tag (
                id BLOB NOT NULL PRIMARY KEY,
                work_source_id BLOB NOT NULL REFERENCES work_source(id) ON DELETE CASCADE,
                raw_name TEXT NOT NULL,
                raw_category TEXT,
                translated_name TEXT,
                source_tag_id TEXT,
                mapped_tag_id BLOB REFERENCES tag(id) ON DELETE SET NULL,
                UNIQUE (work_source_id, raw_name)
            ) WITHOUT ROWID
            """,
        )
        exec(
            """
            CREATE TABLE work_artist (
                work_id BLOB NOT NULL REFERENCES work(id) ON DELETE CASCADE,
                artist_id INTEGER NOT NULL,
                origin TEXT NOT NULL,
                confirmed INTEGER NOT NULL DEFAULT 1,
                created_at INTEGER NOT NULL,
                PRIMARY KEY (work_id, artist_id)
            ) WITHOUT ROWID
            """,
        )
        exec(
            """
            CREATE TABLE tagging_origin (
                target_kind TEXT NOT NULL,
                target_id BLOB NOT NULL,
                tag_id BLOB NOT NULL REFERENCES tag(id) ON DELETE CASCADE,
                source TEXT NOT NULL,
                work_source_id BLOB NOT NULL REFERENCES work_source(id) ON DELETE CASCADE,
                PRIMARY KEY (target_kind, target_id, tag_id, source, work_source_id)
            ) WITHOUT ROWID
            """,
        )
        exec(
            """
            CREATE TABLE external_ref (
                site TEXT NOT NULL,
                post TEXT NOT NULL,
                page INTEGER NOT NULL DEFAULT 0,
                asset_id BLOB NOT NULL REFERENCES asset(id) ON DELETE CASCADE,
                url TEXT NOT NULL,
                payload TEXT,
                created_at INTEGER NOT NULL,
                PRIMARY KEY (site, post, page)
            ) WITHOUT ROWID
            """,
        )
        exec(
            """
            CREATE TABLE collection (
                id BLOB NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                cover_asset_id BLOB REFERENCES asset(id) ON DELETE SET NULL,
                created_at INTEGER NOT NULL
            ) WITHOUT ROWID
            """,
        )
        exec(
            """
            CREATE TABLE collection_member (
                collection_id BLOB NOT NULL REFERENCES collection(id) ON DELETE CASCADE,
                member_kind TEXT NOT NULL,
                member_id BLOB NOT NULL,
                added_at INTEGER NOT NULL,
                PRIMARY KEY (collection_id, member_kind, member_id)
            ) WITHOUT ROWID
            """,
        )
    }
}
