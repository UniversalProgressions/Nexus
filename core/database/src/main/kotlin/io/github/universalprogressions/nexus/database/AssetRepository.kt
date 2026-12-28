package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.sqlite.NexusDb

/**
 * asset 与它的位置。
 *
 * 「文件领先，DB 跟随」（docs/spec/ingest.md §1）：这里的写操作
 * 假设文件已经落盘/移动完毕，本类不碰文件系统。
 */
class AssetRepository(private val db: NexusDb) {

    private val queries get() = db.assetQueries

    fun count(): Long = queries.countVisibleAssets().executeAsOne()

    fun findById(id: Id): Asset? =
        queries.selectAssetById(id.toBytes()).executeAsOneOrNull()?.toModel()

    /**
     * 只在同一文件来源内按 SHA-256 查重；跨来源不比较、不复用 Asset。
     *
     * @param fileSourceSite `danbooru` / `nhentai` / `e-hentai` / `local` / `unknown`
     */
    fun findByHash(fileSourceSite: String, hash: ContentHash): Asset? =
        queries.selectAssetByHash(fileSourceSite, hash.toBytes()).executeAsOneOrNull()?.toModel()

    /** 在同一文件来源内按来源内容哈希查（Danbooru `post.md5`）；下载前去重用。 */
    fun findByMd5(fileSourceSite: String, md5: String): Asset? =
        queries.selectAssetByMd5(fileSourceSite, md5).executeAsOneOrNull()?.toModel()

    /** 给旧 asset 补写来源 md5（回填/导入时）。 */
    fun updateMd5(id: Id, md5: String) {
        queries.updateAssetMd5(md5, id.toBytes())
    }

    fun insert(asset: Asset) {
        queries.insertAsset(
            asset.id.toBytes(),
            asset.contentHash.toBytes(),
            asset.indexedAt,
            asset.byteSize,
            asset.mediaKind.wireName,
            asset.md5,
            asset.fileSourceSite,
        )
    }

    /**
     * 插入如果 hash 不存在。
     *
     * 扫描时用这个：同一内容可能已由另一个路径入库，
     * 此时应复用已有 asset 而不是新建（data-model.md §3）。
     */
    fun insertIfAbsent(asset: Asset): Asset {
        queries.insertAssetIfAbsent(
            asset.id.toBytes(),
            asset.contentHash.toBytes(),
            asset.indexedAt,
            asset.byteSize,
            asset.mediaKind.wireName,
            asset.md5,
            asset.fileSourceSite,
        )
        // 无论插入成功与否，都返回「这个 hash 现在的 asset」
        return findByHash(asset.fileSourceSite, asset.contentHash) ?: asset
    }

    /** 遗忘：写墓碑，不删行（data-model.md §4）。 */
    fun forget(id: Id, at: Long) {
        queries.forgetAsset(at, id.toBytes())
    }

    fun unforget(id: Id) {
        queries.unforgetAsset(id.toBytes())
    }

    fun delete(id: Id) {
        queries.deleteAsset(id.toBytes())
    }

    // ------------------------------------------------------------ locations

    fun locationsOf(assetId: Id): List<AssetLocation> =
        queries.selectLocationsByAsset(assetId.toBytes()).executeAsList().map { it.toModel() }

    /** 全库的位置。盘点「无效记录」时用，别放进高频路径。 */
    fun allLocations(): List<AssetLocation> =
        queries.selectAllLocations().executeAsList().map { it.toModel() }

    /** 没有被任何 work 引用的 asset。 */
    fun orphanAssets(): List<Asset> =
        queries.selectOrphanAssets().executeAsList().map { it.toModel() }

    fun findLocation(deviceId: String, path: String): AssetLocation? =
        queries.selectLocationByDevicePath(deviceId, path).executeAsOneOrNull()?.toModel()

    fun insertLocation(location: AssetLocation) {
        queries.insertLocation(
            location.id.toBytes(),
            location.assetId.toBytes(),
            location.deviceId,
            location.path,
            location.rootId,
            location.kind.wireName,
            if (location.isPrimary) 1L else 0L,
            if (location.isMissing) 1L else 0L,
            location.size,
            location.mtimeSeconds,
            location.lastSeenRun,
        )
    }

    /** 本次扫描看到了这个位置：更新 run 与文件属性，清除 missing。 */
    fun touchLocation(id: Id, runId: Long, size: Long, mtimeSeconds: Long) {
        queries.touchLocation(runId, size, mtimeSeconds, id.toBytes())
    }

    /**
     * 清扫：把本 root 下**没被本次扫描看到**的位置标 missing。
     *
     * 只能在扫描返回 `Completed` 后调用 —— `RootUnavailable` 时调用会把
     * 整卷文件误标成 missing（见 docs/spec/core-storage.md §5）。
     */
    fun markStaleLocationsMissing(rootId: String, runId: Long) {
        queries.markStaleLocationsMissing(rootId, runId)
    }

    /** 某个 root 下已标 missing 的位置数。 */
    fun countMissingUnderRoot(rootId: String): Long =
        queries.countMissingUnderRoot(rootId).executeAsOne()

    /**
     * 设置 primary。
     *
     * 必须先降级旧的 —— 部分唯一索引 `location_one_primary` 不允许两个 primary。
     */
    fun promoteToPrimary(assetId: Id, locationId: Id) {
        db.transaction {
            queries.clearPrimaryForAsset(assetId.toBytes())
            queries.setPrimary(locationId.toBytes())
        }
    }

    fun deleteLocation(id: Id) {
        queries.deleteLocation(id.toBytes())
    }

    /** 目录迁移：只改 location 的路径，不碰 file 本身或 asset 身份。 */
    fun updateLocationPath(id: Id, newPath: String) {
        queries.updateLocationPath(newPath, id.toBytes())
    }

    /**
     * 显式设置 missing 标记。
     *
     * 比 `touchLocation` 精确：只改这一个标记，不动 `last_seen_run` ——
     * 后者一旦被写成旧 runId，下一次清扫又会把它标回 missing。
     */
    fun setMissing(id: Id, missing: Boolean) {
        queries.setLocationMissing(if (missing) 1L else 0L, id.toBytes())
    }
}
