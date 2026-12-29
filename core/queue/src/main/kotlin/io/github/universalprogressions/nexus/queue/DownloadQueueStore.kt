package io.github.universalprogressions.nexus.queue

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class QueueStoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 下载队列的私有 JSON 持久化。
 *
 * 队列是待办状态，不是库数据，所以不放数据库（Phase 0 已决定）。写入走
 * 同目录临时文件 + fsync + rename；解析失败时抛异常而不是返回空队列，
 * 避免把损坏的待办静默覆盖成“没有任务”。
 */
class DownloadQueueStore(private val file: File) {

    @Serializable
    private data class Document(
        val schema: Int = CURRENT_SCHEMA,
        val paused: Boolean = false,
        val tasks: List<DownloadTask> = emptyList(),
    )

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun load(): DownloadQueue {
        if (!file.isFile) return DownloadQueue()
        val text = runCatching { file.readText() }.getOrElse {
            throw QueueStoreException("无法读取下载队列: ${file.absolutePath}", it)
        }
        val document = runCatching { json.decodeFromString<Document>(text) }.getOrElse {
            throw QueueStoreException("下载队列 JSON 损坏: ${file.absolutePath}", it)
        }
        if (document.schema != CURRENT_SCHEMA) {
            throw QueueStoreException("不支持的下载队列版本 ${document.schema}: ${file.absolutePath}")
        }
        return DownloadQueue(document.paused, document.tasks).normalizeAfterRestart()
    }

    fun save(queue: DownloadQueue) {
        val document = Document(paused = queue.paused, tasks = queue.tasks)
        val text = json.encodeToString(Document.serializer(), document)
        val dir = file.absoluteFile.parentFile
            ?: throw QueueStoreException("下载队列路径没有父目录: ${file.absolutePath}")
        dir.mkdirs()
        val tmp = File(dir, "${file.name}.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            try {
                Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } catch (e: Exception) {
            runCatching { tmp.delete() }
            throw QueueStoreException("无法保存下载队列: ${file.absolutePath}", e)
        }
    }

    companion object {
        const val CURRENT_SCHEMA = 1
    }
}
