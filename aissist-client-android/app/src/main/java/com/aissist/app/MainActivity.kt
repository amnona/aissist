package com.aissist.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.aissist.app.data.api.Links
import com.aissist.app.ui.AissistRoot
import com.aissist.app.ui.theme.AissistTheme

class MainActivity : ComponentActivity() {
    private val pendingSetup = mutableStateOf<Links.SetupLink?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            AissistTheme {
                AissistRoot(pendingSetup = pendingSetup.value, onSetupConsumed = { pendingSetup.value = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** aissist://setup?url=…&token=… from the QR code printed by the server CLI. */
    private fun handleIntent(intent: Intent?) {
        intent?.dataString?.let(Links::parseSetupLink)?.let { pendingSetup.value = it }
    }
}
