package com.aissist.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aissist.app.data.Repository
import com.aissist.app.data.api.TasteProfileDto
import com.aissist.app.ui.common.EmptyState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class TasteUi(val loading: Boolean = true, val profile: TasteProfileDto? = null, val note: String? = null)

class TasteProfileViewModel(private val repo: Repository) : ViewModel() {
    private val state = MutableStateFlow(TasteUi())
    val ui: StateFlow<TasteUi> = state

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            runCatching { repo.tasteProfile() }
                .onSuccess { p -> state.update { it.copy(loading = false, profile = p) } }
                .onFailure { e -> state.update { it.copy(loading = false, note = Repository.friendlyError(e)) } }
        }
    }

    fun relearn() {
        viewModelScope.launch {
            runCatching { repo.refreshTasteProfile() }
                .onSuccess { state.update { it.copy(note = "Re-reading all your feedback… check back in a minute.") } }
                .onFailure { e -> state.update { it.copy(note = Repository.friendlyError(e)) } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasteProfileScreen(vm: TasteProfileViewModel, onBack: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("What aissist knows") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (ui.loading) CircularProgressIndicator(Modifier.padding(32.dp))
            val p = ui.profile
            if (p != null) {
                val updated = p.updatedAt?.let {
                    runCatching {
                        OffsetDateTime.parse(it).atZoneSameInstant(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM, HH:mm"))
                    }.getOrNull()
                }
                Text(
                    listOfNotNull(updated?.let { "Updated $it" }, "${p.newFeedback} new signals since").joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (p.text.isBlank()) {
                    EmptyState(Icons.Filled.Psychology, "Still getting to know you",
                        "Rate a few items (swipe right or left, or add a reason) and aissist will write down what it learns here.")
                } else {
                    ProfileText(p.text)
                }
            }
            ui.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
            Spacer(Modifier.height(8.dp))
            Row {
                FilledTonalButton(onClick = vm::relearn) { Text("Relearn from my feedback now") }
                Spacer(Modifier.width(8.dp))
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

/** Minimal markdown: "## heading", "- bullet", **bold** markers stripped, plain paragraphs. */
@Composable
private fun ProfileText(text: String) {
    text.lines().forEach { raw ->
        val line = raw.trimEnd().replace("**", "")
        when {
            line.isBlank() -> Spacer(Modifier.height(4.dp))
            line.startsWith("#") -> Text(line.trimStart('#', ' '), style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp))
            line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") -> Row(Modifier.padding(start = 4.dp)) {
                Text("•", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.secondary)
                Spacer(Modifier.width(10.dp))
                Text(line.trimStart().drop(2), style = MaterialTheme.typography.bodyLarge)
            }
            else -> Text(line, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
