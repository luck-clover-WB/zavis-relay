// ZAVIS Relay · 2026-12-30 · AGPL-3.0
package com.mcnaveen.watchrelay.ble

import com.mcnaveen.watchrelay.data.AppSettings
import com.mcnaveen.watchrelay.data.RelayMessage
import com.mcnaveen.watchrelay.delivery.RelaySession

/** All deadlines are elapsed-realtime values. Nothing survives bridge shutdown. */
internal class DeliveryPolicy(
    val message: RelayMessage,
    private val original: AppSettings,
    start: Long,
) {
    private val ordinary = message.kind == "alert" && message.source !in AppSettings.phoneApps && !original.relayEnabled
    val expires = start + when {
        message.kind == "ring" -> 2_600L
        ordinary -> 15_000L
        else -> 5_500L
    }
    val firstCheck get() = if (ordinary) 3_000L else Long.MAX_VALUE
    var retried = false
        private set
    var held = false
        private set
    var resumed = false
        private set

    // Per-session evidence prevents a timeout on an old message from resetting a newer connection.
    private val attempts = mutableMapOf<RelaySession, Long>()
    fun sent(session: RelaySession, proof: Long) {
        attempts.putIfAbsent(session, proof)
    }
    fun accepts(session: RelaySession) = session in attempts
    fun unanswered(session: RelaySession?, proof: Long) = session != null && attempts[session] == proof
    val started get() = attempts.isNotEmpty()

    fun allowed(current: AppSettings, now: Long): Boolean {
        if (now >= expires || !current.bridgeEnabled || current.pairingCode != original.pairingCode) return false
        if (held && current.relayEnabled) return false
        if (message.source == "test") return true
        if (message.source == "phone-state") return current.callState
        if (current.privatePreview && !original.privatePreview) return false
        if (!current.includeAppName && original.includeAppName) return false
        if (!current.forwardOngoing && original.forwardOngoing) return false
        return current.forwardAllApps || message.source in current.selectedPackages
    }

    /** Never replay a possibly delivered notification into another Watch LinkSession. */
    fun hold(current: AppSettings, now: Long): Boolean {
        if (!ordinary || started || !allowed(current, now) || current.relayEnabled) return false
        held = true
        return true
    }

    fun queued() {
        if (held) resumed = true
        held = false
    }

    /** The old watch app deduplicates a repeated id only for the lifetime of that exact session. */
    fun retry(session: RelaySession?, proof: Long, current: AppSettings, now: Long): Boolean {
        if (!ordinary || retried || current.relayEnabled || !allowed(current, now) ||
            expires - now < 2_000L || attempts.size != 1 || !unanswered(session, proof)) return false
        retried = true
        return true
    }
}

/** Back off after resetting a silent radio link. Manual recovery is still available. */
internal class RecoveryGate {
    private var nextAuto = 0L
    fun remaining(now: Long) = (nextAuto - now).coerceAtLeast(0L)

    fun allow(now: Long, manual: Boolean): Boolean {
        if (!manual && now < nextAuto) return false
        nextAuto = now + 60_000L
        return true
    }
}
