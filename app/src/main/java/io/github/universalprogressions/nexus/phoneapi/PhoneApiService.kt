package io.github.universalprogressions.nexus.phoneapi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.MainActivity
import io.github.universalprogressions.nexus.R
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 让设置页的开关知道服务是否在运行；只在主进程使用。 */
object PhoneApiState {
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    internal fun setRunning(value: Boolean) {
        _running.value = value
    }
}

/**
 * 电脑访问用的本地只读 API 前台服务。
 *
 * 服务只监听 127.0.0.1:8720，不监听局域网；PC 侧由 `adb forward` 把本机端口
 * 转发到这里。用户可在「存储」页随时关闭；关闭后端口立即释放。
 */
class PhoneApiService : Service() {

    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        ensureForeground()
        if (server == null) {
            runCatching { startPhoneApiServer(AppGraph.database(this)) }
                .onSuccess {
                    server = it
                    PhoneApiState.setRunning(true)
                }
                .onFailure { error ->
                    Log.e(TAG, "Phone API failed to start", error)
                    PhoneApiState.setRunning(false)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        PhoneApiState.setRunning(false)
        val current = server
        server = null
        if (current != null) {
            runCatching { current.stop(gracePeriodMillis = 100, timeoutMillis = 1000) }
                .onFailure { error -> Log.w(TAG, "Phone API stop failed", error) }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "电脑访问 API",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Nexus Companion 通过 USB ADB 只读访问本机库"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun ensureForeground() {
        startForeground(
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Nexus 电脑访问 API")
            .setContentText("127.0.0.1:$PHONE_API_PORT · 仅 USB ADB 转发可访问")
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val TAG = "PhoneApiService"
        private const val CHANNEL_ID = "phone_api"
        private const val NOTIFICATION_ID = 8720
        private const val ACTION_STOP = "io.github.universalprogressions.nexus.action.STOP_PHONE_API"

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, PhoneApiService::class.java),
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PhoneApiService::class.java))
        }
    }
}
