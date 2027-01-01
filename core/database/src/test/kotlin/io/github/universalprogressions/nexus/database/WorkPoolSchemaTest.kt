package io.github.universalprogressions.nexus.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v10 增量 schema：新增 Pool/用户层表，同时不破坏现有 Work/Asset。
 */
class WorkPoolSchemaTest {

    private val assetId = "01010101010101010101010101010101"
    private val workId = "02020202020202020202020202020202"
    private val workId2 = "03030303030303030303030303030303"
    private val poolId = "04040404040404040404040404040404"
    private val poolSourceId = "05050505050505050505050505050505"
    private val poolSourceTagId = "06060606060606060606060606060606"

    @Test
    fun `v10 adds Pool and user layer tables with expected constraints`() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        try {
            driver.execute(null, "PRAGMA foreign_keys = ON", 0)
            driver.execute(
                null,
                """
                INSERT INTO asset(id, content_hash, indexed_at, byte_size, media_kind, file_source_site)
                VALUES (X'$assetId', X'$assetId', 1, 10, 'image', 'local')
                """.trimIndent(),
                0,
            )
            driver.execute(
                null,
                "INSERT INTO work(id, title, work_kind, created_at) VALUES (X'$workId', 'w', 'standalone', 1)",
                0,
            )
            driver.execute(
                null,
                "INSERT INTO work(id, title, work_kind, created_at) VALUES (X'$workId2', 'w2', 'standalone', 1)",
                0,
            )
            driver.execute(
                null,
                """
                INSERT INTO pool(id, title, kind, authority, created_at)
                VALUES (X'$poolId', 'p', 'custom_collection', 'user', 1)
                """.trimIndent(),
                0,
            )
            driver.execute(
                null,
                "INSERT INTO pool_member(pool_id, position, asset_id) VALUES (X'$poolId', 0, X'$assetId')",
                0,
            )
            driver.execute(
                null,
                """
                INSERT INTO pool_source(id, pool_id, site, source_kind, source_id, created_at)
                VALUES (X'$poolSourceId', X'$poolId', 'pixiv', 'illust', '1', 1)
                """.trimIndent(),
                0,
            )
            driver.execute(
                null,
                """
                INSERT INTO pool_source_tag(id, pool_source_id, raw_name)
                VALUES (X'$poolSourceTagId', X'$poolSourceId', 'raw')
                """.trimIndent(),
                0,
            )
            driver.execute(
                null,
                "INSERT INTO pool_user(pool_id, note, display_title) VALUES (X'$poolId', 'note', 'title')",
                0,
            )
            driver.execute(
                null,
                "INSERT INTO pool_user_artist(pool_id, artist_id, created_at) VALUES (X'$poolId', 1, 1)",
                0,
            )
            driver.execute(
                null,
                "INSERT INTO work_user(work_id, note) VALUES (X'$workId', 'work note')",
                0,
            )
            driver.execute(
                null,
                """
                INSERT INTO work_user_edge(parent_id, child_id, position_hint, created_at)
                VALUES (X'$workId', X'$workId2', 0, 1)
                """.trimIndent(),
                0,
            )

            assertEquals(1L, count(driver, "pool"))
            assertEquals(1L, count(driver, "pool_member"))
            assertEquals(1L, count(driver, "pool_source"))
            assertEquals(1L, count(driver, "pool_source_tag"))
            assertEquals(1L, count(driver, "pool_user"))
            assertEquals(1L, count(driver, "pool_user_artist"))
            assertEquals(1L, count(driver, "work_user"))
            assertEquals(1L, count(driver, "work_user_edge"))

            // 一个 Pool 里同一个 Asset 只能出现一次。
            val duplicate = runCatching {
                driver.execute(
                    null,
                    "INSERT INTO pool_member(pool_id, position, asset_id) VALUES (X'$poolId', 1, X'$assetId')",
                    0,
                )
            }
            assertEquals(true, duplicate.isFailure)
        } finally {
            driver.close()
        }
    }

    private fun count(driver: JdbcSqliteDriver, table: String): Long =
        driver.executeQuery(
            null,
            "SELECT COUNT(*) FROM $table",
            { cursor ->
                cursor.next()
                QueryResult.Value(cursor.getLong(0) ?: 0L)
            },
            0,
        ).value
}
