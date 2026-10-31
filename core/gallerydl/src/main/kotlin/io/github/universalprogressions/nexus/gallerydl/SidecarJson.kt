package io.github.universalprogressions.nexus.gallerydl

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * 旁车（sidecar）元数据 JSON。
 *
 * 与媒体文件同名放在同目录：`abc.png` → `abc.json`。
 * 导入器消费它，扫描器忽略它（见 docs/spec/ingest.md §2、§6）。
 *
 * 格式契约见 docs/spec/gallerydl.md §6。字段变更必须兼容已写出的旧旁车。
 */
@Serializable
data class SidecarJson(
    @SerialName("site") val site: String,
    @SerialName("id") val id: String,
    @SerialName("url") val url: String,
    @SerialName("rating") val rating: String = "",
    @SerialName("tags") val tags: List<SourceTag> = emptyList(),
    @SerialName("files") val files: List<SidecarFile> = emptyList(),
) {
    companion object {
        const val SITE_DANBOORU = "danbooru"

        /** 从 API 响应构造旁车内容。相对 `file_url` 会按 [DanbooruPostRef.siteRoot] 解析成绝对地址。 */
        fun from(dto: DanbooruPostDto, ref: DanbooruPostRef): SidecarJson {
            val url = dto.resolveUrl(ref.siteRoot)
            val name = dto.fileName()
            return SidecarJson(
                site = SITE_DANBOORU,
                id = dto.id.toString(),
                url = ref.canonicalUrl,
                rating = dto.rating,
                // 保留 API 的分类顺序（general → artist → copyright → character → meta）
                tags = dto.tags(),
                files = if (url != null && name != null) {
                    listOf(SidecarFile(url = url, name = name, size = dto.fileSize))
                } else {
                    // 没有可见文件：仍然写旁车，保留 metadata 与来源信息（spec §9「文件缺失」）
                    emptyList()
                },
            )
        }
    }
}

@Serializable
data class SidecarFile(
    @SerialName("url") val url: String,
    @SerialName("name") val name: String,
    @SerialName("size") val size: Long = 0L,
)
