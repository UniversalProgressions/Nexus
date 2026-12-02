package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 盘点并清理「数据库里有、磁盘上没有」的记录。
 *
 * ## 为什么会有这种东西
 *
 * DB 是缓存的索引，删除是分几步做的（先文件、后行），中途失败、
 * 或者用户在文件管理器里手动删了文件，都会留下对不上的行。
 * 平时它们不影响显示，但会让「一致性检查」一直报同一批坏数据。
 *
 * ## 两类记录
 *
 * 1. **位置指向的文件不存在** —— 行本身没用了；
 * 2. **孤儿 asset** —— 没有被任何 work 引用（work 删了行没跟着清）。
 *
 * ## 只删 DB 行，不碰磁盘
 *
 * 这里清的是"记录"，不是"文件"。文件本来就已经不存在了，
 * 唯一可能被误删的是「卷没挂载」的情况 —— 那种情况下这里会
 * 把整库位置当成不存在。所以**只允许手动触发**，不能放进自动流程。
 */
class StaleRecordCleaner(
    private val database: NexusDatabase,
) {

    /** 一条坏位置。 */
    data class BrokenLocation(
        val locationId: Id,
        val path: String,
    )

    /**
     * 盘点结果。
     *
     * @param missingFiles 文件不存在的位置。
     * @param orphanAssets 没有任何 work 引用的 asset 数。
     * @param orphanLocations 这些孤儿 asset 名下的位置行数。
     */
    data class Report(
        val missingFiles: List<BrokenLocation>,
        val orphanAssets: Int,
        val orphanLocations: Int,
    ) {
        val isEmpty: Boolean get() = missingFiles.isEmpty() && orphanAssets == 0
    }

    /**
     * 盘点。**纯读**，不动任何东西。
     *
     * 会逐个 `File.exists()` —— 量级是库里的文件数（几千以内没问题）。
     * 卷没挂载时会把整库判成不存在，所以调用方必须让人确认后再清。
     */
    suspend fun inspect(): Report = withContext(Dispatchers.IO) {
        val missing = database.assets.allLocations()
            .filter { !File(it.path).exists() }
            .map { BrokenLocation(it.id, it.path) }

        val orphans = database.assets.orphanAssets()
        val orphanLocations = orphans.sumOf { database.assets.locationsOf(it.id).size }

        Report(
            missingFiles = missing,
            orphanAssets = orphans.size,
            orphanLocations = orphanLocations,
        )
    }

    /**
     * 按当前的实际情况清理。
     *
     * 执行时**重新算一遍**，不用传进来的 [report] 做依据 ——
     * 盘点之后用户可能又干了别的事。
     *
     * @return 删掉的位置行数。
     */
    suspend fun clean(): Int = withContext(Dispatchers.IO) {
        var removed = 0

        database.inTransaction {
            database.assets.allLocations()
                .filter { !File(it.path).exists() }
                .forEach {
                    database.assets.deleteLocation(it.id)
                    removed++
                }

            database.assets.orphanAssets().forEach { asset ->
                database.assets.locationsOf(asset.id).forEach {
                    database.assets.deleteLocation(it.id)
                    removed++
                }
                database.assets.delete(asset.id)
            }
        }

        removed
    }
}
