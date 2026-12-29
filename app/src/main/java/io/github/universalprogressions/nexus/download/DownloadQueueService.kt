package io.github.universalprogressions.nexus.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.MainActivity
import io.github.universalprogressions.nexus.R
import io.github.universalprogressions.nexus.account.DanbooruAccountStore
import io.github.universalprogressions.nexus.account.EhentaiAccountStore
import io.github.universalprogressions.nexus.favorites.FavoriteSyncQueueStore
import io.github.universalprogressions.nexus.importflow.ImportQueueStore as LegacyImportQueueStore
import io.github.universalprogressions.nexus.importflow.TaskStatus as LegacyTaskStatus
import io.github.universalprogressions.nexus.queue.DownloadQueue
import io.github.universalprogressions.nexus.queue.DownloadQueueStore
import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.QueueStoreException
import io.github.universalprogressions.nexus.queue.TaskError
import io.github.universalprogressions.nexus.queue.TaskKind
import io.github.universalprogressions.nexus.queue.TaskProgress
import io.github.universalprogressions.nexus.queue.TaskStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 所有下载任务的唯一前台服务。
 *
 * 服务只做排程、持久化、暂停/继续/取消和通知；真正的解析/下载/入库由来源执行器
 * 完成。第一版同时只跑一条任务，不提供多作品并发。取消和失败不会在这里删除
 * staging，现场由执行器按“取消才清理、失败/暂停保留”的语义处理。
 */
