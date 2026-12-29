// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
package com.mcnaveen.watchrelay.data

data class AppSettings(
    val bridgeEnabled: Boolean = false,
    val pairingCode: String = "",
    val forwardAllApps: Boolean = false,
    val selectedPackages: Set<String> = defaults,
    val includeAppName: Boolean = true,
    val forwardOngoing: Boolean = false,
    val dedupeSeconds: Int = 8,

    val music: Boolean = true,
    val callState: Boolean = false,
    val privatePreview: Boolean = false,
    val relayTopic: String = "",
    val relayEnabled: Boolean = false,
) {
    val activeAppsSummary: String
        get() = if (forwardAllApps) "모든 앱" else "선택한 앱 ${selectedPackages.size}개"

    companion object {
        val phoneApps = setOf("com.samsung.android.dialer", "com.google.android.dialer",
            "com.samsung.android.incallui", "com.android.incallui", "com.android.phone", "com.android.server.telecom")
        val defaults = phoneApps + setOf("com.kakao.talk", "com.samsung.android.messaging", "com.google.android.apps.messaging")
    }
}

data class RelayMessage(
    val id: String,
    val app: String,
    val title: String,
    val text: String,
    val timestamp: Long,
    val priority: Int = 3,
    val source: String = "test",
    val kind: String = "alert",
)

data class LogEntry(
    val id: Long = System.currentTimeMillis(),
    val timestamp: Long = System.currentTimeMillis(),
    val title: String,
    val message: String,
    val appLabel: String?,
    val ok: Boolean,
    val detail: String,
)

data class BridgeState(
    val running: Boolean = false,
    val bluetoothEnabled: Boolean = false,
    val advertising: Boolean = false,
    val watchConnected: Boolean = false,
    val watchName: String? = null,
    val error: String? = null,
)
