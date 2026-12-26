package com.aissist.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aissist.app.data.Repository
import com.aissist.app.data.api.InstructionDto
import com.aissist.app.data.api.InstructionInDto
import com.aissist.app.data.api.InterestDto
import com.aissist.app.ui.common.EmptyState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RequestsUi(
    val loading: Boolean = true,
    val requests: List<InstructionDto> = emptyList(),
    val interests: List<InterestDto> = emptyList(),
    val message: String? = null,
)

class RequestsViewModel(private val repo: Repository) : ViewModel() {
    private val state = MutableStateFlow(RequestsUi())
    val ui: StateFlow<RequestsUi> = state

    init {
        load()
    }

    private suspend fun attempt(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.update { it.copy(loading = false, message = Repository.friendlyError(e)) }
        }
    }

    fun load() {
        state.update { it.copy(loading = true) }
        viewModelScope.launch {
            attempt {
                val requests = repo.instructions()
                val interests = repo.interests()
                state.update { it.copy(loading = false, requests = requests, interests = interests) }
            }
        }
    }

    fun add(text: String, interestId: Int?) {
        viewModelScope.launch {
            attempt {
                val created = repo.createInstruction(InstructionInDto(text.trim(), interestId))
                state.update { it.copy(requests = listOf(created) + it.requests, message = "Added. It applies from the next digest") }
            }
        }
    }

    fun setEnabled(r: InstructionDto, enabled: Boolean) {
        state.update { s -> s.copy(requests = s.requests.map { if (it.id == r.id) it.copy(enabled = enabled) else it }) }
        viewModelScope.launch {
            attempt { repo.setInstructionEnabled(r.id, enabled) }
        }
    }

    fun delete(r: InstructionDto) {
        viewModelScope.launch {
            attempt {
                repo.deleteInstruction(r.id)
                state.update { s -> s.copy(requests = s.requests.filter { it.id != r.id }, message = "Removed") }
            }
        }
    }

    fun messageShown() = state.update { it.copy(message = null) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RequestsScreen(vm: RequestsViewModel, onBack: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var adding by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<InstructionDto?>(null) }
    LaunchedEffect(ui.message) { ui.message?.let { snackbar.showSnackbar(it); vm.messageShown() } }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Your requests") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Filled.Add, null) },
                text = { Text("New request") })
        },
    ) { padding ->
        PullToRefreshBox(isRefreshing = ui.loading, onRefresh = vm::load, modifier = Modifier.padding(padding).fillMaxSize()) {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 110.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "intro") {
                    Text(
                        "Standing instructions for what aissist adds to items. It follows them in every digest, " +
                            "and looks things up (like a video or an abstract) when they aren't in the source.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
                if (!ui.loading && ui.requests.isEmpty()) {
                    item(key = "empty") {
                        EmptyState(
                            icon = Icons.Filled.AddComment,
                            title = "No requests yet",
                            body = "For example: “For music shows, add a YouTube video of recent music by the artist” or " +
                                "“For seminars, include the abstract if available”. You can also add one from any item.",
                        )
                    }
                }
                items(ui.requests, key = { it.id }) { r ->
                    RequestCard(r, onToggle = { vm.setEnabled(r, it) }, onDelete = { confirmDelete = r })
                }
            }
        }
    }

    if (adding) {
        NewRequestDialog(ui.interests, onDismiss = { adding = false }, onSubmit = { text, interestId ->
            vm.add(text, interestId)
            adding = false
        })
    }
    confirmDelete?.let { r ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Remove this request?") },
            text = { Text("“${r.text}”") },
            confirmButton = { TextButton(onClick = { vm.delete(r); confirmDelete = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RequestCard(r: InstructionDto, onToggle: (Boolean) -> Unit, onDelete: () -> Unit) {
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 6.dp).alpha(if (r.enabled) 1f else 0.55f)) {
            Row(verticalAlignment = Alignment.Top) {
                Text("“${r.text}”", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(top = 6.dp))
                Switch(checked = r.enabled, onCheckedChange = onToggle, modifier = Modifier.padding(start = 8.dp, end = 8.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(
                        r.interestTitle?.let { "Only $it" } ?: "All interests",
                        style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.DeleteOutline, "Remove", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewRequestDialog(interests: List<InterestDto>, onDismiss: () -> Unit, onSubmit: (String, Int?) -> Unit) {
    var text by remember { mutableStateOf("") }
    var scope by remember { mutableStateOf<Int?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.AddComment, null) },
        title = { Text("New request") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    placeholder = { Text("For music shows, add a YouTube video of recent music by the artist") },
                    minLines = 3, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
                )
                Text("Applies to", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = scope == null, onClick = { scope = null }, label = { Text("All interests") })
                    interests.forEach { i ->
                        FilterChip(selected = scope == i.id, onClick = { scope = i.id },
                            label = { Text(i.title, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(text, scope) }, enabled = text.trim().length >= 3) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
