package io.github.universalprogressions.nexus.favorites

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.MainActivity
import io.github.universalprogressions.nexus.R
import io.github.universalprogressions.nexus.account.DanbooruAccountStore
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.DanbooruPostImporter
import io.github.universalprogressions.nexus.importer.DanbooruTreeImporter
import io.github.universalprogressions.nexus.importer.favorites.FavoriteStore
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/**
 * 收藏同步的前台服务。
 *
 * 用户点「开始同步 / 检查更新」后由 Activity 启动；服务负责：
 * - 通知栏显示同步进度；
 * - 把已排队的收藏写入私有文件，进程被杀后 START_STICKY 重建并继续；
 * - 串行调用 [FavoriteSyncEngine]；中断时已下载文件会由下次同步去重跳过，
 *   未完成的游标不会推进。
 *
 * 这里的队列只记录待同步的 favorite id；真正的权威状态（游标、失败项）
 * 仍然在 `favorites/<id>/meta.json`。
 */
class FavoriteSyncService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue = ArrayDeque<String>()
    private lateinit var queueStore: FavoriteSyncQueueStore
    private lateinit var engine: FavoriteSyncEngine
    private var worker: Job? = null
    private var foregroundStarted = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        // Service 可能在 Activity 已被杀后由系统重启；凭据缓存必须在这里恢复。
        DanbooruAccountStore.initialize(applicationContext)
        queueStore = FavoriteSyncQueueStore(File(filesDir, QUEUE_FILE))
        queue.addAll(queueStore.load())
        engine = createEngine()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(EXTRA_FAVORITE_ID)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (id != null && id !in queue) {
            queue.addLast(id)
            queueStore.save(queue.toList())
        }

        // startForegroundService 要求 5 秒内调用 startForeground；先做这一步，
        // 再去访问磁盘/网络。
        ensureForeground()
        if (queue.isEmpty()) {
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startWorker()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        worker?.cancel()
        worker = null
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun createEngine(): FavoriteSyncEngine {
        val root = AppGraph.libraryRoot(this)
        val database = AppGraph.database(this)
        val client = AppGraph.danbooruClient()
        return FavoriteSyncEngine(
            store = FavoriteStore(root),
            client = client,
            treeImporter = DanbooruTreeImporter(database),
            writer = DanbooruLibraryWriter(Sha256Hasher()),
            postImporter = DanbooruPostImporter(
                database = database,
                deviceId = AppGraph.DEVICE_ID,
                rootId = AppGraph.ROOT_ID,
            ),
            root = root,
        )
    }

    private fun startWorker() {
        if (worker?.isActive == true) return
        worker = serviceScope.launch {
            while (queue.isNotEmpty()) {
                val id = queue.first()
                FavoriteSyncBus.set(id, FavoriteSyncStatus(running = true))
                updateNotification(FavoriteSyncProgress())

                val report = runCatching {
                    engine.sync(id) { progress ->
                        FavoriteSyncBus.update(id) { old ->
                            old.copy(
                                running = true,
                                fetched = progress.fetched,
                                total = progress.total,
                                done = progress.done,
                                downloaded = progress.downloaded,
                                failed = progress.failed,
                                error = null,
                            )
                        }
                        updateNotification(progress)
                    }
                }.getOrElse { error ->
                    FavoriteSyncReport(
                        favoriteId = id,
                        error = "同步异常：${error.message ?: error.javaClass.simpleName}",
                    )
                }

                FavoriteSyncBus.update(id) { old ->
                    old.copy(
                        running = false,
                        fetched = report.fetched,
                        total = report.total,
                        done = report.done,
                        downloaded = report.downloaded,
                        failed = report.failedPostIds.size,
                        error = report.error,
                    )
                }
                queue.removeFirst()
                queueStore.save(queue.toList())
            }
            worker = null
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    // ------------------------------------------------------------ 通知

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "收藏同步",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "保存的 Danbooru 查询正在后台同步"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun ensureForeground() {
        if (foregroundStarted) return
        startForeground(
            NOTIFICATION_ID,
            buildNotification(FavoriteSyncProgress()),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        foregroundStarted = true
        acquireWakeLock()
    }

    private fun updateNotification(progress: FavoriteSyncProgress) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(progress))
    }

    private fun buildNotification(progress: FavoriteSyncProgress): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = when {
            progress.total == 0 -> "正在读取匹配结果…"
            else -> "正在同步 ${progress.done}/${progress.total}（已下载 ${progress.downloaded}）"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Nexus 收藏同步")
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

    /**
     * 前台服务只提高进程优先级，锁屏后 CPU 仍会休眠；下载需要显式持有的
     * PARTIAL_WAKE_LOCK。只在有任务期间持有，结束/销毁时释放。
     */
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val manager = getSystemService(PowerManager::class.java)
        @Suppress("WakelockTimeout")
        val lock = manager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "Nexus:FavoriteSync",
        )
        lock.setReferenceCounted(false)
        lock.acquire()
        wakeLock = lock
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    companion object {
        const val EXTRA_FAVORITE_ID =
            "io.github.universalprogressions.nexus.extra.FAVORITE_ID"
        private const val CHANNEL_ID = "favorite_sync"
        private const val NOTIFICATION_ID = 0x4e58
        private const val QUEUE_FILE = "favorite-sync-queue.json"

        /** 从 Activity（用户点击）启动；必须在应用处于前台/有可见 Activity 时调用。 */
        fun start(context: Context, favoriteId: String) {
            val intent = Intent(context, FavoriteSyncService::class.java)
                .putExtra(EXTRA_FAVORITE_ID, favoriteId)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }
    }
}
