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

enum class LinkIssue(val title: String, val detail: String) {
    RETRYING("워치 응답 지연", "같은 알림의 수신을 한 번 더 확인하고 있습니다."),
    RECOVERING("재연결 중", "연결 코드를 유지한 채 블루투스 연결을 다시 시도합니다."),
    SILENT("워치 응답 없음", "워치에서 ZAVIS Relay를 열고 다시 연결하세요."),
    LOST("워치 연결 끊김", "워치를 가까이 두고 ZAVIS Relay를 열어 주세요."),
}

data class BridgeState(
    val running: Boolean = false,
    val bluetoothEnabled: Boolean = false,
    val advertising: Boolean = false,
    val watchConnected: Boolean = false,
    val watchName: String? = null,
    val issue: LinkIssue? = null,
    val heldAlerts: Int = 0,
    val lastReceiptAt: Long? = null,
    val error: String? = null,
)
