package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.PoolSourceArtist
import io.github.universalprogressions.nexus.model.PoolSourceRecord
import io.github.universalprogressions.nexus.model.PoolSourceTag
import java.io.File

/**
 * 单个 Work 的影子同步：规划 → 写/刷新来源 Pool → 写 v4 sidecar。
 *
 * 用于新导入在整理完成后立即写入新模型，也用于已存在 Work 的 metadata/成员更新。
 * 它只改来源层与 Pool 成员，不删除旧 Work、旧 sidecar；已有 Pool 的用户层
 * （用户标签、注释、用户 artists）保持不动。
 */
class WorkPoolShadowSync(private val database: NexusDatabase) {

    data class Outcome(
        val workId: Id,
        val poolIds: List<Id> = emptyList(),
        val poolSidecarFiles: List<String> = emptyList(),
        val workSidecarFiles: List<String> = emptyList(),
        val blockers: List<String> = emptyList(),
        val errors: List<String> = emptyList(),
    ) {
        val ok: Boolean get() = blockers.isEmpty() && errors.isEmpty()

        fun describeFailure(): String = when {
            blockers.isNotEmpty() -> "迁移阻塞：" + blockers.joinToString("; ")
            errors.isNotEmpty() -> errors.joinToString("; ")
            else -> "未知错误"
        }
    }

    fun sync(
        workId: Id,
        libraryRoot: File? = null,
        now: Long = System.currentTimeMillis(),
    ): Outcome {
        val plan = LegacyWorkMigrationPlanner(database).planFor(workId, now)
        if (!plan.applicable) {
            return Outcome(
                workId = workId,
                blockers = plan.blockers.map { it.message },
            )
        }

        val existingPoolIds = plan.pools.map { it.id }
            .filter { database.pools.findById(it) != null }
            .toSet()
        val missingPools = plan.pools.filter { it.id !in existingPoolIds }
        if (missingPools.isNotEmpty()) {
            try {
                LegacyWorkMigrationApplier(database).apply(plan.copy(pools = missingPools))
            } catch (error: Exception) {
                return Outcome(
                    workId = workId,
                    poolIds = plan.pools.map { it.id },
                    errors = listOf(
                        "创建 Pool 失败：${error.message ?: error::class.simpleName}",
                    ),
                )
            }
        }
        if (existingPoolIds.isNotEmpty()) {
            try {
                database.inTransaction {
                    plan.pools
                        .filter { it.id in existingPoolIds }
                        .forEach(::refreshPool)
                }
            } catch (error: Exception) {
                return Outcome(
                    workId = workId,
                    poolIds = plan.pools.map { it.id },
                    errors = listOf(
                        "刷新 Pool 失败：${error.message ?: error::class.simpleName}",
                    ),
                )
            }
        }

        val poolFiles = mutableListOf<String>()
        val errors = mutableListOf<String>()
        val poolWriter = PoolSidecarV4Writer(database)
        plan.pools.forEach { pool ->
            // 本地多图旧 Work 迁成用户 Pool：只存数据库，永不写 Pool sidecar。
            if (database.pools.findById(pool.id)?.authority != PoolAuthority.Source) {
                return@forEach
            }
            runCatching {
                poolWriter.write(pool.id, libraryRoot)
            }.onSuccess {
                poolFiles += it.absolutePath
            }.onFailure {
                errors += "Pool ${pool.id.asUuidString()}: ${it.message ?: it::class.simpleName}"
            }
        }
        val workFiles = mutableListOf<String>()
        val workWriter = WorkSidecarV4Writer(database)
        plan.works.forEach { work ->
            runCatching {
                workWriter.write(work.id)
            }.onSuccess {
                workFiles += it.absolutePath
            }.onFailure {
                errors += "Work ${work.id.asUuidString()}: ${it.message ?: it::class.simpleName}"
            }
        }
        return Outcome(
            workId = workId,
            poolIds = plan.pools.map { it.id },
            poolSidecarFiles = poolFiles,
            workSidecarFiles = workFiles,
            errors = errors,
        )
    }

    private fun refreshPool(planned: LegacyWorkMigrationPlanner.PlannedPool) {
        val pool = database.pools.findById(planned.id)
            ?: error("Pool 不存在：${planned.id.asUuidString()}")
        val expectedAuthority = if (planned.kind == PoolKind.LocalCollection) {
            PoolAuthority.User
        } else {
            PoolAuthority.Source
        }
        if (pool.authority != expectedAuthority) {
            error("Pool ${planned.id.asUuidString()} 的 authority 与目标类型不一致")
        }
        if (pool.title != planned.title || pool.kind != planned.kind) {
            database.pools.update(pool.copy(title = planned.title, kind = planned.kind))
        }
        val currentMembers = database.pools.membersOf(planned.id).map { it.assetId }
        if (currentMembers != planned.assetIds) {
            database.pools.replaceMembers(planned.id, planned.assetIds)
        }
        if (pool.authority == PoolAuthority.User) {
            // local_collection 是 DB-only 用户 Pool，没有来源层需要刷新。
            return
        }

        val existingSources = database.pools.sourcesOf(planned.id)
            .associateBy { Triple(it.site, it.sourceKind, it.sourceId) }
        database.works.sources(planned.id).forEach { workSource ->
            val existing = existingSources[
                Triple(workSource.site, workSource.sourceKind, workSource.sourceId),
            ] ?: existingSources.values.firstOrNull { it.id == workSource.id }
            if (existing == null) {
                database.pools.addSource(
                    PoolSourceRecord(
                        id = workSource.id,
                        poolId = planned.id,
                        site = workSource.site,
                        sourceKind = workSource.sourceKind,
                        sourceId = workSource.sourceId,
                        url = workSource.url,
                        metadataJson = workSource.metadataJson,
                        fetchedAt = workSource.fetchedAt,
                        createdAt = workSource.createdAt,
                    ),
                )
            } else {
                database.pools.updateSource(
                    existing.id,
                    workSource.url,
                    workSource.metadataJson,
                    workSource.fetchedAt,
                )
            }
            val poolSourceId = existing?.id ?: workSource.id
            val tags = database.works.sourceTags(workSource.id).map { tag ->
                PoolSourceTag(
                    id = tag.id,
                    poolSourceId = poolSourceId,
                    rawName = tag.rawName,
                    rawCategory = tag.rawCategory,
                    translatedName = tag.translatedName,
                    sourceTagId = tag.sourceTagId,
                    mappedTagId = tag.mappedTagId,
                )
            }
            database.pools.replaceSourceTags(poolSourceId, tags)
        }

        val sourceArtists = database.artists.workArtists(planned.id)
            .filterNot { it.origin.equals("manual", ignoreCase = true) }
            .map { artist ->
                PoolSourceArtist(
                    poolId = planned.id,
                    artistId = artist.artistId,
                    origin = artist.origin,
                    confirmed = artist.confirmed,
                    createdAt = artist.createdAt,
                )
            }
        database.pools.replaceSourceArtists(planned.id, sourceArtists)
    }
}
