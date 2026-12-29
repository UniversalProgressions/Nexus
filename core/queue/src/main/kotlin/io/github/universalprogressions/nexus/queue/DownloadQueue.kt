package io.github.universalprogressions.nexus.queue

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import java.util.UUID

/** 统一队列里的任务类型；具体解析和下载仍由各来源执行器负责。 */
@Serializable
enum class TaskKind {
    @SerialName("favorite_sync")
    FavoriteSync,

    @SerialName("danbooru_import")
    DanbooruImport,

    @SerialName("nhentai_direct")
    NhentaiDirect,

    @SerialName("ehentai_direct")
    EhentaiDirect,

    /** Phase 4 接入；现在先允许持久化，避免以后改队列 schema。 */
    @SerialName("pixiv_illust")
    PixivIllust,
}

@Serializable
enum class TaskStatus {
    @SerialName("queued") Queued,
    @SerialName("running") Running,
    @SerialName("paused") Paused,
    @SerialName("failed") Failed,
    @SerialName("completed") Completed,
    @SerialName("cancelled") Cancelled,
    ;

    val isUnfinished: Boolean
        get() = this == Queued || this == Running || this == Paused || this == Failed
}

@Serializable
data class TaskProgress(
    val total: Int = 0,
    val done: Int = 0,
    val succeeded: Int = 0,
    val failed: Int = 0,
    val skipped: Int = 0,
    val message: String = "",
    /** 给界面显示的逐项失败/说明；来源执行器解释内容，队列只负责持久化。 */
    val details: List<String> = emptyList(),
)

@Serializable
data class TaskError(
    val message: String,
    val retryable: Boolean = true,
)

/**
 * 一条持久化任务。
 *
 * [payload] 由来源执行器解释；共享队列层只把它当作不透明 JSON，避免把各站点
 * 字段塞进统一表结构。`stagingKey` 指向尚未提交的下载现场，取消时才由执行器清理。
 */
@Serializable
data class DownloadTask(
    val id: String,
    val kind: TaskKind,
    /** 活跃任务的去重键；同一来源对象的多个入口不能重复入队。 */
    val dedupeKey: String,
    val payload: JsonObject = buildJsonObject { },
    val status: TaskStatus = TaskStatus.Queued,
    val progress: TaskProgress = TaskProgress(),
    val stagingKey: String? = null,
    val attempts: Int = 0,
    val error: TaskError? = null,
    val createdAt: Long,
    val updatedAt: Long,
) {
    companion object {
        fun create(
            kind: TaskKind,
            dedupeKey: String,
            payload: JsonObject = buildJsonObject { },
            stagingKey: String? = null,
            now: Long = System.currentTimeMillis(),
            id: String = UUID.randomUUID().toString(),
        ): DownloadTask = DownloadTask(
            id = id,
            kind = kind,
            dedupeKey = dedupeKey,
            payload = payload,
            stagingKey = stagingKey,
            createdAt = now,
            updatedAt = now,
        )
    }
}

/**
 * 队列的纯状态机。
 *
 * 第一版同时只有一个 [Running] 任务；不提供多作品并发。暂停分两层：
 * - `paused` 是队列级暂停，阻止取出新任务；
 * - 任务自己的 [Paused] 是单任务暂停，保留 staging 供继续。
 */
@Serializable
data class DownloadQueue(
    val paused: Boolean = false,
    val tasks: List<DownloadTask> = emptyList(),
) {

    /** 同一 dedupeKey 的未完成任务只能有一条；失败任务也必须先重试或移除。 */
    fun enqueue(task: DownloadTask): DownloadQueue {
        if (tasks.any { it.id == task.id }) return this
        if (tasks.any { it.dedupeKey == task.dedupeKey && it.status.isUnfinished }) return this
        return copy(tasks = tasks + task)
    }

    /** 取出下一条可执行任务；非空只可能有一条。 */
    fun nextRunnable(): DownloadTask? =
        if (paused) null else tasks.firstOrNull { it.status == TaskStatus.Queued }

    fun markRunning(id: String, now: Long): DownloadQueue = update(id) {
        if (it.status != TaskStatus.Queued) it
        else it.copy(
            status = TaskStatus.Running,
            attempts = it.attempts + 1,
            error = null,
            updatedAt = now,
        )
    }

    fun updateProgress(id: String, progress: TaskProgress, now: Long): DownloadQueue = update(id) {
        if (it.status != TaskStatus.Running) it else it.copy(progress = progress, updatedAt = now)
    }

    fun pause(id: String, now: Long): DownloadQueue = update(id) {
        if (it.status != TaskStatus.Queued && it.status != TaskStatus.Running) it
        else it.copy(status = TaskStatus.Paused, updatedAt = now)
    }

    fun resume(id: String, now: Long): DownloadQueue = update(id) {
        if (it.status != TaskStatus.Paused) it
        else it.copy(status = TaskStatus.Queued, error = null, updatedAt = now)
    }

    /** 失败或已取消的任务重新排队；进度清零，stagingKey 保留。 */
    fun retry(id: String, now: Long): DownloadQueue = update(id) {
        if (it.status != TaskStatus.Failed && it.status != TaskStatus.Cancelled) it
        else it.copy(
            status = TaskStatus.Queued,
            progress = TaskProgress(),
            error = null,
            updatedAt = now,
        )
    }

    fun cancel(id: String, now: Long): DownloadQueue = update(id) {
        if (it.status == TaskStatus.Completed || it.status == TaskStatus.Cancelled) it
        else it.copy(status = TaskStatus.Cancelled, updatedAt = now)
    }

    fun complete(id: String, now: Long): DownloadQueue = update(id) {
        if (it.status != TaskStatus.Running) it
        else it.copy(status = TaskStatus.Completed, error = null, updatedAt = now)
    }

    fun fail(id: String, error: TaskError, now: Long): DownloadQueue = update(id) {
        if (it.status != TaskStatus.Running) it
        else it.copy(
            status = TaskStatus.Failed,
            error = error,
            updatedAt = now,
        )
    }

    fun setPaused(value: Boolean): DownloadQueue = copy(paused = value)

    /** 运行中的任务不能直接移除；先取消再移除。其他状态可以显式丢弃。 */
    fun remove(id: String): DownloadQueue = copy(
        tasks = tasks.filterNot { it.id == id && it.status != TaskStatus.Running },
    )

    /**
     * 进程被杀后的状态归一：
     * Running 不可能继续，退回 Queued 并清空本次进程内的进度；Paused 仍保留
     * staging 和进度；Failed/Completed/Cancelled 保持原样。
     */
    fun normalizeAfterRestart(): DownloadQueue = copy(
        tasks = tasks.map { task ->
            if (task.status == TaskStatus.Running) {
                task.copy(status = TaskStatus.Queued, progress = TaskProgress(), error = null)
            } else {
                task
            }
        },
    )

    private fun update(id: String, transform: (DownloadTask) -> DownloadTask): DownloadQueue =
        copy(tasks = tasks.map { if (it.id == id) transform(it) else it })
}
