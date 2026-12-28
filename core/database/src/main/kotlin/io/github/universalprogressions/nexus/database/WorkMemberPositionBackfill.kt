package io.github.universalprogressions.nexus.database

/**
 * ADR-AND-038 的旧数据页序回填。
 *
 * 3.sqm 只加了 `work_asset.position`（旧行全 0）；此时 members() 仍用文件名自然序兜底。
 * 这里把多成员 role 的旧顺序固化成显式 position（0..n-1），再建立唯一索引。
 * 幂等：一旦某个 role 有非 0 position 就不再重排它。
 */
object WorkMemberPositionBackfill {

    fun run(database: NexusDatabase): Int {
        var worksChanged = 0
        val workIds = database.works.summaries().map { it.id }
        database.inTransaction {
            for (workId in workIds) {
                val members = database.works.members(workId)
                val byRole = members.groupBy { it.role }
                var changed = false
                for ((role, group) in byRole) {
                    if (group.size <= 1 || group.any { it.position != 0 }) continue
                    group.forEachIndexed { index, member ->
                        database.works.setAssetPosition(workId, member.assetId, role, index)
                    }
                    changed = true
                }
                if (changed) worksChanged++
            }
        }
        // 只在所有旧组都回填后创建；新写入路径必须显式提供 position。
        database.driver.execute(
            null,
            "CREATE UNIQUE INDEX IF NOT EXISTS work_asset_order ON work_asset(work_id, role, position)",
            0,
        )
        return worksChanged
    }
}
