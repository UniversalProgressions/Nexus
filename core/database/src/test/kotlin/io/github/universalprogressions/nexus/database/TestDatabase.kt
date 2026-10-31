package io.github.universalprogressions.nexus.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.sqlite.NexusDb
import java.util.Properties

/**
 * 每个测试开一个独立的内存库。
 *
 * 用 `JdbcSqliteDriver` 而不是 Android driver —— 这就是把 repository
 * 与 driver 解耦的收益：测试不需要设备。
 */
internal fun newTestDatabase(): NexusDatabase {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
    // 与应用运行时一致：开外键（docs/database.md §3）
    driver.execute(null, "PRAGMA foreign_keys = ON", 0)
    return NexusDatabase(driver)
}
