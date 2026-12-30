// ZAVIS Relay · 2026-12-30 · AGPL-3.0
package com.mcnaveen.watchrelay

import com.mcnaveen.watchrelay.ble.DeliveryPolicy
import com.mcnaveen.watchrelay.ble.RecoveryGate
import com.mcnaveen.watchrelay.data.AppSettings
import com.mcnaveen.watchrelay.data.RelayMessage
import com.mcnaveen.watchrelay.delivery.RelaySession
import org.junit.Assert.*
import org.junit.Test

class DeliveryPolicyTest {
    private val settings = AppSettings(bridgeEnabled = true, pairingCode = "ABCD2345")
    private val alert = RelayMessage("a", "app", "title", "body", 0, source = "com.kakao.talk")
    private val session = RelaySession()
    private fun policy(message: RelayMessage = alert, original: AppSettings = settings) =
        DeliveryPolicy(message, original, 100L)

    @Test fun onlyUnsentAlertsCanWaitWithoutExtendingTheDeadline() {
        for (msg in listOf(alert, alert.copy(source = "test"))) {
            val p = policy(msg)
            assertTrue(p.hold(settings, 100))
            assertTrue(p.held)
            p.queued()
            assertTrue(p.resumed)
            assertFalse(p.held)
            assertTrue(p.hold(settings, 15_099))
            assertFalse(p.hold(settings, 15_100))
            assertFalse(p.allowed(settings, 15_100))
            assertEquals(15_100L, p.expires)
            p.queued()
            p.sent(session, 1)
            assertFalse(p.hold(settings, 15_099))
        }
    }

    @Test fun retryIsOnceAndOnlyOnTheOriginalSilentSession() {
        val p = policy()
        assertFalse(p.retry(session, 1, settings, 3000))
        p.sent(session, 1)
        assertFalse(p.retry(null, 1, settings, 3100))
        assertFalse(p.retry(RelaySession(session.challenge), 1, settings, 3100))
        assertFalse(p.retry(session, 2, settings, 3100))
        assertFalse(p.retry(session, 1, settings.copy(relayEnabled = true), 3100))
        assertTrue(p.retry(session, 1, settings, 3100))
        assertFalse(p.retry(session, 1, settings, 6200))
        assertTrue(p.accepts(session))
        assertFalse(p.accepts(RelaySession()))
        assertTrue(p.retried)
    }

    @Test fun freshEvidenceAndMultipleTargetsPreventStaleRecovery() {
        val p = policy()
        p.sent(session, 3)
        p.sent(session, 4)
        assertFalse(p.unanswered(session, 4))
        assertFalse(p.unanswered(null, 3))
        assertFalse(p.unanswered(RelaySession(), 3))
        val second = RelaySession()
        p.sent(second, 1)
        assertTrue(p.accepts(second))
        assertFalse(p.retry(session, 3, settings, 3100))
        assertFalse(p.retry(second, 1, settings, 3100))
    }

    @Test fun avoidLastMomentRetry() {
        val p = policy()
        p.sent(session, 1)
        assertFalse(p.retry(session, 1, settings, 13_101))
        assertFalse(p.retry(session, 1, settings, 15_101))
    }

    @Test fun heldDataRespectsKeyPrivacySelectionAndStop() {
        val p = policy()
        assertTrue(p.hold(settings, 100))
        for (changed in listOf(
            settings.copy(bridgeEnabled = false),
            settings.copy(pairingCode = "WXYZ2345"),
            settings.copy(privatePreview = true),
            settings.copy(includeAppName = false),
            settings.copy(relayEnabled = true),
            settings.copy(selectedPackages = emptySet()),
        )) {
            assertFalse(p.allowed(changed, 200))
        }
        assertFalse(policy(original = settings.copy(forwardOngoing = true)).allowed(settings, 200))
        assertTrue(p.allowed(settings.copy(music = false), 200))
        assertTrue(policy(alert.copy(source = "test")).allowed(settings.copy(selectedPackages = emptySet()), 200))
    }

    @Test fun callsAndBackupModeKeepTheirOwnDeadlineAndNeverReplay() {
        val backup = settings.copy(relayEnabled = true)
        val ring = policy(alert.copy(kind = "ring"))
        assertEquals(2700L, ring.expires)
        for (p in listOf(ring, policy(alert.copy(kind = "missed")), policy(alert.copy(source = "com.android.phone")),
            policy(original = backup))) {
            if (p !== ring) assertEquals(5600L, p.expires)
            assertFalse(p.hold(settings, 100))
            assertFalse(p.hold(backup, 100))
            p.sent(session, 1)
            assertFalse(p.retry(session, 1, settings, 200))
            assertEquals(Long.MAX_VALUE, p.firstCheck)
        }
    }

    @Test fun manualRecoveryRemainsAvailableDuringAutomaticBackoff() {
        val gate = RecoveryGate()
        assertTrue(gate.allow(0, false))
        assertFalse(gate.allow(59_999, false))
        assertEquals(1L, gate.remaining(59_999))
        assertTrue(gate.allow(60_000, false))
        assertTrue(gate.allow(60_001, true))
        assertFalse(gate.allow(120_000, false))
        assertTrue(gate.allow(120_001, false))
    }
}
