package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.hashing.Hasher
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import io.github.universalprogressions.nexus.importer.layout.DanbooruPostSidecar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 回填 Danbooru 元数据：把旧 sidecar 重写成 v2（带 `raw` + `md5`），
 * 同时把 md5 写进 `asset` 表。
 *
 * ## 为什么需要它
 *
 * 早期 sidecar 只存了我们用到的字段，API 返回的 `md5`、`media_asset` 等都被丢掉了。
 * 这批作品要重新拉一次 post 元数据，才能：
 *
 * - 在 sidecar 里保留完整原始 JSON（以后不会再有「字段当时没存」的问题）；
 * - 填上 DB 的 md5 索引，让下载前的重复内容判断有数据可用。
 *
 * ## 代价
 *
 * 每个 work 一次 `GET /posts/{id}.json`；[DanbooruClient] 默认 1 req/s，
 * 1000 个作品大约 17–20 分钟。已经回填过（sidecar 有 raw 且 md5）的作品会跳过，
 * 所以中途退出后重跑不需要从头再来。
 */
class DanbooruMetadataBackfill(
    private val database: NexusDatabase,
    private val client: DanbooruClient,
    private val writer: DanbooruLibraryWriter,
    private val hasher: Hasher,
    private val siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    data class Progress(
        val done: Int,
        val total: Int,
        val current: String = "",
    )

    data class Result(
        val total: Int,
        val updated: Int,
        val skipped: Int,
        val failed: List<String>,
        val elapsedMillis: Long,
    )

    suspend fun run(onProgress: (Progress) -> Unit = {}): Result = withContext(Dispatchers.IO) {
        val startedAt = System.currentTimeMillis()
        val works = database.works.summaries()
            .filter { it.source?.site == SITE && !it.source?.post.isNullOrBlank() }

        val total = works.size
        var updated = 0
        var skipped = 0
        val failed = mutableListOf<String>()

        works.forEachIndexed { index, summary ->
            onProgress(Progress(done = index, total = total, current = summary.title))

            val postId = summary.source?.post?.toLongOrNull()
            if (postId == null) {
                failed += "${summary.title}：post id 无效"
                return@forEachIndexed
            }

            val members = database.works.members(summary.id)
            if (members.isEmpty()) {
                skipped++
                return@forEachIndexed
            }

            // 已经回填过的直接跳过（中断后重跑不用从头再拉一遍）。
            if (members.all { isSidecarV2(it.path) }) {
                skipped++
                return@forEachIndexed
            }

            val post = runCatching { client.fetchPost(postId, siteRoot) }
                .getOrElse { e ->
                    if (e is CancellationException) throw e
                    failed += "${summary.title}：${describe(e)}"
                    return@forEachIndexed
                }

            var workUpdated = false
            members.forEach { member ->
                val path = member.path
                if (path == null) {
                    failed += "${summary.title}：成员没有可用路径"
                    return@forEach
                }
                val image = File(path)
                if (!image.isFile) {
                    failed += "${summary.title}：文件不存在（${image.name}）"
                    return@forEach
                }

                val oldSidecar = readSidecar(image)
                val sha256 = oldSidecar?.sha256
                    ?.takeIf { it.length == 64 }
                    ?: runCatching { hasher.hash(image).toHex() }.getOrNull()
                if (sha256 == null) {
                    failed += "${summary.title}：计算 sha256 失败"
                    return@forEach
                }

                val sourceUrl = oldSidecar?.sourceUrl?.takeIf { it.isNotBlank() }
                    ?: post.resolveUrl(siteRoot)
                    ?: ""

                when (val written = writer.rewriteSidecar(post, image, sha256, sourceUrl, clock())) {
                    is DanbooruLibraryWriter.Result.Success -> {
                        post.md5?.takeIf { it.isNotBlank() }?.let { md5 ->
                            database.assets.updateMd5(member.assetId, md5)
                        }
                        workUpdated = true
                    }

                    is DanbooruLibraryWriter.Result.Failed -> {
                        failed += "${summary.title}：${written.reason}"
                    }
                }
            }

            if (workUpdated) updated++
            onProgress(Progress(done = index + 1, total = total, current = summary.title))
        }

        Result(
            total = total,
            updated = updated,
            skipped = skipped,
            failed = failed,
            elapsedMillis = System.currentTimeMillis() - startedAt,
        )
    }

    private fun readSidecar(image: File): DanbooruPostSidecar? {
        val sidecar = File(image.parentFile, image.nameWithoutExtension + ".json")
        if (!sidecar.isFile) return null
        return runCatching { DanbooruPostSidecar.decodeOrNull(sidecar.readText()) }.getOrNull()
    }

    private fun isSidecarV2(path: String?): Boolean {
        val image = path?.let(::File) ?: return false
        if (!image.isFile) return false
        val sidecar = readSidecar(image) ?: return false
        return sidecar.raw != null && sidecar.md5 != null
    }

    private fun describe(e: Throwable): String =
        e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

    private companion object {
        const val SITE = "danbooru"
    }
}
