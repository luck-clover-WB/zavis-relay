// ZAVIS Relay · 2026-12-29 · new file for the WatchRelay fork · AGPL-3.0
package com.mcnaveen.watchrelay.delivery

import org.json.JSONObject
import java.util.UUID

/** Commands are valid only for this subscription, in order and at most once. */
class RelaySession(val challenge: String = UUID.randomUUID().toString()) {
    var authenticated = false
        private set
    private var lastSequence = 0L

    data class Command(val name: String, val seq: Long, val reference: String)

    fun accept(json: JSONObject): Command? {
        if (json.optString("session") != challenge) return null
        val seq = json.optLong("seq", 0)
        if (seq <= lastSequence) return null
        val type = json.optString("type")
        if ((!authenticated && type != "ready") || (authenticated && type == "ready")) return null
        val reference = json.optString("ref")
        if (reference.length > 72) return null
        when (type) {
            "ready", "status" -> Unit
            "ack", "play", "pause", "prev", "next", "louder", "quieter" ->
                if (reference.isBlank()) return null
            else -> return null
        }
        lastSequence = seq
        authenticated = true
        return Command(type, seq, reference)
    }
}

object AlertPolicy {
    val topics = Regex("zv-[0-9a-f]{24}")
    fun topic() = "zv-" + UUID.randomUUID().toString().replace("-", "").take(24)

    fun summary(kind: String) = when (kind) {
        "ring" -> "갤럭시에 전화가 왔습니다."
        "missed" -> "갤럭시에 부재중 전화가 있습니다."
        "test" -> "ZAVIS 보조 알림 테스트입니다."
        else -> "갤럭시에서 새 알림을 확인하세요."
    }

    fun kind(callCategory: Boolean, missedCategory: Boolean, fullScreen: Boolean,
             callType: Int?, title: String, text: String, phone: Boolean): String {
        val label = "$title $text".lowercase()
        if (missedCategory || ((callCategory || phone) && listOf("부재중", "missed call").any(label::contains))) return "missed"
        if (!callCategory && !phone) return "alert"
        if (callType == 1) return "ring" // Notification.CallStyle.CALL_TYPE_INCOMING
        if (callType == 2 || listOf("통화 중", "통화중", "발신 중", "ongoing call", "dialing").any(label::contains)) return "active"
        if ((callCategory && fullScreen) || listOf("수신 전화", "전화 수신", "전화가 왔", "걸려오는 전화",
                "수신 중", "보이스톡 요청", "incoming", "calling", "ringing").any(label::contains)) return "ring"
        return "alert"
    }
}

/** A phone-state event fills the gap when a dialer hides its ringing notification. */
class RingGate {
    private var ringing = false
    private var sentAt: Long? = null
    fun state(active: Boolean, now: Long) {
        if (!active) {
            if (ringing) sentAt = null
            ringing = false
        } else if (!ringing) {
            if (now - (sentAt ?: -60000L) > 3500) sentAt = null
            ringing = true
        }
    }
    fun allow(now: Long, fallback: Boolean = false): Boolean {
        if (fallback && !ringing) return false
        val previous = sentAt
        if (previous != null && (ringing || now - previous < 3500)) return false
        sentAt = now
        return true
    }
}
