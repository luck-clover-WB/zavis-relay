// ZAVIS Relay · 2026-12-29 · new file for the WatchRelay fork · AGPL-3.0
package com.mcnaveen.watchrelay.service

import android.media.session.PlaybackState as Playback

/** Show a command only when the current session advertises that operation. */
internal class PlayerCapabilities(val playing: Boolean, private val flags: Long, canChangeVolume: Boolean) {
    private fun has(flag: Long) = flags and flag != 0L
    val actions: List<String> = buildList {
        if (has(Playback.ACTION_SKIP_TO_PREVIOUS)) add("prev")
        if (playing) {
            if (has(Playback.ACTION_PAUSE) || has(Playback.ACTION_PLAY_PAUSE)) add("pause")
        } else if (has(Playback.ACTION_PLAY) || has(Playback.ACTION_PLAY_PAUSE)) add("play")
        if (has(Playback.ACTION_SKIP_TO_NEXT)) add("next")
        if (canChangeVolume) {
            add("quieter")
            add("louder")
        }
    }

    fun needsMediaKey(request: String): Boolean = request in actions &&
        has(Playback.ACTION_PLAY_PAUSE) && when (request) {
            "pause" -> !has(Playback.ACTION_PAUSE)
            "play" -> !has(Playback.ACTION_PLAY)
            else -> false
        }
}
