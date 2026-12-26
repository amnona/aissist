package com.aissist.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aissist.app.data.Repository
import com.aissist.app.data.SettingsStore
import com.aissist.app.data.api.GeocodeDto
import com.aissist.app.data.api.UserDto
import com.aissist.app.data.api.UserPatchDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUi(
    val loading: Boolean = true,
    val serverUrl: String = "",
    val notifications: Boolean = true,
    val pendingFeedback: Int = 0,
    val me: UserDto? = null,
    val about: String = "",
    val language: String = "English",
    val runTime: String = "06:30",
    val locationName: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val timezone: String = "",
    val placeQuery: String = "",
    val places: List<GeocodeDto> = emptyList(),
    val message: String? = null,
) {
    val dirty: Boolean
        get() = me != null && (about != me.about || language != me.language || runTime != me.dailyRunTime ||
            locationName != me.locationName || lat != me.lat || lon != me.lon || timezone != me.timezone)
}

class SettingsViewModel(private val repo: Repository, private val settings: SettingsStore) : ViewModel() {
    private val state = MutableStateFlow(SettingsUi())
    val ui: StateFlow<SettingsUi> = state

    init {
        viewModelScope.launch { settings.flow.collect { s -> state.update { it.copy(serverUrl = s.serverUrl, notifications = s.notifications) } } }
        viewModelScope.launch { repo.pendingFeedback().collect { n -> state.update { it.copy(pendingFeedback = n) } } }
        load()
    }

    fun load() {
        viewModelScope.launch {
            runCatching { repo.me() }
                .onSuccess { me -> state.update { it.fromUser(me).copy(loading = false) } }
                .onFailure { e -> state.update { it.copy(loading = false, message = Repository.friendlyError(e)) } }
        }
    }

    private fun SettingsUi.fromUser(me: UserDto) = copy(
        me = me, about = me.about, language = me.language, runTime = me.dailyRunTime,
        locationName = me.locationName, lat = me.lat, lon = me.lon, timezone = me.timezone,
    )

    fun setAbout(v: String) = state.update { it.copy(about = v) }
    fun setLanguage(v: String) = state.update { it.copy(language = v) }
    fun setRunTime(v: String) = state.update { it.copy(runTime = v) }
    fun setPlaceQuery(v: String) = state.update { it.copy(placeQuery = v) }

    fun searchPlaces() {
        val q = state.value.placeQuery.trim()
        if (q.length < 2) return
        viewModelScope.launch {
            runCatching { repo.geocode(q) }
                .onSuccess { r -> state.update { it.copy(places = r, message = if (r.isEmpty()) "No places found" else null) } }
                .onFailure { e -> state.update { it.copy(message = Repository.friendlyError(e)) } }
        }
    }

    fun pickPlace(p: GeocodeDto) = state.update {
        it.copy(locationName = p.label, lat = p.lat, lon = p.lon, timezone = p.timezone ?: it.timezone, places = emptyList(), placeQuery = "")
    }

    fun save() {
        val s = state.value
        viewModelScope.launch {
            runCatching {
                repo.patchMe(UserPatchDto(about = s.about, language = s.language.trim().ifBlank { "English" },
                    dailyRunTime = s.runTime, locationName = s.locationName, lat = s.lat, lon = s.lon,
                    timezone = s.timezone.ifBlank { null }))
            }.onSuccess { me -> state.update { it.fromUser(me).copy(message = "Saved") } }
                .onFailure { e -> state.update { it.copy(message = Repository.friendlyError(e)) } }
        }
    }

    fun setNotifications(on: Boolean) {
        viewModelScope.launch { settings.setNotifications(on) }
    }

    fun refreshNow() {
        viewModelScope.launch {
            val msg = runCatching { repo.startRun() }.getOrElse { Repository.friendlyError(it) }
            state.update { it.copy(message = msg) }
        }
    }

    fun disconnect() {
        viewModelScope.launch { repo.disconnect() }
    }

