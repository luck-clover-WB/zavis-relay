// ZAVIS Relay · 2026-12-29 · new file for the WatchRelay fork · AGPL-3.0
package com.mcnaveen.watchrelay

import com.mcnaveen.watchrelay.data.*
import com.mcnaveen.watchrelay.delivery.*
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import com.mcnaveen.watchrelay.service.PlayerCapabilities
import android.media.session.PlaybackState as Playback

class ZavisTest {
    private fun command(seq: Int, type: String, ref: String = "", session: String = "session") =
        JSONObject().put("session", session).put("seq", seq).put("type", type).put("ref", ref)

    @Test fun sessionAndCommandGates() {
        val link = RelaySession("session")
        assertNull(link.accept(command(1, "play", "x")))
        assertNull(link.accept(command(1, "ready", session = "stale")))
        assertFalse(link.authenticated)
        assertEquals("ready", link.accept(command(1, "ready"))?.name)
        assertTrue(link.authenticated)
        assertNull(link.accept(command(2, "ready")))
        assertNull(link.accept(command(2, "call")))
        assertNull(link.accept(command(2, "next")))
        assertNotNull(link.accept(command(2, "status")))
        for ((i, operation) in listOf("prev", "play", "pause", "next", "quieter", "louder", "ack").withIndex()) {
            val cmd = command(3+i, operation, "target")
            assertEquals(operation, link.accept(cmd)?.name)
            assertNull(link.accept(cmd))
        }
        assertNull(link.accept(command(3, "ack", "old")))
        assertNull(RelaySession("other").accept(command(15, "next", "target")))
    }

    @Test fun koreanCallEvents() {
        fun kind(text: String, style: Int? = null) = AlertPolicy.kind(true, false, false, style, "", text, true)
        assertEquals("ring", kind("수신 전화"))
        assertEquals("ring", kind("전화가 왔습니다"))
        assertEquals("ring", kind("", 1))
        assertEquals("missed", kind("부재중 전화 2통"))
        assertEquals("active", kind("통화 중"))
        assertEquals("active", kind("", 2))
        assertEquals("alert", AlertPolicy.kind(false, false, false, null, "문자", "전화 수신", false))
        assertEquals("missed", AlertPolicy.kind(false, true, false, null, "", "", false))
    }

    @Test fun phoneFallbackDeduplicatesBothArrivalOrders() {
        val gate = RingGate()
        assertFalse(gate.allow(10, fallback = true))
        assertTrue(gate.allow(20))
        gate.state(true, 100)
        assertFalse(gate.allow(950, fallback = true))
        gate.state(false, 1500)
        gate.state(true, 2000)
        assertTrue(gate.allow(2850, fallback = true))
        assertFalse(gate.allow(4000))
        gate.state(false, 4100)
        assertFalse(gate.allow(4900, fallback = true))
    }

    @Test fun defaultsDoNotSendAllAppsOrUseNetwork() {
        val settings = AppSettings(bridgeEnabled = true)
        assertFalse(settings.forwardAllApps)
        assertFalse(settings.relayEnabled)
        assertFalse(settings.callState)
        for (pkg in listOf("com.samsung.android.incallui", "com.kakao.talk", "com.google.android.apps.messaging")) {
            assertTrue(pkg in settings.selectedPackages)
        }
        assertFalse("com.bank" in settings.selectedPackages)
    }

    @Test fun optionalBackupIsCategoryOnly() {
        val topic = AlertPolicy.topic()
        val privateText = "010-private-content-1234"
        val request: Request = BackupRelay.request(topic, privateText)
        assertEquals("ntfy.sh", request.url.host)
        assertTrue(request.isHttps)
        val body = Buffer()
        request.body!!.writeTo(body)
        assertFalse(body.readUtf8().contains(privateText))
        assertFalse(request.headers.toString().contains(privateText))
        assertEquals("5", BackupRelay.request(topic,"ring").header("Priority"))
        assertTrue(runCatching { BackupRelay.request("../topic", "ring") }.isFailure)
        assertNotEquals(topic, AlertPolicy.topic())
    }

    @Test fun sessionOnWireAndBoundedChunks() {
        val m = RelayMessage("id", "문자", "테스트", "안녕하세요".repeat(80), 12, kind = "ring")
        val bytes = Wire.encodeMessage(m, "link")
        val decoded = JSONObject(String(bytes, Charsets.UTF_8))
        assertEquals("link", decoded.getString("session"))
        assertEquals("ring", decoded.getString("kind"))
        assertEquals(m.text, decoded.getString("text"))
        val rx = Wire.Reassembler()
        assertNull(rx.accept(byteArrayOf(2,1)))
        assertNull(rx.accept(ByteArray(513)))
        val key = Crypto.deriveKey("ABCD2345")
        val frames = Wire.frame(Crypto.seal(bytes, key), 514)
        assertTrue(frames.all { it.size <= 512 })
        val data = frames.mapNotNull(rx::accept).single()
        assertArrayEquals(bytes, Crypto.open(data, key))
    }

    @Test fun playbackActionsFollowCapabilitiesAndVolumeSupport() {
        val flags = Playback.ACTION_PLAY or Playback.ACTION_PAUSE or Playback.ACTION_SKIP_TO_PREVIOUS or
            Playback.ACTION_SKIP_TO_NEXT or Playback.ACTION_PLAY_PAUSE
        val paused = PlayerCapabilities(false, flags, true)
        assertEquals(listOf("prev","play","next","quieter","louder"), paused.actions)
        assertFalse(paused.needsMediaKey("play"))
        val playing = PlayerCapabilities(true, flags, false)
        assertEquals(listOf("prev","pause","next"), playing.actions)
        assertFalse(playing.needsMediaKey("pause"))
        assertTrue(PlayerCapabilities(false, 0, false).actions.isEmpty())
    }

    @Test fun toggleOnlyPlayersUseSessionMediaKey() {
        val flags = Playback.ACTION_PLAY_PAUSE
        val paused = PlayerCapabilities(false, flags, false)
        assertTrue(paused.needsMediaKey("play"))
        assertFalse(paused.needsMediaKey("pause"))
        val playing = PlayerCapabilities(true, flags, false)
        assertTrue(playing.needsMediaKey("pause"))
        assertFalse(playing.needsMediaKey("next"))
    }

    @Test fun deduplicationCapsThePrivateMessageHistory() {
        val cache = DedupeCache()
        for (index in 0..300) assertFalse(cache.isDuplicate(index.toString(), "x", index.toLong(), 8000))
        assertTrue(cache.isDuplicate("300", "x", 301, 8000))
        assertFalse(cache.isDuplicate("0", "x", 302, 8000))
    }
}
