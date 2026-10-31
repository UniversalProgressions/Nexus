package io.github.universalprogressions.nexus.database

/**
 * 扫描 runId 的单调递增序列。
 *
 * ## 为什么要持久化
 *
 * `runId` 用于判定 missing（`last_seen_run < 本次`）。
 * 如果进程重启后从 0 重新开始，会得到比库里更小的 runId，
 * 于是**所有位置都会被判成 stale**，整库被标 missing。
 *
 * 所以必须存在库里，跨进程、跨重启单调递增。
 *
 * ## 存在哪
 *
 * `meta` 表。与词表版本、schema 指纹同一个表。
 */
class ScanRunSequence(private val db: NexusDatabase) {

    /**
     * 取下一个 runId。
     *
     * 读-改-写放在同一个事务里，避免并发调用拿到同一个值。
     */
    fun next(): Long = db.inTransaction {
        val current = db.db.metaQueries
            .selectMeta(KEY)
            .executeAsOneOrNull()
            ?.toLongOrNull()
            ?: 0L

        val next = current + 1
        db.db.metaQueries.upsertMeta(KEY, next.toString())
        next
    }

    /** 当前值；从没取过则为 0。 */
    fun current(): Long =
        db.db.metaQueries.selectMeta(KEY).executeAsOneOrNull()?.toLongOrNull() ?: 0L

    private companion object {
        const val KEY = "scan_run_id"
    }
}
