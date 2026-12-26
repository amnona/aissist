package com.aissist.app.ui.interests

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aissist.app.data.Repository
import com.aissist.app.data.api.PreviewDto
import com.aissist.app.ui.common.Sources
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class EditUi(
    val loading: Boolean = false,
    val form: InterestForm = InterestForm(),
    val busy: Boolean = false,
    val previewing: Boolean = false,
    val preview: PreviewDto? = null,
    val message: String? = null,
    val done: Boolean = false,
)

class InterestEditViewModel(private val repo: Repository, initialId: Int?) : ViewModel() {
    private var id: Int? = initialId
    val isNew: Boolean get() = id == null
    private val state = MutableStateFlow(EditUi(loading = initialId != null))
    val ui: StateFlow<EditUi> = state

    init {
        if (initialId != null) viewModelScope.launch {
            runCatching { repo.interests().first { it.id == initialId } }
                .onSuccess { dto -> state.update { it.copy(loading = false, form = InterestForm.from(dto)) } }
                .onFailure { e -> state.update { it.copy(loading = false, message = Repository.friendlyError(e)) } }
        }
    }

    fun edit(change: (InterestForm) -> InterestForm) = state.update { it.copy(form = change(it.form)) }

    private suspend fun persist(): Boolean {
        val form = state.value.form
        form.validate()?.let { msg -> state.update { it.copy(message = msg) }; return false }
        return runCatching {
            val current = id
            if (current == null) id = repo.createInterest(form.toCreate()).id else repo.patchInterest(current, form.toPatch())
        }.onFailure { e -> state.update { it.copy(message = Repository.friendlyError(e)) } }.isSuccess
    }

    fun save() {
        viewModelScope.launch {
            state.update { it.copy(busy = true) }
            val ok = persist()
            state.update { it.copy(busy = false, done = ok) }
        }
    }

    /** Saves, then asks the server to fetch and curate this interest right now (nothing is stored). */
    fun preview() {
        viewModelScope.launch {
            state.update { it.copy(previewing = true, preview = null) }
            if (!persist()) {
                state.update { it.copy(previewing = false) }
                return@launch
            }
            runCatching { repo.preview(id!!) }
                .onSuccess { p -> state.update { it.copy(previewing = false, preview = p) } }
                .onFailure { e -> state.update { it.copy(previewing = false, message = Repository.friendlyError(e)) } }
        }
    }

    fun delete() {
        val current = id ?: run { state.update { it.copy(done = true) }; return }
        viewModelScope.launch {
            runCatching { repo.deleteInterest(current) }
                .onSuccess { state.update { it.copy(done = true) } }
                .onFailure { e -> state.update { it.copy(message = Repository.friendlyError(e)) } }
        }
    }

