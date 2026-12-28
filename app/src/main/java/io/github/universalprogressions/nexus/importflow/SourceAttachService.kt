package io.github.universalprogressions.nexus.importflow

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.WorkSourceMetadataService
import io.github.universalprogressions.nexus.ehentai.EhentaiClient
import io.github.universalprogressions.nexus.ehentai.EhentaiException
import io.github.universalprogressions.nexus.ehentai.EhentaiUrl
import io.github.universalprogressions.nexus.importer.EhentaiMetadata
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.nhentai.NhentaiClient
import io.github.universalprogressions.nexus.nhentai.NhentaiException
import io.github.universalprogressions.nexus.nhentai.NhentaiSidecar
import io.github.universalprogressions.nexus.nhentai.NhentaiUrl
import io.github.universalprogressions.nexus.nhentai.toSidecar

data class SourceAttachOutcome(
    val success: Boolean,
    val message: String,
)

/**
 * 给已有 Work 添加来源（第 7 步 UI 的后端）。
 *
 * 用户粘贴 nhentai/e-hentai gallery URL → 抓元数据 → WorkSourceMetadataService.attach。
 * 只附加元数据/标签，不移动/替换已有文件；来源已属于别的 Work 时返回冲突。
 */
class SourceAttachService(
    private val database: NexusDatabase,
    private val nhentaiClient: NhentaiClient,
    private val ehentaiClient: EhentaiClient,
) {
    suspend fun attach(workId: Id, input: String): SourceAttachOutcome {
        val clean = input.trim()
        if (clean.isEmpty()) return SourceAttachOutcome(false, "请粘贴 nhentai 或 e-hentai gallery 链接。")
        val nhentaiRef = NhentaiUrl.parse(clean)
        if (nhentaiRef != null) return attachNhentai(workId, nhentaiRef)
        val ehentaiRef = EhentaiUrl.parse(clean)
        if (ehentaiRef != null) return attachEhentai(workId, ehentaiRef)
        return SourceAttachOutcome(false, "无法识别链接：支持 nhentai gallery 或 e-hentai / exhentai gallery URL。")
    }

    private suspend fun attachNhentai(
        workId: Id,
        ref: io.github.universalprogressions.nexus.nhentai.NhentaiRef,
    ): SourceAttachOutcome {
        val gallery = try {
            nhentaiClient.fetchGallery(ref)
        } catch (e: NhentaiException) {
            return SourceAttachOutcome(false, describeNhentai(e))
        } catch (e: Exception) {
            return SourceAttachOutcome(false, "获取 nhentai 元数据失败：${e.message ?: e.javaClass.simpleName}")
        }
        val now = System.currentTimeMillis()
        val source = WorkSourceMetadataService.SourceInput(
            site = "nhentai",
            sourceKind = "gallery",
            sourceId = gallery.galleryId.toString(),
            url = gallery.canonicalUrl,
            metadataJson = NhentaiSidecar.encode(gallery.toSidecar()),
            fetchedAt = now,
        )
        val tags = gallery.tags.map {
            WorkSourceMetadataService.TagInput(it.name, it.category.wireName, it.rawType)
        }
        return attachInternal(workId, source, tags, now)
    }

    private suspend fun attachEhentai(
        workId: Id,
        ref: io.github.universalprogressions.nexus.ehentai.EhentaiRef,
    ): SourceAttachOutcome {
        val gallery = try {
            ehentaiClient.fetchGallery(ref)
        } catch (e: EhentaiException) {
            return SourceAttachOutcome(false, describeEhentai(e))
        } catch (e: Exception) {
            return SourceAttachOutcome(false, "获取 e-hentai 元数据失败：${e.message ?: e.javaClass.simpleName}")
        }
        return attachInternal(
            workId = workId,
            source = EhentaiMetadata.sourceInput(gallery),
            tags = EhentaiMetadata.tagInputs(gallery),
            now = System.currentTimeMillis(),
        )
    }

    private fun attachInternal(
        workId: Id,
        source: WorkSourceMetadataService.SourceInput,
        tags: List<WorkSourceMetadataService.TagInput>,
        now: Long,
    ): SourceAttachOutcome = when (
        val result = WorkSourceMetadataService(database).attach(workId, source, tags, now)
    ) {
        is WorkSourceMetadataService.Result.Attached -> SourceAttachOutcome(
            true,
            if (result.newSource) "已添加 ${result.source.site} 来源 · ${result.source.sourceId}"
            else "已更新 ${result.source.site} 来源 · ${result.source.sourceId}",
        )
        is WorkSourceMetadataService.Result.Conflict ->
            SourceAttachOutcome(false, "这个来源已关联到另一个作品，未修改当前作品。")
        WorkSourceMetadataService.Result.WorkNotFound ->
            SourceAttachOutcome(false, "当前作品不存在（可能已被删除）。")
    }

    private fun describeNhentai(e: NhentaiException): String = when (e) {
        is NhentaiException.GalleryNotFound -> "nhentai 上没有这个 gallery（可能已删除）。"
        is NhentaiException.Blocked -> "被 nhentai 拦截了，请稍后重试或换个网络。"
        is NhentaiException.RateLimited -> "nhentai 请求太频繁，请稍后再试。"
        is NhentaiException.Network -> "网络错误，请检查连接后重试。"
        is NhentaiException.BadResponse -> "nhentai 返回了无法解析的数据：${e.message}"
        else -> "nhentai 请求失败：${e.message}"
    }

    private fun describeEhentai(e: EhentaiException): String = when (e) {
        is EhentaiException.GalleryNotFound -> "e-hentai 上没有这个 gallery（可能已删除）。"
        is EhentaiException.LoginRequired -> "exhentai 需要有效 Cookies；请先在下载页设置 Cookies。"
        is EhentaiException.Blocked -> "被 e-hentai 拦截了，请检查 Cookies 或稍后再试。"
        is EhentaiException.RateLimited -> "e-hentai 请求太频繁，请稍后再试。"
        is EhentaiException.Network -> "网络错误，请检查连接后重试。"
        is EhentaiException.BadResponse -> "e-hentai 返回了无法解析的数据：${e.message}"
        else -> "e-hentai 请求失败：${e.message}"
    }
}
