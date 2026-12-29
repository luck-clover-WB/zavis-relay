// ZAVIS Relay · 2026-12-29 · new file for the WatchRelay fork · AGPL-3.0
package com.mcnaveen.watchrelay

import com.mcnaveen.watchrelay.data.RelayMessage
import com.mcnaveen.watchrelay.delivery.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Base64

class InteropTest {
    private val session = "3caec9d2-a568-4572-80dc-4debcc0fb733"
    private val key = Crypto.deriveKey("ABCD2345")
    private val directory = File("build/relay-fixtures")

    @Test fun androidToWatch() {
        val message = RelayMessage("sample", "전화", "수신 전화", "테스트 발신자", 1700000000000L, 5, "phone", "ring")
        val state = JSONObject().put("kind", "music").put("session", session)
            .put("track","예시 트랙").put("playing", true).put("volume", 40)
            .put("target","player").put("reply", 3).put("actions", org.json.JSONArray(listOf("next","pause")))
        directory.mkdirs()
        val rows = listOf(Wire.encodeMessage(message, session), state.toString().toByteArray())
        File(directory,"android.txt").writeText(rows.joinToString("\n") { row ->
            Wire.frame(Crypto.seal(row,key),20).joinToString(",") { Base64.getEncoder().encodeToString(it) }
        })
    }

    @Test fun watchToAndroid() {
        val source = File(directory, "watch.txt").takeIf { it.isFile }
            ?: File("../watchos/Tests/Fixtures/watch.txt")
        assertTrue("Swift command fixtures missing", source.isFile)
        val receiver = Wire.Reassembler()
        val phone = RelaySession(session)
        val answers = source.readLines().map { row ->
            val data = row.split(",").mapNotNull { receiver.accept(Base64.getDecoder().decode(it)) }.single()
            val command = JSONObject(String(Crypto.open(data,key)!!,Charsets.UTF_8))
            assertNotNull(phone.accept(command))
            assertNull(phone.accept(command))
            command
        }
        assertEquals(listOf("ready","ack","status","next","pause","play","prev","quieter","louder"),
            answers.map { it.getString("type") })
        assertEquals("sample", answers[1].getString("ref"))
        assertTrue(answers.drop(3).all { it.getString("ref") == "player" })
    }
}
