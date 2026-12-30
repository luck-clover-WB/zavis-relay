// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
package com.mcnaveen.watchrelay

import com.mcnaveen.watchrelay.data.BridgeState
import com.mcnaveen.watchrelay.data.LinkIssue
import com.mcnaveen.watchrelay.widget.widgetStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetStatusTest {
    private val connected = BridgeState(running = true, bluetoothEnabled = true, watchConnected = true, watchName = "My Watch")

    @Test
    fun connectedShowsWatchName() {
        val status = widgetStatus(enabled = true, hasPermission = true, bridge = connected)
        assertEquals("워치 연결됨", status.title)
        assertEquals("My Watch", status.detail)
        assertTrue(status.on && status.connected)
    }

    @Test
    fun offWinsOverStaleConnection() {
        val status = widgetStatus(enabled = false, hasPermission = true, bridge = connected)
        assertEquals("연결 꺼짐", status.title)
        assertFalse(status.on || status.connected)
    }

    @Test
    fun recoveryOverridesAnOldConnectedFlag() {
        for (problem in LinkIssue.entries) {
            val state = widgetStatus(true, true, connected.copy(issue = problem))
            assertEquals(problem.title, state.title)
            assertTrue(state.on)
            assertFalse(state.connected)
        }
    }

    @Test
    fun problemsAreNamed() {
        fun title(permission: Boolean, bridge: BridgeState) = widgetStatus(true, permission, bridge).title
        assertEquals("권한 필요", title(false, BridgeState()))
        assertEquals("블루투스 꺼짐", title(true, BridgeState(running = true, error = "x")))
        assertEquals("연결 확인 필요", title(true, BridgeState(running = true, bluetoothEnabled = true, error = "x")))
        assertEquals("워치 찾는 중", title(true, BridgeState(running = true, bluetoothEnabled = true)))
    }
}
