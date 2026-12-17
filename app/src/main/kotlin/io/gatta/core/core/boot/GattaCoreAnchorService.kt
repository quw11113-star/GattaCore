package io.gatta.core.core.boot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import io.gatta.core.ui.MainActivity
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** User-space process anchor; never injects into Android system processes or the kernel. */
class GattaCoreAnchorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeatJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        writeHeartbeat("created")
        heartbeatJob = scope.launch {
            while (isActive) {
                writeHeartbeat("alive")
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        writeHeartbeat(intent?.getStringExtra(EXTRA_REASON) ?: "start")
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        heartbeatJob?.cancel()
        writeHeartbeat("stopped")
        scope.cancel()
        super.onDestroy()
    }

    private fun writeHeartbeat(state: String) {
        val directory = File(filesDir, "gatta-core/boot").apply { mkdirs() }
        val target = File(directory, "heartbeat")
        val temporary = File(directory, "heartbeat.tmp")
        val payload = buildString {
            append("state=").append(state).append('\n')
            append("pid=").append(android.os.Process.myPid()).append('\n')
            append("elapsedRealtime=").append(SystemClock.elapsedRealtime()).append('\n')
            append("wallClock=").append(System.currentTimeMillis()).append('\n')
        }
        runCatching {
            temporary.writeText(payload, Charsets.UTF_8)
            if (!temporary.renameTo(target)) {
                target.writeText(payload, Charsets.UTF_8)
                temporary.delete()
            }
        }
    }

    private fun createNotificationChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Gatta Core", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Keeps Gatta Core available after device startup"
                setShowBadge(false)
            },
        )
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(applicationInfo.icon)
            .setContentTitle("Gatta Core")
            .setContentText("开机守护已运行")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        const val ACTION_WAKE = "io.gatta.core.action.GATTA_CORE_WAKE"
        const val EXTRA_REASON = "reason"
        private const val CHANNEL_ID = "gatta_core_anchor"
        private const val NOTIFICATION_ID = 0x434C41
        private const val HEARTBEAT_INTERVAL_MS = 30_000L

        fun start(context: Context, reason: String) {
            context.startForegroundService(
                Intent(context, GattaCoreAnchorService::class.java)
                    .setAction(ACTION_WAKE)
                    .putExtra(EXTRA_REASON, reason.take(80)),
            )
        }
    }
}