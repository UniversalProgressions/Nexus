package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 下载进度回调。
 *
 * @param bytesRead 已写入的字节数。
 * @param totalBytes 总字节数；`-1` 表示未知（HTTP 响应没有 `Content-Length`，JSON 也没给 `file_size`）。
 */
fun interface DownloadProgress {
    fun onProgress(bytesRead: Long, totalBytes: Long)

    companion object {
        /** 不关心进度时用它，编译成单例，没有额外分配。 */
        val None = DownloadProgress { _, _ -> }
    }
}

/**
 * 单帖下载：一个 URL 进，文件和旁车 JSON 出。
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
     * @param onProgress 下载进度回调，在 IO 线程上被调用。默认不回调。
     * @return 写盘结果；如果该帖没有可见文件，[DownloadResult.mediaFile] 为 null。
     * @throws GalleryDlException 见 [GalleryDlException] 各子类。
     */
    suspend fun downloadPost(
        ref: DanbooruPostRef,
        targetDir: File,
        onProgress: DownloadProgress = DownloadProgress.None,
    ): DownloadResult = withContext(Dispatchers.IO) {
        targetDir.mkdirs()

        val dto = client.fetchPost(ref)
        val sidecar = SidecarJson.from(dto, ref)
        val downloadUrl = dto.resolveUrl(ref.siteRoot)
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

        val mediaFile = downloadFile(
            url = downloadUrl,
            target = File(targetDir, fileName),
            expectedSize = dto.fileSize,
            onProgress = onProgress,
        )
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
     *
     * ## 大小校验
     * 优先信 HTTP 响应的 `Content-Length`；它缺席时退回 JSON 的 `file_size`；
     * 两者都没有则跳过校验（spec §5「未知大小则跳过」）。
     *
     * 行为依据：repos/gallery-dl/gallery_dl/extractor/common.py 的 `download()`
     * 用响应头而非 metadata 判断完整性。
     */
    private suspend fun downloadFile(
        url: String,
        target: File,
        expectedSize: Long,
        onProgress: DownloadProgress,
    ): File {
        // 已存在且大小一致 → 跳过，保证重复调用幂等。
        val jsonSize = expectedSize.takeIf { it > 0 }
        if (target.exists() && jsonSize != null && target.length() == jsonSize) {
            onProgress.onProgress(jsonSize, jsonSize)
            return target
        }

        val part = File(target.parentFile, "${target.name}.part")
        if (part.exists()) part.delete()

        var bytesRead = 0L
        var total = -1L

        client.openDownload(url).use { response ->
            val body = response.body
                ?: throw GalleryDlException.BadResponse("empty download body")

            // 响应头优先，JSON 的 file_size 兜底
            total = body.contentLength().takeIf { it > 0 }
                ?: response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
                ?: jsonSize
                ?: -1L

            onProgress.onProgress(0L, total)

            body.byteStream().use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(DOWNLOAD_BUFFER_SIZE)
                    while (true) {
                        // 让取消能及时生效：copyTo 是不可中断的
                        currentCoroutineContext().ensureActive()

                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        bytesRead += read
                        onProgress.onProgress(bytesRead, total)
                    }
                    output.flush()
                }
            }
        }

        // 大小校验：total 未知（-1）则跳过
        if (total > 0 && part.length() != total) {
            val actual = part.length()
            part.delete()
            throw GalleryDlException.BadResponse(
                "size mismatch: expected $total, got $actual",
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

    private companion object {
        const val DOWNLOAD_BUFFER_SIZE = 64 * 1024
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
