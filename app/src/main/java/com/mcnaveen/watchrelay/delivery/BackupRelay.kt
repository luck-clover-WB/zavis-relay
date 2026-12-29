// ZAVIS Relay · 2026-12-29 · new file for the WatchRelay fork · AGPL-3.0
package com.mcnaveen.watchrelay.delivery

import com.mcnaveen.watchrelay.data.AppSettings
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** Optional public relay. No access to title, body, contact, package, pairing code or media. */
object BackupRelay {
    private val client by lazy {
        OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS)
            .followRedirects(false).retryOnConnectionFailure(false).build()
    }

    internal fun request(topic: String, kind: String): Request {
        require(AlertPolicy.topics.matches(topic))
        return Request.Builder().url("https://ntfy.sh/$topic")
            .header("Title", "ZAVIS Relay")
            .header("Priority", if (kind == "ring") "5" else "3")
            .post(AlertPolicy.summary(kind).toRequestBody("text/plain; charset=utf-8".toMediaType()))
            .build()
    }

    fun send(settings: AppSettings, kind: String): String {
        if (!settings.relayEnabled || !AlertPolicy.topics.matches(settings.relayTopic)) return "보조 알림 꺼짐"
        return try {
            client.newCall(request(settings.relayTopic, kind)).execute().use {
                if (it.isSuccessful) "중계 서버 접수 · 워치 도착은 미확인" else "중계 거절 (HTTP ${it.code})"
            }
        } catch (_: Exception) {
            "중계 응답 없음 · 네트워크 확인"
        }
    }
}
