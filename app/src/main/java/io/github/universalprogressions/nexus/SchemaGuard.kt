package io.github.universalprogressions.nexus

import java.io.File
import java.security.MessageDigest

/**
 * 数据库 schema 版本守卫。
 *
 * ## 问题
 *
 * SQLDelight 的 `schema.version` 在没有 `.sqm` 迁移文件时**恒为 1**。
 * 但我们一直在改 `.sq`（加表、加列），生成的建库 SQL 变了，
 * 库里的结构却没跟着变 —— 结果是运行时 `no such column`。
 *
 * 开发阶段实测踩过一次：加了 `external_ref` 表和 work 摘要的新列之后，
 * 旧库上执行 `selectWorkSummaries` 直接失败。
 *
 * ## 做法
 *
 * 打开库后，把 `sqlite_master` 里**实际存在的结构**算一个指纹存进 meta。
 * 下次启动时对比：
 *
 * - 一致 → 正常；
 * - 不一致 → 删库重建。
 *
 * 为什么不用生成的建库 SQL：SQLDelight 没把那段 SQL 暴露成公开 API。
 * 读 `sqlite_master` 反而更准 —— 它反映的是**库里真实的形状**，
 * 而不是「代码以为的形状」。
 *
 * ## 代价
 *
 * 重建会丢用户数据（asset / work / tagging）。
 * 这与 ADR-AND-017「不做自动快照、损坏时重建」是同一个取舍，
 * 且**只在 schema 变了时发生**，也就是升级 App 版本时。
 *
 * 发布前应该换成真正的 `.sqm` 迁移。现在没有真实用户，
 * 重建比维护迁移脚本便宜。
 */
object SchemaGuard {

    /** meta 表里存指纹的键。 */
    const val META_KEY = "schema_fingerprint"

    /**
     * 读出库里的结构指纹。
     *
     * 只看表和索引的定义（`type IN ('table','index')`），
     * 跳过 `sqlite_%` 内部对象与 `meta` 自己 —— 后者存的就是这个指纹，
     * 算进去会自我指涉。
     */
    fun readStructureFingerprint(dbFile: File): String? = runCatching {
        java.sql.DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery(
                    """
                    SELECT type, name, sql FROM sqlite_master
                    WHERE sql IS NOT NULL
                      AND name NOT LIKE 'sqlite_%'
                      AND name <> 'meta'
                    ORDER BY type, name
                    """.trimIndent(),
                ).use { rs ->
                    val sb = StringBuilder()
                    while (rs.next()) {
                        sb.append(rs.getString(1)).append('|')
                            .append(rs.getString(2)).append('|')
                            .append(rs.getString(3)).append('\n')
                    }
                    if (sb.isEmpty()) return@use null
                    hash(sb.toString())
                }
            }
        }
    }.getOrNull()

    /** 从 meta 表读上次记录的指纹；没有则 null。 */
    fun readStoredFingerprint(dbFile: File): String? = runCatching {
        java.sql.DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery(
                    "SELECT meta_value FROM meta WHERE meta_key = '$META_KEY'",
                ).use { rs ->
                    if (rs.next()) rs.getString(1) else null
                }
            }
        }
    }.getOrNull()

    /**
     * 库是否**有结构但不是当前版本**，需要重建。
     *
     * 三种情况：
     * - 库不存在 / 空文件 → 不算陈旧（还没建）
     * - 有表但没有指纹 → **陈旧**（建于这套守护逻辑之前）
     * - 有指纹且与当前结构一致 → 不算陈旧
     * - 有指纹但与结构不一致 → **陈旧**
     *
     * 最后一条理论上不会同时发生（指纹就是从结构算的），
     * 但写成显式对比更安全。
     */
    fun isStale(dbFile: File): Boolean {
        if (!dbFile.exists() || dbFile.length() == 0L) return false

        val actual = readStructureFingerprint(dbFile) ?: return false // 空库
        val stored = readStoredFingerprint(dbFile)

        // 没有指纹：要么建于守护之前，要么 meta 表不存在。
        // 两者都应该重建 —— 反正预编译词表能重新拷一份。
        if (stored == null) return true

        return stored != actual
    }

    /** 把当前结构指纹写进 meta。 */
    fun stamp(dbFile: File, fingerprint: String) {
        runCatching {
            java.sql.DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { conn ->
                conn.createStatement().use { st ->
                    st.execute(
                        "INSERT OR REPLACE INTO meta(meta_key, meta_value) " +
                            "VALUES ('$META_KEY', '$fingerprint')",
                    )
                }
            }
        }
    }

    private fun hash(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(text.toByteArray(Charsets.UTF_8))
        return bytes.take(16).joinToString("") { "%02x".format(it) }
    }
}
