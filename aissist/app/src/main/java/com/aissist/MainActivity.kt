package com.aissist

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import com.aissist.data.ServerImport
import com.aissist.ui.AissistRoot
import com.aissist.ui.theme.AissistTheme

class MainActivity : ComponentActivity() {
    private val pendingImport = mutableStateOf<ServerImport.Link?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            AissistTheme {
                AissistRoot(pendingImport = pendingImport.value, onImportConsumed = { pendingImport.value = null })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** aissist://setup?url=…&token=… (the old server's QR code) offers to import from that server. */
    private fun handleIntent(intent: Intent?) {
        intent?.dataString?.let(ServerImport::parseSetupLink)?.let { pendingImport.value = it }
    }
}
