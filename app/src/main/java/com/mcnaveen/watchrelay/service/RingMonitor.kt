// ZAVIS Relay · 2026-12-29 · new file for the WatchRelay fork · AGPL-3.0
package com.mcnaveen.watchrelay.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import com.mcnaveen.watchrelay.AppContainer
import com.mcnaveen.watchrelay.data.RelayMessage
import java.util.UUID

/** Optional fallback for Samsung dialers that don't expose a ringing notification.
 * Listens only to state; never queries the call log, SMS database or contacts. */
class RingMonitor(private val context: Context, private val container: AppContainer) {
    private val handler = Handler(Looper.getMainLooper())
    private var unregister: (() -> Unit)? = null
    private val notify = Runnable {
        val prefs = container.settingsRepository.settings.value
        if (prefs.callState && prefs.bridgeEnabled &&
            container.ringGate.allow(SystemClock.elapsedRealtime(), fallback = true)) {
            container.bridgeManager.send(RelayMessage(UUID.randomUUID().toString(), "전화", "수신 전화",
                "갤럭시에서 확인하세요.", System.currentTimeMillis(), 5, "phone-state", "ring"))
        }
    }

    fun configure(on: Boolean) {
        if (Build.VERSION.SDK_INT < 31) return
        if (on && context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            if (unregister == null) runCatching { subscribe() }
        } else {
            handler.removeCallbacks(notify)
            unregister?.let { runCatching(it) }
            unregister = null
            container.ringGate.state(false, SystemClock.elapsedRealtime())
        }
    }

    @RequiresApi(31)
    @SuppressLint("MissingPermission")
    private fun subscribe() {
        val manager = context.getSystemService(TelephonyManager::class.java)
        val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                if (unregister == null) return
                val incoming = state == TelephonyManager.CALL_STATE_RINGING
                handler.removeCallbacks(notify)
                container.ringGate.state(incoming, SystemClock.elapsedRealtime())
                if (incoming) handler.postDelayed(notify, 850)
            }
        }
        manager.registerTelephonyCallback(context.mainExecutor, callback)
        unregister = { manager.unregisterTelephonyCallback(callback) }
    }
}