class DownloadQueueService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var store: DownloadQueueStore
    private lateinit var storeFile: File
    private lateinit var favoriteExecutor: FavoriteSyncTaskExecutor
    private lateinit var nhentaiExecutor: NhentaiDirectTaskExecutor
    private lateinit var ehentaiExecutor: EhentaiDirectTaskExecutor
    private lateinit var danbooruImportExecutor: DanbooruImportTaskExecutor
    private lateinit var pixivExecutor: PixivIllustTaskExecutor
    private var queue = DownloadQueue()
    private var worker: Job? = null
    private var destroyed = false
    private var foregroundStarted = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        // 收藏同步等执行器在进程被杀后重新启动时也需要凭据缓存。
        DanbooruAccountStore.initialize(applicationContext)
        EhentaiAccountStore.initialize(applicationContext)
        storeFile = File(filesDir, QUEUE_FILE)
        store = DownloadQueueStore(storeFile)
        queue = loadInitialQueue()
        migrateLegacyFavoriteQueue()
        migrateLegacyImportQueue()
        favoriteExecutor = FavoriteSyncTaskExecutor(applicationContext)
        nhentaiExecutor = NhentaiDirectTaskExecutor(applicationContext)
        ehentaiExecutor = EhentaiDirectTaskExecutor(applicationContext)
        danbooruImportExecutor = DanbooruImportTaskExecutor(applicationContext)
        pixivExecutor = PixivIllustTaskExecutor(applicationContext)
        DownloadQueueBus.publish(queue)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForegroundService 要求 5 秒内 startForeground；先做这一步，
        // 再访问磁盘/网络。
        ensureForeground()
        if (handleAction(intent)) {
            DownloadQueueBus.publish(queue)
            persist()
        }
        if (queue.paused || queue.nextRunnable() == null) {
            if (worker?.isActive != true) settleAfterWorker()
        } else {
            startWorker()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        destroyed = true
        worker?.cancel()
        worker = null
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun loadInitialQueue(): DownloadQueue {
        if (!storeFile.isFile) return DownloadQueue()
        return try {
            store.load()
        } catch (e: QueueStoreException) {
            // 损坏的待办不能悄悄覆盖；先留一份副本，再以空队列继续。
            val backup = File(filesDir, "$QUEUE_FILE.corrupt-${System.currentTimeMillis()}")
            runCatching { storeFile.renameTo(backup) }
            Log.w(TAG, "下载队列读取失败，已保留坏文件: ${backup.absolutePath}", e)
            DownloadQueue()
        }
    }

    private fun migrateLegacyFavoriteQueue() {
        val legacy = File(filesDir, LEGACY_FAVORITE_QUEUE)
        if (!legacy.isFile) return
        val ids = runCatching { FavoriteSyncQueueStore(legacy).load() }.getOrElse {
            Log.w(TAG, "旧收藏队列无法读取", it)
            emptyList()
        }
        if (ids.isNotEmpty()) {
            val now = System.currentTimeMillis()
            var next = queue
            ids.forEach { id -> next = next.enqueue(TaskPayloads.favoriteTask(id, now)) }
            if (next != queue) {
                queue = next
                persist()
            }
        }
        runCatching { legacy.delete() }
    }

    private fun migrateLegacyImportQueue() {
        val legacy = File(filesDir, LEGACY_IMPORT_QUEUE)
        if (!legacy.isFile) return
        val oldTasks = runCatching { LegacyImportQueueStore(legacy).load() }.getOrElse {
            Log.w(TAG, "旧 Danbooru 导入队列无法读取", it)
            emptyList()
        }
        if (oldTasks.isNotEmpty()) {
            val now = System.currentTimeMillis()
            var next = queue
            for (old in oldTasks) {
                var task = TaskPayloads.danbooruImportTask(old.url, old.scope, now)
                val failed = old.failed
                if (old.status == LegacyTaskStatus.Failed ||
                    (old.status == LegacyTaskStatus.Done && failed.isNotEmpty())
                ) {
                    task = task.copy(
                        status = TaskStatus.Failed,
                        progress = TaskProgress(
                            total = old.total,
                            done = old.done,
                            succeeded = old.succeeded,
                            failed = failed.size,
                            skipped = old.skipped,
                            details = failed,
                            message = "从旧导入队列迁移",
                        ),
                        error = TaskError(
                            old.error ?: "有 ${failed.size} 个作品下载失败",
                        ),
                    )
                } else if (old.status == LegacyTaskStatus.Done) {
                    task = task.copy(
                        status = TaskStatus.Completed,
                        progress = TaskProgress(
                            total = old.total,
                            done = old.done,
                            succeeded = old.succeeded,
                            skipped = old.skipped,
                        ),
                    )
                }
                next = next.enqueue(task)
            }
            if (next != queue) {
                queue = next
                persist()
            }
        }
        runCatching { legacy.delete() }
    }

    private fun handleAction(intent: Intent?): Boolean {
        when (intent?.action) {
            ACTION_ENQUEUE -> {
                val task = decodeTask(intent.getStringExtra(EXTRA_TASK)) ?: return false
                val next = queue.enqueue(task)
                val changed = next != queue
                queue = next
                return changed
            }

            ACTION_PAUSE_TASK -> {
                val id = intent.getStringExtra(EXTRA_TASK_ID) ?: return false
                val wasRunning = queue.tasks.any { it.id == id && it.status == TaskStatus.Running }
                val next = queue.pause(id, System.currentTimeMillis())
                val changed = next != queue
                queue = next
                if (wasRunning) worker?.cancel()
                return changed
            }

            ACTION_RESUME_TASK -> {
                val id = intent.getStringExtra(EXTRA_TASK_ID) ?: return false
                val next = queue.resume(id, System.currentTimeMillis())
                val changed = next != queue
                queue = next
                return changed
            }

            ACTION_CANCEL_TASK -> {
                val id = intent.getStringExtra(EXTRA_TASK_ID) ?: return false
                val wasRunning = queue.tasks.any { it.id == id && it.status == TaskStatus.Running }
                val next = queue.cancel(id, System.currentTimeMillis())
                val changed = next != queue
                queue = next
                if (wasRunning) worker?.cancel()
                return changed
            }

            ACTION_RETRY_TASK -> {
                val id = intent.getStringExtra(EXTRA_TASK_ID) ?: return false
                val next = queue.retry(id, System.currentTimeMillis())
                val changed = next != queue
                queue = next
                return changed
            }

            ACTION_REMOVE_TASK -> {
                val id = intent.getStringExtra(EXTRA_TASK_ID) ?: return false
                val target = queue.tasks.firstOrNull { it.id == id }
                val next = queue.remove(id)
                val changed = next != queue
                queue = next
                val stagingKey = target?.stagingKey
                if (changed && stagingKey != null) {
                    cleanupStagingKey(stagingKey)
                }
                return changed
            }

            ACTION_PAUSE_ALL -> {
                val next = queue.setPaused(true).normalizeAfterRestart()
                val changed = next != queue
                queue = next
                if (worker?.isActive == true) worker?.cancel()
                return changed
            }

            ACTION_RESUME_ALL -> {
                val next = queue.setPaused(false)
                val changed = next != queue
                queue = next
                return changed
            }

            else -> return false
        }
    }

    private fun startWorker() {
        if (destroyed || worker?.isActive == true) return
        ensureForeground()
        val job = serviceScope.launch {
            try {
                while (true) {
                    val next = queue.nextRunnable() ?: break
                    runTask(next)
                }
            } finally {
                worker = null
            }
        }
        worker = job
        job.invokeOnCompletion {
            serviceScope.launch { settleAfterWorker() }
        }
    }

    private suspend fun runTask(queued: DownloadTask) {
        val now = System.currentTimeMillis()
        queue = queue.markRunning(queued.id, now)
        val task = queue.tasks.firstOrNull { it.id == queued.id } ?: return
        publishAndPersist()
        updateNotification(task)

        val outcome = try {
            when (task.kind) {
                TaskKind.FavoriteSync -> favoriteExecutor.execute(task) { progress ->
                    handler.post { applyProgress(task.id, progress) }
                }

                TaskKind.NhentaiDirect -> nhentaiExecutor.execute(task) { progress ->
                    handler.post { applyProgress(task.id, progress) }
                }

                TaskKind.EhentaiDirect -> ehentaiExecutor.execute(task) { progress ->
                    handler.post { applyProgress(task.id, progress) }
                }

                TaskKind.DanbooruImport -> danbooruImportExecutor.execute(task) { progress ->
                    handler.post { applyProgress(task.id, progress) }
                }

                TaskKind.PixivIllust -> pixivExecutor.execute(task) { progress ->
                    handler.post { applyProgress(task.id, progress) }
                }

                else -> TaskExecutionOutcome.Failed(
                    "这个任务类型还没有接入统一队列（${task.kind.name}）",
                )
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            TaskExecutionOutcome.Failed(e.message ?: e.javaClass.simpleName)
        }

        val finishedAt = System.currentTimeMillis()
        queue = when (outcome) {
            TaskExecutionOutcome.Completed -> queue.complete(task.id, finishedAt)
            is TaskExecutionOutcome.Failed -> queue.fail(
                task.id,
                TaskError(outcome.message, outcome.retryable),
                finishedAt,
            )
        }
        publishAndPersist()
        queue.tasks.firstOrNull { it.id == task.id }?.let(::updateNotification)
    }

    private fun applyProgress(id: String, progress: TaskProgress) {
        val task = queue.tasks.firstOrNull { it.id == id } ?: return
        if (task.status != TaskStatus.Running) return
        queue = queue.updateProgress(id, progress, System.currentTimeMillis())
        DownloadQueueBus.publish(queue)
        updateNotification(queue.tasks.first { it.id == id })
    }

    private fun settleAfterWorker() {
        if (destroyed) return
        cleanupCancelledStaging()
        val next = queue.nextRunnable()
        if (!queue.paused && next != null) {
            startWorker()
            return
        }
        if (queue.tasks.none { it.status == TaskStatus.Running }) stopIfIdle()
    }

    /** 只有用户明确取消的任务才清理 staging；失败/暂停保留现场。 */
    private fun cleanupCancelledStaging() {
        queue.tasks
            .filter { it.status == TaskStatus.Cancelled && !it.stagingKey.isNullOrBlank() }
            .forEach { task -> cleanupStagingKey(task.stagingKey!!) }
    }

    private fun cleanupStagingKey(key: String) {
        val stagingRoot = File(AppGraph.libraryRoot(this), ".nexus-staging").canonicalFile
        val dir = File(stagingRoot, key).canonicalFile
        if (dir.parentFile == stagingRoot) {
            runCatching { dir.deleteRecursively() }
        }
    }

    private fun stopIfIdle() {
        if (worker?.isActive == true) return
        releaseWakeLock()
        if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        stopSelf()
    }

    private fun publishAndPersist() {
        DownloadQueueBus.publish(queue)
        persist()
    }

    private fun persist() {
        runCatching { store.save(queue) }.onFailure {
            Log.e(TAG, "无法保存下载队列", it)
        }
    }

    // ------------------------------------------------------------ 通知

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "下载队列",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "收藏同步与待导入下载正在后台运行"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun ensureForeground() {
        if (foregroundStarted) return
        startForeground(
            NOTIFICATION_ID,
            buildNotification(currentDisplayTask()),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        foregroundStarted = true
        acquireWakeLock()
    }

    private fun currentDisplayTask(): DownloadTask? =
        queue.tasks.firstOrNull { it.status == TaskStatus.Running }
            ?: queue.tasks.firstOrNull { it.status == TaskStatus.Queued }
            ?: queue.tasks.firstOrNull { it.status == TaskStatus.Paused }

    private fun updateNotification(task: DownloadTask?) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(task ?: currentDisplayTask()))
    }

    private fun buildNotification(task: DownloadTask?): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = when {
            queue.paused -> "队列已暂停"
            task == null -> "准备下载…"
            task.status == TaskStatus.Paused -> "已暂停"
            task.kind == TaskKind.FavoriteSync ->
                "收藏同步 ${task.progress.done}/${task.progress.total}"
            else -> {
                val waiting = queue.tasks.count {
                    it.status == TaskStatus.Queued && it.id != task.id
                }
                "${task.kind.name} ${task.progress.done}/${task.progress.total}" +
                    if (waiting > 0) " · 另有 $waiting 个排队" else ""
            }
        }
        val progress = task?.progress ?: TaskProgress()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Nexus 下载队列")
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(
                progress.total.coerceAtLeast(1),
                progress.done.coerceIn(0, progress.total),
                progress.total == 0,
            )
            .build()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val manager = getSystemService(PowerManager::class.java)
        @Suppress("WakelockTimeout")
        val lock = manager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "Nexus:DownloadQueue",
        )
        lock.setReferenceCounted(false)
        lock.acquire()
        wakeLock = lock
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun decodeTask(encoded: String?): DownloadTask? {
        if (encoded.isNullOrBlank()) return null
        return runCatching { json.decodeFromString(DownloadTask.serializer(), encoded) }.getOrNull()
    }

    companion object {
        private const val TAG = "DownloadQueue"
        private const val QUEUE_FILE = "download-queue.json"
        private const val LEGACY_FAVORITE_QUEUE = "favorite-sync-queue.json"
        private const val LEGACY_IMPORT_QUEUE = "import-queue.json"
        private const val EXTRA_TASK = "io.github.universalprogressions.nexus.extra.TASK"
        private const val EXTRA_TASK_ID = "io.github.universalprogressions.nexus.extra.TASK_ID"
        private const val ACTION_ENQUEUE = "io.github.universalprogressions.nexus.action.QUEUE_ENQUEUE"
        private const val ACTION_START = "io.github.universalprogressions.nexus.action.QUEUE_START"
        private const val ACTION_PAUSE_TASK = "io.github.universalprogressions.nexus.action.QUEUE_PAUSE_TASK"
        private const val ACTION_RESUME_TASK = "io.github.universalprogressions.nexus.action.QUEUE_RESUME_TASK"
        private const val ACTION_CANCEL_TASK = "io.github.universalprogressions.nexus.action.QUEUE_CANCEL_TASK"
        private const val ACTION_RETRY_TASK = "io.github.universalprogressions.nexus.action.QUEUE_RETRY_TASK"
        private const val ACTION_REMOVE_TASK = "io.github.universalprogressions.nexus.action.QUEUE_REMOVE_TASK"
        private const val ACTION_PAUSE_ALL = "io.github.universalprogressions.nexus.action.QUEUE_PAUSE_ALL"
        private const val ACTION_RESUME_ALL = "io.github.universalprogressions.nexus.action.QUEUE_RESUME_ALL"
        private const val CHANNEL_ID = "download_queue"
        private const val NOTIFICATION_ID = 0x4e59

        private val json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        fun enqueue(context: Context, task: DownloadTask) {
            val intent = Intent(context, DownloadQueueService::class.java)
                .setAction(ACTION_ENQUEUE)
                .putExtra(EXTRA_TASK, json.encodeToString(DownloadTask.serializer(), task))
            start(context, intent)
        }

        /**
         * Activity 冷启动时调用：有持久化任务或旧队列文件才启动服务，
         * 用来迁移旧队列、恢复被杀进程中断的 Running→Queued 任务。
         */
        fun resumePending(context: Context) {
            val files = context.filesDir
            val hasQueue = File(files, QUEUE_FILE).isFile ||
                File(files, LEGACY_FAVORITE_QUEUE).isFile ||
                File(files, LEGACY_IMPORT_QUEUE).isFile
            if (!hasQueue) return
            start(context, Intent(context, DownloadQueueService::class.java).setAction(ACTION_START))
        }

        fun enqueueFavorite(
            context: Context,
            favoriteId: String,
            now: Long = System.currentTimeMillis(),
        ) {
            enqueue(context, TaskPayloads.favoriteTask(favoriteId, now))
        }

        fun enqueueNhentaiDirect(
            context: Context,
            url: String,
            now: Long = System.currentTimeMillis(),
        ) {
            enqueue(context, TaskPayloads.nhentaiDirectTask(url, now))
        }

        fun enqueueEhentaiDirect(
            context: Context,
            url: String,
            now: Long = System.currentTimeMillis(),
        ) {
            enqueue(context, TaskPayloads.ehentaiDirectTask(url, now))
        }

        /**
         * 单个 Pixiv illust 入队。本地已有该作品时执行器会走“检查更新”路径；
         * forceFullCheck 仅对已有 Work 生效。
         */
        fun enqueuePixiv(
            context: Context,
            url: String,
            forceFullCheck: Boolean = false,
            now: Long = System.currentTimeMillis(),
        ) {
            enqueue(context, TaskPayloads.pixivTask(url, forceFullCheck, now))
        }

        fun pauseTask(context: Context, taskId: String) = send(context, ACTION_PAUSE_TASK, taskId)

        fun resumeTask(context: Context, taskId: String) = send(context, ACTION_RESUME_TASK, taskId)

        fun cancelTask(context: Context, taskId: String) = send(context, ACTION_CANCEL_TASK, taskId)

        fun retryTask(context: Context, taskId: String) = send(context, ACTION_RETRY_TASK, taskId)

        fun removeTask(context: Context, taskId: String) = send(context, ACTION_REMOVE_TASK, taskId)

        fun pauseAll(context: Context) = send(context, ACTION_PAUSE_ALL)

        fun resumeAll(context: Context) = send(context, ACTION_RESUME_ALL)

        private fun send(context: Context, action: String, taskId: String? = null) {
            val intent = Intent(context, DownloadQueueService::class.java)
                .setAction(action)
            if (taskId != null) intent.putExtra(EXTRA_TASK_ID, taskId)
            start(context, intent)
        }

        private fun start(context: Context, intent: Intent) {
            // 用户从可见 Activity 入队/操作；服务内部只通过 startForegroundService
            // 启动，不直接碰应用私有队列文件。
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }
    }
}
