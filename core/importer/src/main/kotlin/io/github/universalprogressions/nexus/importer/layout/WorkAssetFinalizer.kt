package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging

/**
 * Work / Asset 最终化的分析与清理。
 *
 * 当前旧 Work 表仍同时承载“多图 Work”和历史投影；新模型里它们已经是来源 Pool。
 * 本服务只处理**同时存在对应 Pool 的旧 Work**：
 * - 先要求旧 Work 的成员顺序与 Pool 成员一致、来源/用户层已同步；
 * - 合并旧 Work 在新 UI 上线后新增的用户标签、用户 artists 和备注到 Pool 用户层；
 * - 删除旧 Work 行与 Work 级 tagging，不删除 Pool、Asset、图片或旧 sidecar 文件；
 * - 其余 Work 必须满足每 Work 至多一条 work_asset、每 Asset 至多一个 Work。
 *
 * 分析失败时零删除；schema v12 的唯一约束应在 [constraintViolations] 为空后再启用。
 */
class WorkAssetFinalizer(private val database: NexusDatabase) {

    data class Report(
        /** 有对应 Pool、需要删除的旧 Work（当前都是旧多图或 1 页画廊投影）。 */
        val legacyPoolWorkIds: List<Id>,
        /** 保留为 Work 的 id。 */
        val retainedWorkIds: List<Id>,
        val blockers: List<String>,
        val removedWorks: Int = 0,
        val mergedTaggings: Int = 0,
        val mergedUserArtists: Int = 0,
        val mergedNotes: Int = 0,
        val verified: Boolean = false,
    ) {
        val ready: Boolean get() = blockers.isEmpty()
    }

    fun analyze(now: Long = System.currentTimeMillis()): Report {
        val plan = LegacyWorkMigrationPlanner(database).plan(now)
        val blockers = plan.blockers.map { blocker ->
            "${blocker.workId?.asUuidString() ?: "-"}: ${blocker.message}"
        }.toMutableList()
        val userEdges = database.userLayer.workEdges()

        plan.pools.forEach { planned ->
            val workId = planned.id
            val pool = database.pools.findById(workId)
            if (pool == null) {
                blockers += "旧 Work ${workId.asUuidString()} 缺少对应 Pool；先运行单 Work 影子同步"
            } else {
                val expectedAuthority = if (planned.kind == PoolKind.LocalCollection) {
                    PoolAuthority.User
                } else {
                    PoolAuthority.Source
                }
                if (pool.kind != planned.kind || pool.authority != expectedAuthority) {
                    blockers += "Pool ${workId.asUuidString()} 的类型或 authority 与旧 Work 规划不一致"
                }
                val workAssets = database.works.members(workId)
                    .map { it.assetId }
                    .distinct()
                val poolAssets = database.pools.membersOf(workId).map { it.assetId }
                if (workAssets != poolAssets) {
                    blockers += "Pool ${workId.asUuidString()} 成员与旧 Work 不一致；先运行单 Work 影子同步"
                }
            }
            if (userEdges.any { it.parentId == workId || it.childId == workId }) {
                blockers += "Pool ${workId.asUuidString()} 仍被用户 Work 边引用，不能删除旧 Work"
            }
        }

        plan.works.forEach { planned ->
            if (database.pools.findById(planned.id) != null) {
                blockers += "Work 目标 ${planned.id.asUuidString()} 已存在同 id 的 Pool，需人工处理"
            }
        }

        // 只检查最终会保留的 Work；多 Asset 旧 Work 将成为 Pool，不计入 Work 约束。
        blockers += violations(plan.works.map { it.id }.toSet())

        return Report(
            legacyPoolWorkIds = plan.pools.map { it.id },
            retainedWorkIds = plan.works.map { it.id },
            blockers = blockers.distinct(),
        )
    }

