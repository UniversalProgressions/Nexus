package io.github.universalprogressions.nexus

/**
 * 「要不要删除重建库」的**纯逻辑**判定。
 *
 * 单独抽出来是因为这是数据安全代码：判错一次就是用户的库被清。
 * 读 `user_version` 那部分在 [SchemaGuard]，需要 Android 的
 * `SQLiteDatabase`，只能在设备上验证；这里只回答「拿到了版本号之后怎么办」。
 *
 * ## 现在只有一种情况需要重建
 *
 * 引入 `.sqm` 迁移之后，**正常的 schema 升级交给 SQLDelight**，
 * 不再需要重建。唯一无法处理的是**降级安装**（库比代码新）——
 * 迁移只前进不后退，那种情况只能重建。
 *
 * | 库版本 | 代码版本 | 结论 | 理由 |
 * |---|---|---|---|
 * | `0` | 任意 | **不重建** | 从没设置过版本号 = 全新库，或首次建库中途失败 |
 * | `null` | 任意 | **重建** | 读不出来 = 损坏 |
 * | `stored == expected` | — | 不重建 | 一致 |
 * | `stored < expected` | — | **不重建** | 正升级，SQLDelight 会跑 `.sqm` |
 * | `stored > expected` | — | **重建** | 降级安装，迁移无法回退 |
 *
 * 「重建」指的是删掉库文件再重装预编译库 —— 只影响 DB，
 * **不碰任何媒体文件**（那些在共享存储里，见 ADR-AND-017 / ADR-AND-023）。
 */
object SchemaDecision {

    /**
     * @param storedVersion 库里记录的 `user_version`；`null` 表示读不出来（损坏）。
     * @param expectedVersion 当前代码/SQLDelight schema 的版本（= `.sqm` 数 + 1）。
     * @return true 表示需要重建库文件。
     */
    fun needsRebuild(storedVersion: Long?, expectedVersion: Long): Boolean {
        // 读不出来 → 损坏。这是唯一会因为「不知道」而重建的分支。
        if (storedVersion == null) return true

        // 0 = 从没设置过版本号。全新库、或建库中途失败都长这样，
        // 重建没有收益（还没有任何用户数据）。
        if (storedVersion == 0L) return false

        // 降级安装：SQLDelight 的迁移只前进不后退。
        if (storedVersion > expectedVersion) return true

        // 一致 或 正升级（迁移交给 .sqm）—— 都不重建。
        return false
    }
}
