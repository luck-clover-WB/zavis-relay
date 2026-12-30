// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
package com.mcnaveen.watchrelay.service

import android.app.Notification
import com.mcnaveen.watchrelay.delivery.AlertPolicy
import com.mcnaveen.watchrelay.data.AppSettings
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.mcnaveen.watchrelay.WatchRelayApp
import com.mcnaveen.watchrelay.data.RelayMessage
import com.mcnaveen.watchrelay.delivery.DedupeCache
import com.mcnaveen.watchrelay.delivery.ForwardFilter
import com.mcnaveen.watchrelay.delivery.NotificationComposer
import java.util.UUID

/**
 * Bound by the system once the user grants notification access. Matching notifications
 * are encrypted and handed to the BLE bridge, which delivers them to the watch app.
 */
class WatchRelayListener : NotificationListenerService() {

    private val dedupe = DedupeCache()
    private val labelCache = HashMap<String, String>()

    private val container get() = (application as WatchRelayApp).container

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val notification = sbn.notification ?: return
        val pkg = sbn.packageName ?: return
        val settings = container.settingsRepository.settings.value
        if (!settings.bridgeEnabled) return
        if (!container.bridgeStateRepository.state.value.running) return

        // Don't even extract private content for an excluded package.
        if (pkg == packageName || (!settings.forwardAllApps && pkg !in settings.selectedPackages)) return
        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        val text = sequenceOf(
            Notification.EXTRA_BIG_TEXT,
            Notification.EXTRA_TEXT,
            Notification.EXTRA_SUMMARY_TEXT,
            Notification.EXTRA_SUB_TEXT,
        ).mapNotNull { key -> extras.getCharSequence(key)?.toString()?.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()

        val phone = pkg in AppSettings.phoneApps
        val kind = AlertPolicy.kind(notification.category == Notification.CATEGORY_CALL,
            notification.category == "missed_call", notification.fullScreenIntent != null,
            if (android.os.Build.VERSION.SDK_INT >= 34) extras.getInt(Notification.EXTRA_CALL_TYPE, 0) else null,
            title.orEmpty(), text, phone)
        if (kind == "active" && !settings.forwardOngoing) return
        val isIncomingCall = kind == "ring"
        val displayText = text.ifBlank {
            when (kind) {
                "ring" -> "수신 전화"
                "missed" -> "부재중 전화"
                else -> ""
            }
        }

        val candidate = ForwardFilter.Candidate(
            packageName = pkg,
            isGroupSummary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            isOngoing = notification.flags and Notification.FLAG_ONGOING_EVENT != 0,
            title = title,
            text = displayText,
            isIncomingCall = isIncomingCall,
        )
        if (!ForwardFilter.shouldForward(candidate, settings, packageName)) return

        val appLabel = appLabel(pkg)
        val signature = "$kind:${title.orEmpty()}\u0001$text"
        val windowMs = settings.dedupeSeconds.coerceAtLeast(0) * 1000L
        val now = SystemClock.elapsedRealtime()
        if (isIncomingCall && phone) {
            if (!container.ringGate.allow(now)) return
        } else if (dedupe.isDuplicate(sbn.key ?: pkg, signature, now, windowMs)) return
        val composed = NotificationComposer.composeForApp(
            appLabel = appLabel,
            notifTitle = title,
            notifText = displayText,
            includeAppName = settings.includeAppName,
        )
        val priority = NotificationComposer.mapPriority(notification.priority)

        container.bridgeManager.send(
            RelayMessage(
                id = UUID.randomUUID().toString(),
                app = appLabel,
                title = when (kind) {
                    "ring" -> "수신 전화"
                    "missed" -> "부재중 전화"
                    else -> if (settings.privatePreview) appLabel else composed.title.take(100)
                },
                text = when {
                    settings.privatePreview -> AlertPolicy.summary(kind)
                    kind == "ring" || kind == "missed" -> listOfNotNull(title, displayText).distinct().joinToString(" · ").take(160)
                    else -> composed.message.take(480)
                },
                kind = if (kind == "active") "alert" else kind,
                timestamp = System.currentTimeMillis(),
                priority = priority,
                source = pkg,
            ),
            logFailureOnNoWatch = false,
            captured = settings,
        )
    }

    private fun appLabel(pkg: String): String {
        labelCache[pkg]?.let { return it }
        val label = try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString().ifBlank { pkg }
        } catch (_: Exception) {
            pkg
        }
        labelCache[pkg] = label
        return label
    }
}
