package com.aissist.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aissist.AppContainer
import kotlinx.coroutines.launch

/** First run: the OpenRouter key, or restore from cloud sync, or import from the old server. */
@Composable
fun SetupScreen(container: AppContainer) {
    val repo = container.repository
    val c = MaterialTheme.colorScheme
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    val say: (String) -> Unit = { msg -> scope.launch { snackbar.showSnackbar(msg) } }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(c.primaryContainer, c.background, c.background))),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Spacer(Modifier.height(32.dp))
            Text("✦", style = MaterialTheme.typography.displayMedium, color = c.secondary)
            Text("aissist", style = MaterialTheme.typography.displaySmall)
            Text(
                "Every morning, the few things worth knowing about today, picked for you and getting better with every 👍 and 👎.",
                style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = c.onSurfaceVariant,
            )
            Text(
                "Everything runs on this phone. It reads your feeds and asks the models through OpenRouter, with your own key.",
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = c.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            SetupCard("Start") {
                ApiKeyForm(repo, "Continue", onSaved = say)
            }
            val cloudVm = viewModel { CloudSyncViewModel(container.cloud, container.settings, repo) }
            if (container.cloud.available) {
                SetupCard("Using aissist on another phone?") {
                    CloudSyncSection(cloudVm, onMessage = say)
                }
            }
            SetupCard("Coming from the aissist server?") {
                Text("Bring over your interests, requests and history. You'll still add your OpenRouter key above.",
                    style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                OutlinedButton(onClick = { importing = true }) { Text("Import from server") }
            }
            Spacer(Modifier.height(24.dp))
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).systemBarsPadding())
    }
    if (importing) {
        ImportServerDialog(container.serverImport, initial = null, onDismiss = { importing = false }) {
            importing = false
            say(it)
        }
    }
}

@Composable
private fun SetupCard(title: String, content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}
