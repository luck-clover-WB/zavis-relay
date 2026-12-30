// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
package com.mcnaveen.watchrelay.ble

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mcnaveen.watchrelay.R
import com.mcnaveen.watchrelay.WatchRelayApp
import com.mcnaveen.watchrelay.data.BridgeState
import com.mcnaveen.watchrelay.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the process alive while the bridge is on so the GATT server keeps
 * advertising and the notification listener can reach it.
 */
class BleBridgeService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val container get() = (application as WatchRelayApp).container

    override fun onCreate() {
        super.onCreate()
        createChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(container.bridgeStateRepository.state.value),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            },
        )
        val phone = com.mcnaveen.watchrelay.service.RingMonitor(this, container)
        scope.launch {
            try {
                container.settingsRepository.settings.collect { phone.configure(it.bridgeEnabled && it.callState) }
            } finally { phone.configure(false) }
        }
        scope.launch {
            container.bridgeStateRepository.state.collect { state ->
                postNotification(state)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        container.bridgeManager.start()
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        container.bridgeManager.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "워치 연결",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "워치 연결 중에 표시됩니다."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(state: BridgeState): Notification {
        val title = when {
            state.issue != null -> state.issue.title
            state.watchConnected -> "워치 연결됨"
            state.error != null -> "연결을 확인하세요"
            else -> "Apple Watch 대기 중"
        }
        val text = when {
            state.issue != null -> state.issue.detail
            state.watchConnected -> "${state.watchName ?: "Apple Watch"}에 블루투스로 전달합니다."
            state.error != null -> state.error ?: ""
            else -> "워치에서 ZAVIS Relay를 열어 주세요."
        }
        val pending = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_watch)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun postNotification(state: BridgeState) {
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification(state))
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS not granted; the foreground-service notification still exists in the task manager.
        }
    }

    companion object {
        const val CHANNEL_ID = "bridge"
        const val NOTIFICATION_ID = 42
        private const val ACTION_STOP = "com.mcnaveen.watchrelay.action.STOP"

        fun start(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, Intent(context, BleBridgeService::class.java))
            true
        } catch (_: Exception) {
            false
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, BleBridgeService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
