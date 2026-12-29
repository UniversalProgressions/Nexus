package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.Tag
import io.github.universalprogressions.nexus.sqlite.Asset_location
import io.github.universalprogressions.nexus.sqlite.Tag as TagRow

/**
 * 数据库行 ↔ 领域模型的映射。
 *
 * 集中在这里而不是散在 repository 里：枚举的 wire name、BLOB 的字节长度
 * 这类转换规则一旦不一致，会出现「写进去却读不出来」的诡异 bug。
 */

internal fun Id.toBytes(): ByteArray = toByteArray()

internal fun ContentHash.toBytes(): ByteArray = toByteArray()

internal fun ByteArray.toId(): Id = Id(this)

internal fun ByteArray.toContentHash(): ContentHash = ContentHash(this)

// ---------------------------------------------------------------- tag

internal fun TagRow.toModel(): Tag = Tag(
    id = id.toId(),
    name = name,
    category = TagCategory.fromWireName(category),
    postCount = post_count,
    isDeprecated = is_deprecated != 0L,
    danbooruTagId = danbooru_tag_id,
)

/** 插入 tag 时需要的列值，避免每次调用都记一遍顺序。 */
internal data class TagRowFields(
    val id: ByteArray,
    val name: String,
    val category: String,
    val postCount: Long,
    val isDeprecated: Long,
)

internal fun Tag.toRowFields(): TagRowFields = TagRowFields(
    id = id.toBytes(),
    name = name,
    category = category.wireName,
    postCount = postCount,
    isDeprecated = if (isDeprecated) 1L else 0L,
)

// ---------------------------------------------------------------- asset

internal fun io.github.universalprogressions.nexus.sqlite.Asset.toModel(): Asset = Asset(
    id = id.toId(),
    contentHash = content_hash.toContentHash(),
    indexedAt = indexed_at,
    byteSize = byte_size,
    mediaKind = MediaKind.fromWireName(media_kind),
    md5 = md5,
    fileSourceSite = file_source_site,
)

internal fun AssetLocationRow.toModel(): AssetLocation = AssetLocation(
    id = id.toId(),
    assetId = asset_id.toId(),
    // device/root/size 已从 schema 删除（当前单设备单库根）；这三个字段只保留
    // 在内存模型中供旧调用方构造，数据库不再持久化。
    deviceId = "local",
    path = path,
    rootId = "shared",
    size = 0,
    mtimeSeconds = mtime_sec,
    kind = LocationKind.fromWireName(kind),
    isPrimary = is_primary != 0L,
    isMissing = is_missing != 0L,
    lastSeenRun = last_seen_run,
)

/**
 * `Asset_location` 是 SQLDelight 为 `asset_location` 表生成的类型。
 * 起个别名，避免与领域模型 `AssetLocation` 混淆。
 */
internal typealias AssetLocationRow = Asset_location
