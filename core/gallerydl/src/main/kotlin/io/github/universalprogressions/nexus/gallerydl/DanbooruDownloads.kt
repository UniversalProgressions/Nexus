package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 单帖下载：EPUB 意义上的「一步到位」—— 一个 URL 进，文件和旁车 JSON 出。
 *
 * 只管落盘，不碰数据库、不算 hash、不入库。
 * 上层拿到结果后走扫描 → 入库 → 打标（docs/spec/ingest.md §7）。
 */
class DanbooruDownloads(
    private val client: DanbooruClient,
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    /**
     * 下载一个帖子到 [targetDir]。
     *
     * @return 写盘结果；如果该帖没有可见文件，[DownloadResult.mediaFile] 为 null。
     * @throws GalleryDlException 见 [GalleryDlException] 各子类。
     */
    suspend fun downloadPost(ref: DanbooruPostRef, targetDir: File): DownloadResult =
        withContext(Dispatchers.IO) {
            targetDir.mkdirs()

            val dto = client.fetchPost(ref)
            val sidecar = SidecarJson.from(dto, ref)
            val downloadUrl = dto.downloadUrl()
            val fileName = dto.fileName()

            // 没有可见文件（受限帖 / 已被清理）：仍然写旁车，保留 metadata（spec §9）。
            if (downloadUrl == null || fileName == null) {
                val sidecarFile = writeSidecar(targetDir, sidecar, baseName = "post-${dto.id}")
                return@withContext DownloadResult(
                    ref = ref,
                    mediaFile = null,
                    sidecarFile = sidecarFile,
                    tags = sidecar.tags,
                )
            }

            val mediaFile = downloadFile(downloadUrl, File(targetDir, fileName), dto.fileSize)
            val sidecarFile = writeSidecar(
                targetDir,
                sidecar,
                baseName = mediaFile.nameWithoutExtension,
            )

            DownloadResult(
                ref = ref,
                mediaFile = mediaFile,
                sidecarFile = sidecarFile,
                tags = sidecar.tags,
            )
        }

    /**
     * `.part` + rename 的原子落盘。
     *
     * 崩溃时最多留下一个 `.part`，不会产生「看起来完整」的半截文件，
     * 扫描器也会忽略 `.part`（spec §2）。
     */
    private suspend fun downloadFile(url: String, target: File, expectedSize: Long): File {
        if (target.exists() && expectedSize > 0 && target.length() == expectedSize) {
            return target // 已存在且大小一致，跳过（幂等）
        }

        val part = File(target.parentFile, "${target.name}.part")
        if (part.exists()) part.delete()

        client.openDownload(url).use { response ->
            response.body?.byteStream()?.use { input ->
                part.outputStream().use { output ->
                    input.copyTo(output, DEFAULT_BUFFER_SIZE)
                }
            } ?: throw GalleryDlException.BadResponse("empty download body")
        }

        // 大小校验：未知大小（0）则跳过校验
        if (expectedSize > 0 && part.length() != expectedSize) {
            val actual = part.length()
            part.delete()
            throw GalleryDlException.BadResponse(
                "size mismatch: expected $expectedSize, got $actual",
            )
        }

        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.delete()
            throw GalleryDlException.BadResponse("failed to move .part into place")
        }
        return target
    }

    private fun writeSidecar(dir: File, sidecar: SidecarJson, baseName: String): File {
        val file = File(dir, "$baseName.json")
        file.writeText(json.encodeToString(sidecar))
        return file
    }
}

/**
 * 一个帖子的下载结果。
 *
 * @param mediaFile 落盘的媒体文件；帖子无可见文件时为 null。
 * @param sidecarFile 旁车 JSON；总是存在。
 * @param tags 从元数据解析出的标签，供导入器直接使用。
 */
data class DownloadResult(
    val ref: DanbooruPostRef,
    val mediaFile: File?,
    val sidecarFile: File,
    val tags: List<SourceTag>,
)
