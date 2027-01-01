package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.TagTargetKind

/**
 * 用户自建 Pool 的显式编辑。
 *
 * 这里的 [addAsset] 只建立 Asset 引用，因此只适用于 `custom_collection`。本地多图 Pool
 * 要加入来源型 Asset 时必须先按规格复制到 local hash store，不能误用这个引用方法。
 */
class UserPoolService(private val database: NexusDatabase) {

    fun create(
        title: String,
        now: Long = System.currentTimeMillis(),
    ): Id = database.inTransaction {
        val normalized = title.trim()
        require(normalized.isNotEmpty()) { "Pool 标题不能为空" }
        val id = IdFactory.random()
        database.pools.insert(
            Pool(
                id = id,
                title = normalized,
                kind = PoolKind.CustomCollection,
                authority = PoolAuthority.User,
                createdAt = now,
            ),
        )
        id
    }

    fun rename(poolId: Id, title: String) {
        val normalized = title.trim()
        require(normalized.isNotEmpty()) { "Pool 标题不能为空" }
        val pool = requireUserPool(poolId)
        database.pools.update(pool.copy(title = normalized))
    }

    /** 只允许用户 Pool；来源型 Pool 的标题、成员和位置都不可由用户改写。 */
    fun delete(poolId: Id) {
        val pool = requireUserPool(poolId)
        database.inTransaction {
            database.taggings.deleteForTarget(TagTargetKind.Pool, pool.id)
            database.pools.delete(pool.id)
        }
    }

    /** 自定义 Pool 只引用已有 Asset，不复制、不移动文件。 */
    fun addAsset(poolId: Id, assetId: Id) {
        val pool = requireUserPool(poolId)
        require(pool.kind == PoolKind.CustomCollection) {
            "只有自定义 Pool 可以通过引用添加 Asset；本地多图 Pool 需要复制到 local store"
        }
        require(database.assets.findById(assetId) != null) { "Asset 不存在：${assetId.asUuidString()}" }
        database.pools.addMember(pool.id, assetId)
    }

    /** 移出成员只删除引用，不删除 Asset、Work 或文件。 */
    fun removeAsset(poolId: Id, assetId: Id) {
        val pool = requireUserPool(poolId)
        database.pools.removeMember(pool.id, assetId)
    }

    private fun requireUserPool(poolId: Id): Pool {
        val pool = database.pools.findById(poolId)
            ?: throw IllegalArgumentException("Pool 不存在：${poolId.asUuidString()}")
        require(pool.authority == PoolAuthority.User) { "来源型 Pool 不能由用户直接修改" }
        return pool
    }
}
