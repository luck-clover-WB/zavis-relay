// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
package com.mcnaveen.watchrelay.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.mcnaveen.watchrelay.R
import com.mcnaveen.watchrelay.WatchRelayApp
import com.mcnaveen.watchrelay.ble.BleBridgeService
import com.mcnaveen.watchrelay.ble.BridgeManager
import com.mcnaveen.watchrelay.data.BridgeState
import com.mcnaveen.watchrelay.ui.MainActivity
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** What the widget shows. The titles match the status on the Home screen. */
data class WidgetStatus(val title: String, val detail: String?, val on: Boolean, val connected: Boolean = false)

fun widgetStatus(enabled: Boolean, hasPermission: Boolean, bridge: BridgeState): WidgetStatus = when {
    !enabled -> WidgetStatus("연결 꺼짐", null, on = false)
    !hasPermission -> WidgetStatus("권한 필요", "눌러서 열기", on = false)
    bridge.running && !bridge.bluetoothEnabled -> WidgetStatus("블루투스 꺼짐", null, on = true)
    bridge.issue != null -> WidgetStatus(bridge.issue.title, "눌러서 열기", on = true)
    bridge.watchConnected -> WidgetStatus("워치 연결됨", bridge.watchName ?: "Apple Watch", on = true, connected = true)
    bridge.error != null -> WidgetStatus("연결 확인 필요", "눌러서 열기", on = true)
    else -> WidgetStatus("워치 찾는 중", null, on = true)
}

/** Home screen widget: shows the link status and turns the bridge on or off. */
class BridgeWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        manager.updateAppWidget(ids, render(context, currentStatus(context)))
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SET_BRIDGE) {
            super.onReceive(context, intent)
            return
        }
        val settings = (context.applicationContext as WatchRelayApp).container.settingsRepository
        if (!intent.getBooleanExtra(EXTRA_ON, false)) {
            settings.update { it.copy(bridgeEnabled = false) }
            BleBridgeService.stop(context)
        } else if (BridgeManager.hasAllRuntimePermissions(context)) {
            settings.ensurePairingCode()
            settings.update { it.copy(bridgeEnabled = true) }
            BleBridgeService.start(context)
        }
        // Also covers a permission that was removed after the last draw.
        refresh(context, currentStatus(context))
    }

    companion object {
        private const val ACTION_SET_BRIDGE = "com.mcnaveen.watchrelay.action.SET_BRIDGE"
        private const val EXTRA_ON = "on"

        /** Redraws placed widgets whenever the status changes. Runs as long as the process does. */
        suspend fun keepUpdated(context: Context) {
            val container = (context.applicationContext as WatchRelayApp).container
            combine(container.settingsRepository.settings, container.bridgeStateRepository.state) { settings, bridge ->
                widgetStatus(settings.bridgeEnabled, BridgeManager.hasAllRuntimePermissions(context), bridge)
            }.distinctUntilChanged().collectLatest { refresh(context, it) }
        }

        private fun refresh(context: Context, status: WidgetStatus) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, BridgeWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, render(context, status))
        }

        private fun currentStatus(context: Context): WidgetStatus {
            val container = (context.applicationContext as WatchRelayApp).container
            return widgetStatus(
                container.settingsRepository.settings.value.bridgeEnabled,
                BridgeManager.hasAllRuntimePermissions(context),
                container.bridgeStateRepository.state.value,
            )
        }

        private fun render(context: Context, status: WidgetStatus): RemoteViews {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val openApp = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), flags)
            // The target state travels in the intent, so a double tap cannot flip it back.
            val setBridge = PendingIntent.getBroadcast(
                context,
                if (status.on) 1 else 2,
                Intent(context, BridgeWidget::class.java)
                    .setAction(ACTION_SET_BRIDGE)
                    .putExtra(EXTRA_ON, !status.on),
                flags,
            )
            // Only an activity can ask for a permission.
            val canToggle = status.on || BridgeManager.hasAllRuntimePermissions(context)
            return RemoteViews(context.packageName, R.layout.widget_bridge).apply {
                setTextViewText(R.id.widget_title, status.title)
                setTextViewText(R.id.widget_detail, status.detail)
                setViewVisibility(R.id.widget_detail, if (status.detail == null) View.GONE else View.VISIBLE)
                setImageViewResource(
                    R.id.widget_icon,
                    if (status.connected) R.drawable.ic_widget_watch_connected else R.drawable.ic_widget_watch,
                )
                setImageViewResource(
                    R.id.widget_switch,
                    if (status.on) R.drawable.ic_widget_switch_on else R.drawable.ic_widget_switch_off,
                )
                setContentDescription(
                    R.id.widget_switch,
                    if (status.on) "워치 연결 끄기" else "워치 연결 켜기",
                )
                setOnClickPendingIntent(android.R.id.background, openApp)
                setOnClickPendingIntent(R.id.widget_switch, if (canToggle) setBridge else openApp)
            }
        }
    }
}
