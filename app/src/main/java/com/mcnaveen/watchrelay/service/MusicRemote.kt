// ZAVIS Relay · 2026-12-29 · new file for the WatchRelay fork · AGPL-3.0
package com.mcnaveen.watchrelay.service

import android.content.ComponentName
import android.content.Context
import android.view.KeyEvent
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState as Playback
import com.mcnaveen.watchrelay.delivery.RelaySession
import org.json.JSONObject
import java.util.UUID

/** No media is recorded or streamed. The player keeps control of its own audio. */
internal class MusicRemote(private val context: Context) {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val listener = ComponentName(context, WatchRelayListener::class.java)
    private var lastToken: MediaSession.Token? = null
    private var target = ""

    private fun current(): MediaController? {
        val sessions = manager.getActiveSessions(listener)
        return sessions.firstOrNull { it.playbackState?.state == Playback.STATE_PLAYING }
            ?: sessions.firstOrNull { it.playbackState?.state == Playback.STATE_PAUSED }
            ?: sessions.firstOrNull { it.playbackState != null }
    }

    private fun identify(c: MediaController) {
        if (lastToken != c.sessionToken) {
            lastToken = c.sessionToken
            target = UUID.randomUUID().toString()
        }
    }

    private fun capabilities(c: MediaController): PlayerCapabilities {
        val state = c.playbackState
        return PlayerCapabilities(state?.state == Playback.STATE_PLAYING, state?.actions ?: 0L,
            c.playbackInfo.volumeControl != VolumeProvider.VOLUME_CONTROL_FIXED)
    }

    private fun playPause(c: MediaController, request: String, buttons: PlayerCapabilities) {
        if (!buttons.needsMediaKey(request)) {
            if (request == "play") c.transportControls.play() else c.transportControls.pause()
            return
        }
        val pressed = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        val down = c.dispatchMediaButtonEvent(pressed)
        val up = c.dispatchMediaButtonEvent(KeyEvent.changeAction(pressed, KeyEvent.ACTION_UP))
        check(down && up) { "Media key rejected" }
    }

    /** Check the session token again immediately before dispatch, even after an app switch. */
    fun handle(command: RelaySession.Command, enabled: Boolean): JSONObject {
        val result = JSONObject().put("reply", command.seq)
        if (!enabled) return result.put("error", "갤럭시 설정에서 음악 제어를 켜세요.")
        return try {
            val c = current() ?: return result.put("error", "갤럭시에서 음악을 먼저 재생하세요.")
            identify(c)
            val buttons = capabilities(c)
            if (command.name != "status") {
                if (target != command.reference) return result.put("error", "재생 앱이 바뀌었습니다. 다시 확인하세요.")
                if (command.name !in buttons.actions) return result.put("error", "현재 재생 상태에서 사용할 수 없어요.")
                when (command.name) {
                    "play", "pause" -> playPause(c, command.name, buttons)
                    "next" -> c.transportControls.skipToNext()
                    "prev" -> c.transportControls.skipToPrevious()
                    "quieter" -> c.adjustVolume(AudioManager.ADJUST_LOWER, 0)
                    "louder" -> c.adjustVolume(AudioManager.ADJUST_RAISE, 0)
                }
            }
            val updated = capabilities(c)
            val metadata = c.metadata
            val player = runCatching {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(c.packageName, 0)).toString()
            }.getOrDefault(c.packageName)
            val volume = c.playbackInfo
            result.put("player", player.take(48))
                .put("track", (metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
                    ?: metadata?.description?.title?.toString() ?: player).take(120))
                .put("artist", (metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: metadata?.description?.subtitle?.toString()).orEmpty().take(90))
                .put("playing", updated.playing)
                .put("target", target)
                .put("actions", org.json.JSONArray(updated.actions))
                .put("volume", if (volume.maxVolume > 0)
                    volume.currentVolume * 100 / volume.maxVolume else -1)
        } catch (_: SecurityException) {
            result.put("error", "갤럭시에서 알림 접근을 허용하세요.")
        } catch (_: Exception) {
            result.put("error", "플레이어 응답을 확인할 수 없어요.")
        }
    }
}