    fun dismissPreview() = state.update { it.copy(preview = null) }
    fun messageShown() = state.update { it.copy(message = null) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun InterestEditScreen(vm: InterestEditViewModel, onDone: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var confirmDelete by remember { mutableStateOf(false) }
    val form = ui.form
    LaunchedEffect(ui.done) { if (ui.done) onDone() }
    LaunchedEffect(ui.message) { ui.message?.let { snackbar.showSnackbar(it); vm.messageShown() } }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(if (vm.isNew) "New interest" else "Edit interest") },
                navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { if (!vm.isNew) IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Delete") } },
            )
        },
    ) { padding ->
        if (ui.loading) {
            Column(Modifier.padding(padding).fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(Modifier.padding(48.dp))
            }
            return@Scaffold
        }
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = form.title, onValueChange = { v -> vm.edit { it.copy(title = v) } },
                label = { Text("Title") }, placeholder = { Text("Live music tonight") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
            )
            OutlinedTextField(
                value = form.description, onValueChange = { v -> vm.edit { it.copy(description = v) } },
                label = { Text("What exactly?") },
                placeholder = { Text("Small-venue jazz and klezmer in Tel Aviv; no stadium shows") },
                supportingText = { Text("Describe it like you'd tell a friend: what you love, what to skip.") },
                minLines = 3, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
            )

            Text("Where should aissist look?", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Sources.all.forEach { s ->
                    FilterChip(
                        selected = form.sourceType == s.key,
                        onClick = { vm.edit { it.copy(sourceType = s.key) } },
                        label = { Text(s.label) },
                        leadingIcon = { Icon(s.icon, null, Modifier.size(18.dp)) },
                    )
                }
            }
            Text(Sources.of(form.sourceType).help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SourceFields(form) { change -> vm.edit(change) }

            Text("Up to ${form.maxItems} item${if (form.maxItems == 1) "" else "s"} a day", style = MaterialTheme.typography.titleMedium)
            Slider(
                value = form.maxItems.toFloat(),
                onValueChange = { v -> vm.edit { it.copy(maxItems = v.toInt().coerceIn(1, 10)) } },
                valueRange = 1f..10f, steps = 8,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Active", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Switch(checked = form.enabled, onCheckedChange = { v -> vm.edit { it.copy(enabled = v) } })
            }
            Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = vm::preview, enabled = !ui.previewing && !ui.busy, modifier = Modifier.weight(1f)) {
                    if (ui.previewing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Filled.Visibility, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (ui.previewing) "Looking…" else "Preview")
                }
                Button(onClick = vm::save, enabled = !ui.busy && !ui.previewing, modifier = Modifier.weight(1f)) { Text("Save") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    ui.preview?.let { PreviewDialog(it, onDismiss = vm::dismissPreview) }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this interest?") },
            text = { Text("Past items stay in your archive and still teach aissist your taste.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.delete() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SourceFields(form: InterestForm, edit: ((InterestForm) -> InterestForm) -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val wide = Modifier.fillMaxWidth()
    when (form.sourceType) {
        "web_search" -> {
            OutlinedTextField(form.query, { v -> edit { it.copy(query = v) } }, label = { Text("Search hint (optional)") },
                placeholder = { Text("jazz klezmer concerts Tel Aviv this week") }, modifier = wide, shape = shape)
            OutlinedTextField(form.domains, { v -> edit { it.copy(domains = v) } }, label = { Text("Only these sites (optional)") },
                placeholder = { Text("weizmann.ac.il, tau.ac.il") }, modifier = wide, shape = shape, singleLine = true)
            OutlinedTextField(form.horizonDays, { v -> edit { it.copy(horizonDays = v.filter(Char::isDigit).take(2)) } },
                label = { Text("Look ahead (days, optional)") }, placeholder = { Text("7") }, modifier = wide, shape = shape,
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        }
        "rss" -> OutlinedTextField(form.urls, { v -> edit { it.copy(urls = v) } }, label = { Text("Feed URLs (one per line)") },
            placeholder = { Text("https://www.nature.com/nature.rss") }, minLines = 2, modifier = wide, shape = shape,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
        "arxiv" -> {
            OutlinedTextField(form.categories, { v -> edit { it.copy(categories = v) } }, label = { Text("Categories") },
                placeholder = { Text("q-bio.GN, q-bio.QM") }, modifier = wide, shape = shape, singleLine = true)
            OutlinedTextField(form.keywords, { v -> edit { it.copy(keywords = v) } }, label = { Text("Keywords") },
                placeholder = { Text("microbiome, metagenomics") }, modifier = wide, shape = shape)
            OutlinedTextField(form.query, { v -> edit { it.copy(query = v) } }, label = { Text("…or a raw arXiv query") },
                placeholder = { Text("cat:q-bio.GN AND abs:microbiome") }, modifier = wide, shape = shape)
        }
        "pubmed" -> OutlinedTextField(form.query, { v -> edit { it.copy(query = v) } }, label = { Text("PubMed query") },
            placeholder = { Text("microbiome[tiab] AND cancer[tiab]") }, minLines = 2, modifier = wide, shape = shape)
        else -> Unit
    }
}

@Composable
private fun PreviewDialog(preview: PreviewDto, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Today it would pick…") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${preview.candidates.size} fresh candidates found.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (preview.items.isEmpty()) {
                    Text(preview.note ?: "Nothing good enough today. That's fine: aissist prefers silence to noise.")
                }
                preview.items.forEach { item ->
                    fun field(k: String) = (item[k] as? JsonPrimitive)?.contentOrNull
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(field("title") ?: "", style = MaterialTheme.typography.titleSmall)
                            field("why_relevant")?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                        }
                    }
                }
            }
        },
    )
}