    /**
     * 合并用户层并删除旧 Pool 投影 Work。存在任何阻塞时不做任何数据库修改。
     */
    fun finalize(now: Long = System.currentTimeMillis()): Report {
        val analysis = analyze(now)
        if (!analysis.ready) return analysis

        var removed = 0
        var mergedTaggings = 0
        var mergedUserArtists = 0
        var mergedNotes = 0
        database.inTransaction {
            analysis.legacyPoolWorkIds.forEach { workId ->
                database.taggings.forTarget(TagTargetKind.Work, workId).forEach { tagging ->
                    database.taggings.upsert(
                        Tagging(
                            targetKind = TagTargetKind.Pool,
                            targetId = workId,
                            tagId = tagging.tagId,
                            source = tagging.source,
                            review = tagging.review,
                            createdAt = tagging.createdAt,
                        ),
                    )
                    mergedTaggings++
                }
                database.artists.workArtists(workId)
                    .filter { it.origin.equals("manual", ignoreCase = true) }
                    .forEach { artist ->
                        database.pools.bindUserArtist(
                            poolId = workId,
                            artistId = artist.artistId,
                            confirmed = artist.confirmed,
                            createdAt = artist.createdAt,
                        )
                        mergedUserArtists++
                    }
                val workNote = database.userLayer.workNoteOf(workId)
                if (workNote != null) {
                    val poolNote = database.pools.userNoteOf(workId)
                    val mergedNote = poolNote?.note?.ifBlank { workNote.note } ?: workNote.note
                    val mergedTitle = poolNote?.displayTitle ?: workNote.displayTitle
                    if (
                        poolNote == null ||
                        mergedNote != poolNote.note ||
                        mergedTitle != poolNote.displayTitle
                    ) {
                        database.pools.setUserNote(workId, mergedNote, mergedTitle)
                        mergedNotes++
                    }
                }
                // tagging 没有 target FK，必须显式删；work_asset/work_source/work_artist
                // 由 work 外键级联清理。
                database.taggings.deleteForTarget(TagTargetKind.Work, workId)
                database.works.deleteFinalized(workId)
                removed++
            }
        }

        val after = analyze(now)
        return Report(
            legacyPoolWorkIds = analysis.legacyPoolWorkIds,
            retainedWorkIds = after.retainedWorkIds,
            blockers = after.blockers,
            removedWorks = removed,
            mergedTaggings = mergedTaggings,
            mergedUserArtists = mergedUserArtists,
            mergedNotes = mergedNotes,
            verified = after.blockers.isEmpty() && after.legacyPoolWorkIds.isEmpty(),
        )
    }

    /** 供 schema v12 唯一约束启用前的校验；空列表表示满足约束。 */
    fun constraintViolations(): List<String> = violations(database.works.all().map { it.id }.toSet())

    private fun violations(workIds: Set<Id>): List<String> {
        val violations = mutableListOf<String>()
        if (database.works.orphanWorkAssetCount() > 0L) {
            violations += "存在不属于任何 Work 的 work_asset 行：" +
                database.works.orphanWorkAssetCount()
        }
        if (database.works.orphanWorkSourceCount() > 0L) {
            violations += "存在不属于任何 Work 的 work_source 行：" +
                database.works.orphanWorkSourceCount()
        }
        val byAsset = mutableMapOf<Id, MutableList<Id>>()
        workIds.forEach { workId ->
            val rows = database.works.members(workId)
            if (rows.size > 1) {
                violations += "Work ${workId.asUuidString()} 有 ${rows.size} 条 work_asset 行"
            }
            rows.map { it.assetId }.distinct().forEach { assetId ->
                byAsset.getOrPut(assetId) { mutableListOf() } += workId
            }
        }
        byAsset.filterValues { it.size > 1 }.forEach { (assetId, workIds) ->
            violations += "Asset ${assetId.asUuidString()} 被多个 Work 引用：" +
                workIds.joinToString { it.asUuidString() }
        }
        return violations
    }
}