    fun messageShown() = state.update { it.copy(message = null) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: SettingsViewModel, onTasteProfile: () -> Unit, onRequests: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var pickTime by remember { mutableStateOf(false) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    LaunchedEffect(ui.message) { ui.message?.let { snackbar.showSnackbar(it); vm.messageShown() } }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = { LargeTopAppBar(title = { Text("Settings", style = MaterialTheme.typography.headlineMedium) }, scrollBehavior = scroll) },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(onClick = onTasteProfile, shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Psychology, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("What aissist knows about me", style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("The taste profile learned from your feedback", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }

            Card(onClick = onRequests, shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.AddComment, null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Your requests", style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer)
                        Text("Extras aissist adds to items, like videos or abstracts", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer)
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                }
            }

            Section("About you") {
                OutlinedTextField(ui.about, vm::setAbout, label = { Text("In your own words") },
                    placeholder = { Text("Researcher in microbiome & cancer; loves small jazz clubs; has a balcony garden") },
                    minLines = 3, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                SettingRow(Icons.Filled.Place, "Location", ui.locationName ?: "Not set (needed for weather and local events)")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(ui.placeQuery, vm::setPlaceQuery, placeholder = { Text("Search a city") }, singleLine = true,
                        modifier = Modifier.weight(1f), shape = RoundedCornerShape(16.dp))
                    IconButton(onClick = vm::searchPlaces) { Icon(Icons.Filled.Search, "Search") }
                }
                ui.places.forEach { p ->
                    Text(p.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier
                        .fillMaxWidth()
                        .clickable { vm.pickPlace(p) }
                        .padding(vertical = 10.dp, horizontal = 4.dp))
                }
                SettingRow(Icons.Filled.Schedule, "Daily digest at", "${ui.runTime}  (${ui.timezone.ifBlank { "server time" }})",
                    onClick = { pickTime = true })
                OutlinedTextField(ui.language, vm::setLanguage, label = { Text("Language") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                Button(onClick = vm::save, enabled = ui.dirty, modifier = Modifier.align(Alignment.End)) { Text("Save") }
            }

            Section("This device") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Notifications, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(14.dp))
                    Text("Notify me when my digest is ready", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = ui.notifications, onCheckedChange = vm::setNotifications)
                }
                SettingRow(Icons.Filled.Refresh, "Prepare a fresh digest now", "Uses one of today's 3 manual refreshes",
                    onClick = vm::refreshNow)
                SettingRow(Icons.Filled.Cloud, "Server", ui.serverUrl +
                    if (ui.pendingFeedback > 0) "\n${ui.pendingFeedback} feedback events waiting to upload" else "")
                SettingRow(Icons.Filled.LinkOff, "Disconnect this device", "Removes the token and local cache",
                    onClick = { confirmDisconnect = true })
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    if (pickTime) {
        val (h, m) = ui.runTime.split(":").map { it.toIntOrNull() ?: 0 }.let { (it.getOrNull(0) ?: 6) to (it.getOrNull(1) ?: 30) }
        val state = rememberTimePickerState(initialHour = h, initialMinute = m, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            title = { Text("Daily digest time") },
            text = { TimePicker(state = state) },
            confirmButton = {
                TextButton(onClick = {
                    vm.setRunTime("%02d:%02d".format(state.hour, state.minute))
                    pickTime = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text("Cancel") } },
        )
    }
    if (confirmDisconnect) {
        AlertDialog(
            onDismissRequest = { confirmDisconnect = false },
            title = { Text("Disconnect?") },
            text = { Text("You'll need the setup link or token again to reconnect. Your history stays on the server.") },
            confirmButton = { TextButton(onClick = { confirmDisconnect = false; vm.disconnect() }) { Text("Disconnect") } },
            dismissButton = { TextButton(onClick = { confirmDisconnect = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun SettingRow(icon: ImageVector, title: String, subtitle: String, onClick: (() -> Unit)? = null) {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (onClick != null) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider(Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }
}
