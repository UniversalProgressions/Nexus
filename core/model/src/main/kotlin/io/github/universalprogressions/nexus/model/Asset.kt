package io.github.universalprogressions.nexus.model

/**
 * 一份内容。
 *
 * 身份是 **同一文件来源内**的 [contentHash]；路径不是身份。
 * 不同来源即使内容哈希相同也不复用 Asset（见 multi-source-gallery.md / ADR-AND-038）。
 * 同一个文件出现在多个位置 → 一个 asset、多个 [AssetLocation]。
 *
 * @param id 实体 ID。
 * @param contentHash SHA-256。
 * @param indexedAt 首次入库时间（epoch ms），用于默认排序。
 * @param forgottenAt 墓碑时间。非 null 表示用户主动「遗忘」了这份内容；
 *   搜索默认不返回，导入也不复活（见 data-model.md §4）。
 * @param byteSize 字节数。
 * @param mediaKind 媒体类型。
 */
data class Asset(
    val id: Id,
    val contentHash: ContentHash,
    val indexedAt: Long,
    val byteSize: Long = 0L,
    val mediaKind: MediaKind = MediaKind.Image,
    val forgottenAt: Long? = null,
    /**
     * 来源站点的内容哈希（Danbooru 的 `post.md5`）。
     *
     * 与 [contentHash]（本地 SHA-256）不同：md5 在**下载前**就能从元数据拿到，
     * 所以可以用它判断「这个内容已经在库里」，避免重复下载。
     * 非 Danbooru 来源或旧数据为 null。
     */
    val md5: String? = null,
    /**
     * 实际文件字节来自哪个来源（`danbooru` / `nhentai` / `e-hentai` / `local` / `unknown`）。
     *
     * 与元数据的 `work_source.site` 分离：一个 Work 可以同时有 e-hentai 和 nhentai
     * 元数据，但图片文件实际来自哪个来源就记录在这里；去重只看同一来源内部。
     */
    val fileSourceSite: String = "unknown",
) {
    /** 是否已被遗忘（墓碑）。 */
    val isForgotten: Boolean get() = forgottenAt != null
}

/** 媒体类型。决定 UI 展示方式与可用的元数据提取器。 */
enum class MediaKind(val wireName: String) {
    Image("image"),
    Video("video"),
    Audio("audio"),
    Archive("archive"),
    Other("other"),
    ;

    companion object {
        fun fromWireName(name: String): MediaKind =
            entries.firstOrNull { it.wireName == name } ?: Other
    }
}

/**
 * 内容在某个设备上的一个位置。
 *
 * `(deviceId, path)` 唯一（见 data-model.md §3）。
 *
 * @param kind 位置的性质。见 [LocationKind]。
 * @param isPrimary 是否是展示/排序用的主位置。每个 asset **最多一个** primary，
 *   但可以暂时没有（文件都 missing 时）。
 * @param isMissing 本次完整扫描没看到这个文件。**注意**：卷未挂载不算 missing
 *   （见 docs/spec/core-storage.md §5）。
 * @param lastSeenRun 最后一次看到它的扫描 run id。用于扫描结束后清扫。
 */
data class AssetLocation(
    val id: Id,
    val assetId: Id,
    val deviceId: String,
    val path: String,
    val rootId: String,
    val size: Long,
    val mtimeSeconds: Long,
    val kind: LocationKind = LocationKind.Original,
    val isPrimary: Boolean = false,
    val isMissing: Boolean = false,
    val lastSeenRun: Long = 0L,
)

/**
 * 位置的来源性质。
 *
 * - [Original] —— 用户自己的文件，就地索引。**绝不能删**（data-model.md §4）。
 * - [Managed] —— App 创建/托管的文件，允许「删文件」。
 * - [Cache] —— 缩略图之类的缓存，随时可清。
 * - [Torrent] —— BT 下载产生的位置。
 */
enum class LocationKind(val wireName: String) {
    Original("original"),
    Managed("managed"),
    Cache("cache"),
    Torrent("torrent"),
    ;

    /**
     * 这个位置上的文件是不是由 Nexus 写入/管理、因此删除 Work 时可以被删。
     *
     * 「就地索引」的 [Original] 是用户自己的文件，绝不自动删除；[Cache] 不属于
     * work 成员。真正的文件安全判断看 [AssetLocation.kind]，不再有 Work 级
     * 的另一个布尔值 —— 两者会漂移。
     */
    val allowsFileDeletion: Boolean get() = this == Managed || this == Torrent

    companion object {
        fun fromWireName(name: String): LocationKind =
            entries.firstOrNull { it.wireName == name } ?: Original
    }
}
