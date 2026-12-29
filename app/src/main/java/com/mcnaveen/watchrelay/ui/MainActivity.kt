package com.mcnaveen.watchrelay.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.mcnaveen.watchrelay.ui.theme.WatchRelayTheme

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        (application as com.mcnaveen.watchrelay.WatchRelayApp).container.updates.checkIfDue()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            WatchRelayTheme {
                WatchRelayRoot()
            }
        }
    }
}
