package io.github.universalprogressions.nexus.database

import app.cash.sqldelight.db.SqlDriver
import io.github.universalprogressions.nexus.sqlite.NexusDb

/**
 * 数据库入口。
 *
 * 刻意**不依赖任何具体 driver** —— `SqlDriver` 是 SQLDelight 的接口，
 * JVM 和 Android 各自有实现。driver 由调用方构造并注入：
 *
 * ```kotlin
 * // JVM 单测
 * val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
 *
 * // Android（在 :app 装配）
 * val driver = AndroidSqliteDriver(NexusDb.Schema, context, "nexus.db")
 * ```
 *
 * 这样本模块能在 JVM 上跑真实 SQLite，不需要设备。
 */
class NexusDatabase(driver: SqlDriver) {

    /** 原始 driver：仅给迁移完成后的 DDL（如 position 唯一索引）使用。 */
    val driver: SqlDriver = driver

    val db: NexusDb = NexusDb(driver)

    val tags = TagRepository(db)
    val assets = AssetRepository(db)
    val assetLibrary = AssetLibraryRepository(db)
    val taggings = TaggingRepository(db)
    val works = WorkRepository(db)
    val artists = ArtistRepository(db)
    val pools = PoolRepository(db)
    val poolSearch = PoolSearchRepository(db)
    val userLayer = UserLayerRepository(db)
    val sourceTagMappings = SourceTagMappingRepository(db)

    /** 扫描 runId 的单调递增序列。见 [ScanRunSequence]。 */
    val scanRuns = ScanRunSequence(this)

    /**
     * 执行一段写事务。
     *
     * SQLDelight 的 `transaction {}` 不是 suspend 的，也不允许在内部切换线程。
     * 调用方应确保整段在同一个 dispatcher 上跑完。
     */
    fun <T> inTransaction(block: () -> T): T = db.transactionWithResult { block() }
}
