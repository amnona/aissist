package com.aissist.ui.interests

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aissist.data.Repository
import com.aissist.data.Interest
import com.aissist.data.InterestPatch
import com.aissist.ui.common.EmptyState
import com.aissist.ui.common.IconBadge
import com.aissist.ui.common.Sources
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** [error] is set when the list couldn't be loaded at all, so the screen never looks empty because of a network problem. */
data class InterestsUi(
    val loading: Boolean = true,
    val interests: List<Interest> = emptyList(),
    val message: String? = null,
    val error: String? = null,
)

class InterestsViewModel(private val repo: Repository) : ViewModel() {
    private val state = MutableStateFlow(InterestsUi())
    val ui: StateFlow<InterestsUi> = state

    init {
        // Live: edits made on another phone (cloud sync) appear right away.
        viewModelScope.launch {
            repo.interestsFlow().collect { list ->
                state.update { it.copy(loading = false, error = null, interests = list.sortedBy { i -> i.position }) }
            }
        }
    }

    fun load() {
        viewModelScope.launch {
            state.update { it.copy(loading = true, error = null) }
            runCatching { repo.interests() }
                .onSuccess { list -> state.value = InterestsUi(loading = false, interests = list.sortedBy { it.position }) }
                .onFailure { e ->
                    val msg = Repository.friendlyError(e)
                    state.update { if (it.interests.isEmpty()) it.copy(loading = false, error = msg) else it.copy(loading = false, message = msg) }
                }
        }
    }

    fun toggle(interest: Interest) {
        state.update { s -> s.copy(interests = s.interests.map { if (it.id == interest.id) it.copy(enabled = !it.enabled) else it }) }
        viewModelScope.launch {
            runCatching { repo.patchInterest(interest.id, InterestPatch(enabled = !interest.enabled)) }
                .onFailure { e -> state.update { it.copy(message = Repository.friendlyError(e)) }; load() }
        }
    }

    fun move(interest: Interest, delta: Int) {
        val list = state.value.interests.toMutableList()
        val from = list.indexOfFirst { it.id == interest.id }
        val to = from + delta
        if (from < 0 || to !in list.indices) return
        list.add(to, list.removeAt(from))
        val reordered = list.mapIndexed { pos, it -> it.copy(position = pos) }
        val old = state.value.interests.associate { it.id to it.position }
        state.update { it.copy(interests = reordered) }
        viewModelScope.launch {
            runCatching {
                reordered.filter { old[it.id] != it.position }.forEach { repo.patchInterest(it.id, InterestPatch(position = it.position)) }
            }.onFailure { e -> state.update { it.copy(message = Repository.friendlyError(e)) }; load() }
        }
    }

    fun messageShown() = state.update { it.copy(message = null) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InterestsScreen(vm: InterestsViewModel, onEdit: (String?) -> Unit, onBack: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    LaunchedEffect(Unit) { vm.load() }
    LaunchedEffect(ui.message) { ui.message?.let { snackbar.showSnackbar(it); vm.messageShown() } }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            LargeTopAppBar(
                title = { Text("Interests", style = MaterialTheme.typography.headlineMedium) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                scrollBehavior = scroll,
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { onEdit(null) }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text("Add interest") })
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (ui.loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val error = ui.error
                if (!ui.loading && error != null) {
                    item {
                        EmptyState(Icons.Filled.ErrorOutline, "Couldn't read your interests",
                            "Something went wrong reading them from this phone's storage.\n$error",
                            action = { Button(onClick = vm::load) { Text("Try again") } })
                    }
                } else if (!ui.loading && ui.interests.isEmpty()) {
                    item {
                        EmptyState(Icons.Filled.Tune, "What should aissist watch for?",
                            "Add the things you care about: a music scene, a research field, a feed, your garden…")
                    }
                }
                itemsIndexed(ui.interests, key = { _, it -> it.id }) { index, interest ->
                    InterestCard(
                        interest,
                        canMoveUp = index > 0,
                        canMoveDown = index < ui.interests.lastIndex,
                        onClick = { onEdit(interest.id) },
                        onToggle = { vm.toggle(interest) },
                        onMove = { vm.move(interest, it) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }
}

@Composable
private fun InterestCard(
    interest: Interest,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onClick: () -> Unit,
    onToggle: () -> Unit,
    onMove: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val source = Sources.of(interest.sourceType)
    Card(onClick = onClick, modifier = modifier, shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBadge(source.icon, MaterialTheme.colorScheme.primary, size = 42, modifier = Modifier.alpha(if (interest.enabled) 1f else 0.4f))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f).alpha(if (interest.enabled) 1f else 0.55f)) {
                Text(interest.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (interest.description.isNotBlank()) {
                    Text(interest.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text("${source.label} · up to ${interest.maxItems} a day", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
            }
            Switch(checked = interest.enabled, onCheckedChange = { onToggle() })
            Column {
                IconButton(onClick = { onMove(-1) }, enabled = canMoveUp, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.KeyboardArrowUp, "Move up")
                }
                IconButton(onClick = { onMove(1) }, enabled = canMoveDown, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Filled.KeyboardArrowDown, "Move down")
                }
            }
        }
    }
}
