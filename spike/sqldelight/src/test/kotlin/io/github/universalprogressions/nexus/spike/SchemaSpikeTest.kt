package io.github.universalprogressions.nexus.spike

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.spike.db.SpikeDb
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties

/**
 * SQLDelight spike：验证 ADR-AND-021 关心的 SQLite 特性在
 * **编译期与运行期**都能工作。
 *
 * 分两层：
 *  1. 编译期 —— `.sq` 能被 SQLDelight 生成器接受（`generateMainSpikeDbInterface` 通过）；
 *  2. 运行期 —— 生成的 schema 在真实 SQLite 上建得起来，且特性行为正确。
 *
 * 运行期用原始 JDBC 执行查询，避免绕进生成的 Queries API ——
 * spike 要验证的是 **DDL 与 SQL 语义**，不是 SQLDelight 的 API 手感。
 */
class SchemaSpikeTest {

    private lateinit var raw: Connection

    @Before
    fun setUp() {
        // 先用 SQLDelight 实际执行一遍生成的 schema ——
        // 这本身就是「DDL 能否被 SQLite 接受」的第一道验证。
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), SpikeDb.Schema).close()

        // 再用一个独立的原始连接做行为验证（避开 SQLDelight 的 driver 封装）。
        raw = DriverManager.getConnection("jdbc:sqlite::memory:")
        raw.createStatement().use { it.execute("PRAGMA foreign_keys = ON") }
        applySchema()
    }

    @After
    fun tearDown() {
        raw.close()
    }

    /** 用与 .sq 完全一致的 DDL 建表。若这里失败，说明 DDL 有问题。 */
    private fun applySchema() {
        raw.createStatement().use { st ->
            DDL.split(";")
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("--") }
                .forEach { st.execute(it) }
        }
    }

    private fun exec(sql: String, vararg args: Any?) {
        raw.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, arg -> st.setObject(i + 1, arg) }
            st.execute()
        }
    }

    private fun queryFirstColumn(sql: String, vararg args: Any?): List<Any?> {
        raw.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, arg -> st.setObject(i + 1, arg) }
            st.executeQuery().use { rs ->
                val out = mutableListOf<Any?>()
                while (rs.next()) out += rs.getObject(1)
                return out
            }
        }
    }

    // ---------------------------------------------------------------- 特性 1
    // WITHOUT ROWID

    @Test
    fun `schema creates without rowid tables`() {
        insertAsset(assetId(1), hashOf(1))

        assertEquals(1L, countOf("SELECT COUNT(*) FROM asset"))
    }

    @Test
    fun `without rowid tables reject duplicate primary keys`() {
        insertAsset(assetId(1), hashOf(1))

        val failed = runCatching { insertAsset(assetId(1), hashOf(2)) }.isFailure
        assertTrue("duplicate PK must be rejected", failed)
    }

    // ---------------------------------------------------------------- 特性 2
    // 部分唯一索引

    @Test
    fun `partial unique index enforces one primary location per asset`() {
        val aid = assetId(1)
        insertAsset(aid, hashOf(1))
        insertLocation(locationId(1), aid, "/a.png", primary = 1)

        val failed = runCatching {
            insertLocation(locationId(2), aid, "/b.png", primary = 1)
        }.isFailure

        assertTrue("second primary must be rejected by partial unique index", failed)
    }

    @Test
    fun `multiple non-primary locations are allowed`() {
        val aid = assetId(1)
        insertAsset(aid, hashOf(1))
        insertLocation(locationId(1), aid, "/a.png", primary = 1)
        insertLocation(locationId(2), aid, "/b.png", primary = 0)
        insertLocation(locationId(3), aid, "/c.png", primary = 0)

        assertEquals(
            3L,
            countOf("SELECT COUNT(*) FROM asset_location WHERE asset_id = ?", aid),
        )
    }

    // ---------------------------------------------------------------- 特性 3
    // 视图

    @Test
    fun `view exposes primary path and hides forgotten assets`() {
        val visible = assetId(1)
        val forgotten = assetId(2)
        insertAsset(visible, hashOf(1))
        insertAsset(forgotten, hashOf(2), forgotten = true)
        insertLocation(locationId(1), visible, "/visible.png", primary = 1)
        insertLocation(locationId(2), forgotten, "/gone.png", primary = 1)

        val paths = queryFirstColumn(
            "SELECT primary_path FROM asset_with_primary_path ORDER BY primary_path",
        )

        assertEquals(listOf("/visible.png"), paths)
    }

    // ---------------------------------------------------------------- 特性 4
    // 多态 tagging + HAVING COUNT(DISTINCT)

    @Test
    fun `multi tag AND returns only targets matching every tag`() {
        val both = assetId(1)
        val onlyOne = assetId(2)
        insertAsset(both, hashOf(1))
        insertAsset(onlyOne, hashOf(2))

        val a = tagId(10)
        val b = tagId(11)
        insertTag(a, "1girl")
        insertTag(b, "solo")

        insertTagging("asset", both, a)
        insertTagging("asset", both, b)
        insertTagging("asset", onlyOne, a)

        val hit = queryFirstColumn(
            """
            SELECT t.target_id
            FROM accepted_tagging AS t
            WHERE t.target_kind = 'asset' AND t.tag_id IN (?, ?)
            GROUP BY t.target_id
            HAVING COUNT(DISTINCT t.tag_id) = 2
            """.trimIndent(),
            a, b,
        )

        assertEquals(1, hit.size)
    }

    @Test
    fun `rejected taggings are invisible through the accepted view`() {
        val aid = assetId(1)
        insertAsset(aid, hashOf(1))
        val t = tagId(10)
        insertTag(t, "nsfw")
        insertTagging("asset", aid, t, review = "rejected")

        assertEquals(0L, countOf("SELECT COUNT(*) FROM accepted_tagging"))
    }

    // ---------------------------------------------------------------- 特性 5
    // NOT EXISTS exclude

    @Test
    fun `exclude removes assets carrying the blacklisted tag`() {
        val clean = assetId(1)
        val dirty = assetId(2)
        insertAsset(clean, hashOf(1))
        insertAsset(dirty, hashOf(2))
        insertLocation(locationId(1), clean, "/clean.png", primary = 1)
        insertLocation(locationId(2), dirty, "/dirty.png", primary = 1)

        val banned = tagId(20)
        insertTag(banned, "guro")
        insertTagging("asset", dirty, banned)

        val paths = queryFirstColumn(
            """
            SELECT v.primary_path
            FROM asset_with_primary_path AS v
            WHERE NOT EXISTS (
                SELECT 1 FROM accepted_tagging AS t
                WHERE t.target_kind = 'asset'
                  AND t.target_id = v.asset_id
                  AND t.tag_id = ?
            )
            ORDER BY v.primary_path
            """.trimIndent(),
            banned,
        )

        assertEquals(listOf("/clean.png"), paths)
    }

    // ---------------------------------------------------------------- 特性 7
    // 游标分页全序稳定

    @Test
    fun `cursor pagination yields a stable total order with identical timestamps`() {
        repeat(5) { i ->
            val id = assetId(i + 1)
            insertAsset(id, hashOf(i + 1), indexedAt = 1000L)
            insertLocation(locationId(i + 1), id, "/a$i.png", primary = 1)
        }

        val seen = mutableListOf<String>()
        var cursorAt = Long.MAX_VALUE
        var cursorId = ByteArray(16) { 0xFF.toByte() }

        repeat(5) {
            val page = raw.prepareStatement(
                """
                SELECT asset_id, indexed_at FROM asset_with_primary_path
                WHERE indexed_at < ? OR (indexed_at = ? AND asset_id < ?)
                ORDER BY indexed_at DESC, asset_id DESC
                LIMIT 2
                """.trimIndent(),
            ).use { st ->
                st.setLong(1, cursorAt)
                st.setLong(2, cursorAt)
                st.setBytes(3, cursorId)
                st.executeQuery().use { rs ->
                    val rows = mutableListOf<Pair<String, Pair<Long, ByteArray>>>()
                    while (rs.next()) {
                        rows += rs.getBytes(1).joinToString(",") { it.toString() } to
                            (rs.getLong(2) to rs.getBytes(1))
                    }
                    rows
                }
            }
            if (page.isEmpty()) return@repeat
            page.forEach { (key, rest) ->
                seen += key
                cursorAt = rest.first
                cursorId = rest.second
            }
        }

        assertEquals("no duplicates", seen.size, seen.toSet().size)
        assertEquals("should page through all 5", 5, seen.size)
    }

    // ---------------------------------------------------------------- 特性 3
    // 别名解析（UNION）

    @Test
    fun `tag resolves through alias after rename`() {
        val id = tagId(30)
        insertTag(id, "1girl")
        exec("INSERT INTO tag_alias(alias, tag_id) VALUES ('one_girl', ?)", id)

        val byName = queryFirstColumn(
            "SELECT name FROM tag WHERE name = ? UNION " +
                "SELECT t.name FROM tag_alias a JOIN tag t ON t.id = a.tag_id WHERE a.alias = ?",
            "1girl", "1girl",
        )
        val byAlias = queryFirstColumn(
            "SELECT name FROM tag WHERE name = ? UNION " +
                "SELECT t.name FROM tag_alias a JOIN tag t ON t.id = a.tag_id WHERE a.alias = ?",
            "one_girl", "one_girl",
        )

        assertEquals(listOf("1girl"), byName)
        assertEquals(listOf("1girl"), byAlias)
    }

    // ---------------------------------------------------------------- helpers

    private companion object {
        /** 与 .sq 文件一致的 DDL，用于原始连接上的行为验证。 */
        val DDL = """
        CREATE TABLE asset (
            id          BLOB NOT NULL PRIMARY KEY,
            content_hash BLOB NOT NULL,
            indexed_at  INTEGER NOT NULL,
            forgotten_at INTEGER,
            byte_size   INTEGER NOT NULL DEFAULT 0,
            media_kind  TEXT NOT NULL DEFAULT 'image'
        ) WITHOUT ROWID;
        CREATE UNIQUE INDEX asset_hash ON asset(content_hash);
        CREATE INDEX asset_indexed_at ON asset(indexed_at DESC) WHERE forgotten_at IS NULL;
        CREATE TABLE asset_location (
            id          BLOB NOT NULL PRIMARY KEY,
            asset_id    BLOB NOT NULL REFERENCES asset(id) ON DELETE CASCADE,
            device_id   TEXT NOT NULL,
            path        TEXT NOT NULL,
            root_id     TEXT NOT NULL,
            kind        TEXT NOT NULL DEFAULT 'original',
            is_primary  INTEGER NOT NULL DEFAULT 0,
            is_missing  INTEGER NOT NULL DEFAULT 0,
            size        INTEGER NOT NULL,
            mtime_sec   INTEGER NOT NULL,
            last_seen_run INTEGER NOT NULL DEFAULT 0
        ) WITHOUT ROWID;
        CREATE UNIQUE INDEX location_device_path ON asset_location(device_id, path);
        CREATE INDEX location_asset ON asset_location(asset_id);
        CREATE UNIQUE INDEX location_one_primary ON asset_location(asset_id) WHERE is_primary = 1;
        CREATE INDEX location_stale ON asset_location(root_id, last_seen_run);
        CREATE TABLE tag (
            id          BLOB NOT NULL PRIMARY KEY,
            name        TEXT NOT NULL,
            category    TEXT NOT NULL DEFAULT 'general',
            is_deprecated INTEGER NOT NULL DEFAULT 0,
            created_at  INTEGER NOT NULL
        ) WITHOUT ROWID;
        CREATE UNIQUE INDEX tag_name ON tag(name);
        CREATE TABLE tag_alias (
            alias       TEXT NOT NULL PRIMARY KEY,
            tag_id      BLOB NOT NULL REFERENCES tag(id) ON DELETE CASCADE
        ) WITHOUT ROWID;
        CREATE TABLE tagging (
            target_kind TEXT NOT NULL,
            target_id   BLOB NOT NULL,
            tag_id      BLOB NOT NULL REFERENCES tag(id) ON DELETE CASCADE,
            source      TEXT NOT NULL,
            review      TEXT NOT NULL,
            created_at  INTEGER NOT NULL,
            PRIMARY KEY (target_kind, target_id, tag_id, source)
        ) WITHOUT ROWID;
        CREATE INDEX tagging_accepted ON tagging(tag_id, target_kind, target_id) WHERE review = 'accepted';
        CREATE INDEX tagging_target ON tagging(target_kind, target_id);
        CREATE VIEW asset_with_primary_path AS
        SELECT a.id AS asset_id, a.content_hash AS content_hash, a.indexed_at AS indexed_at,
               a.media_kind AS media_kind, l.path AS primary_path
        FROM asset AS a
        LEFT JOIN asset_location AS l ON l.asset_id = a.id AND l.is_primary = 1 AND l.is_missing = 0
        WHERE a.forgotten_at IS NULL;
        CREATE VIEW accepted_tagging AS
        SELECT target_kind, target_id, tag_id, source FROM tagging WHERE review = 'accepted'
        """.trimIndent()
    }

    /** SQLite JDBC 把 COUNT(*) 返回为 Integer，统一转 Long 再断言。 */
    private fun countOf(sql: String, vararg args: Any?): Long =
        (queryFirstColumn(sql, *args).single() as Number).toLong()

    private fun assetId(seed: Int): ByteArray = ByteArray(16) { seed.toByte() }

    private fun hashOf(seed: Int): ByteArray = ByteArray(32) { seed.toByte() }

    private fun locationId(seed: Int): ByteArray = ByteArray(16) { (seed + 100).toByte() }

    private fun tagId(seed: Int): ByteArray = ByteArray(16) { (seed + 50).toByte() }

    private fun insertAsset(
        id: ByteArray,
        hash: ByteArray,
        indexedAt: Long = 1000L,
        forgotten: Boolean = false,
    ) {
        exec(
            "INSERT INTO asset(id, content_hash, indexed_at, forgotten_at, byte_size, media_kind) " +
                "VALUES (?, ?, ?, ?, 0, 'image')",
            id, hash, indexedAt, if (forgotten) 1L else null,
        )
    }

    private fun insertLocation(
        id: ByteArray,
        assetId: ByteArray,
        path: String,
        primary: Int,
    ) {
        exec(
            "INSERT INTO asset_location(id, asset_id, device_id, path, root_id, kind, " +
                "is_primary, is_missing, size, mtime_sec, last_seen_run) " +
                "VALUES (?, ?, 'dev', ?, 'root', 'original', ?, 0, 10, 1000, 1)",
            id, assetId, path, primary,
        )
    }

    private fun insertTag(id: ByteArray, name: String) {
        exec(
            "INSERT INTO tag(id, name, category, is_deprecated, created_at) " +
                "VALUES (?, ?, 'general', 0, 0)",
            id, name,
        )
    }

    private fun insertTagging(
        kind: String,
        targetId: ByteArray,
        tagId: ByteArray,
        review: String = "accepted",
        source: String = "manual",
    ) {
        exec(
            "INSERT INTO tagging(target_kind, target_id, tag_id, source, review, created_at) " +
                "VALUES (?, ?, ?, ?, ?, 0)",
            kind, targetId, tagId, source, review,
        )
    }
}
