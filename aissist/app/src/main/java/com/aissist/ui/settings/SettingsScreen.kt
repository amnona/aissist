package com.aissist.ui.settings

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
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aissist.AppContainer
import com.aissist.data.CalendarEvents
import com.aissist.data.CalendarInfo
import com.aissist.data.CalendarTarget
import com.aissist.data.InterestResult
import com.aissist.data.RefreshState
import com.aissist.data.Repository
import com.aissist.data.RunSummary
import com.aissist.ui.common.CalendarChooserDialog
import com.aissist.ui.common.Fmt
import com.aissist.ui.common.rememberCalendarAccess
import com.aissist.data.SettingsStore
import com.aissist.data.Place
import com.aissist.data.UserProfile
import com.aissist.data.ProfilePatch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUi(
    val loading: Boolean = true,
    val notifications: Boolean = true,
    val hasApiKey: Boolean = false,
    val keyInfo: String? = null,
    val costMonth: Double = 0.0,
    val me: UserProfile? = null,
    val name: String = "",
    val about: String = "",
    val language: String = "English",
    val runTime: String = "06:30",
    val locationName: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val timezone: String = "",
    val model: String = "",
    val searchModel: String = "",
    val profileModel: String = "",
    val placeQuery: String = "",
    val places: List<Place> = emptyList(),
    val refresh: RefreshState = RefreshState(),
    val calendarTarget: CalendarTarget = CalendarTarget.Auto,
    val calendarSummary: String = "",
    /** The calendar chooser is open with these calendars. */
    val calendarChoices: List<CalendarInfo>? = null,
    val message: String? = null,
    /** The message is about a refresh: offer to open Today. */
    val messageShowsToday: Boolean = false,
) {
    val dirty: Boolean
        get() = me != null && (name != me.name || about != me.about || language != me.language || runTime != me.dailyRunTime ||
            locationName != me.locationName || lat != me.lat || lon != me.lon || timezone != me.timezone)

    val modelsDirty: Boolean
        get() = me != null && (model != me.model || searchModel != me.searchModel || profileModel != me.profileModel)
}

class SettingsViewModel(private val repo: Repository, private val settings: SettingsStore) : ViewModel() {
    private val state = MutableStateFlow(SettingsUi())
    val ui: StateFlow<SettingsUi> = state

    init {
        viewModelScope.launch {
            settings.flow.collect { s ->
                val keyChanged = s.hasApiKey != state.value.hasApiKey
                state.update { it.copy(notifications = s.notifications, hasApiKey = s.hasApiKey) }
                if (keyChanged && s.hasApiKey) loadKeyInfo()
            }
        }
        watchRefresh()
        // A profile change from another phone (cloud sync) shows up here too.
        viewModelScope.launch {
            repo.profileFlow().collect { me -> if (!state.value.dirty && !state.value.modelsDirty) state.update { it.fromUser(me) } }
        }
        load()
    }

    /** Keeps the refresh row current, and says so when a refresh finishes. */
    private fun watchRefresh() {
        viewModelScope.launch {
            var watching: String? = null
            repo.refreshState().collect { r ->
                state.update { it.copy(refresh = r) }
                val running = r.running?.runId
                if (running != null) {
                    watching = running
                    return@collect
                }
                val done = r.current
                if (watching != null && done != null && done.runId == watching) {
                    state.update { it.copy(message = RunSummary.finishedMessage(done), messageShowsToday = true) }
                }
                watching = null
            }
        }
    }

    fun loadKeyInfo() {
        viewModelScope.launch {
            val month = java.time.LocalDate.now().withDayOfMonth(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val cost = runCatching { repo.costSince(month) }.getOrDefault(0.0)
            val info = runCatching { repo.keyInfo() }.fold(
                onSuccess = { k ->
                    val used = k.usageUsd?.let { "Used so far: $%.2f".format(it) }
                    val limit = k.limitUsd?.let { " of $%.2f".format(it) }.orEmpty()
                    used?.plus(limit)
                },
                onFailure = { Repository.friendlyError(it) },
            )
            state.update { it.copy(costMonth = cost, keyInfo = info) }
        }
    }

    fun load() {
        viewModelScope.launch {
            runCatching { repo.me() }
                .onSuccess { me -> state.update { it.fromUser(me).copy(loading = false) } }
                .onFailure { e -> state.update { it.copy(loading = false, message = Repository.friendlyError(e)) } }
        }
    }

    private fun SettingsUi.fromUser(me: UserProfile) = copy(
        me = me, name = me.name, about = me.about, model = me.model, searchModel = me.searchModel, profileModel = me.profileModel, language = me.language, runTime = me.dailyRunTime,
        locationName = me.locationName, lat = me.lat, lon = me.lon, timezone = me.timezone,
    )

    fun setName(v: String) = state.update { it.copy(name = v) }
    fun setAbout(v: String) = state.update { it.copy(about = v) }
    fun setModel(v: String) = state.update { it.copy(model = v) }
    fun setSearchModel(v: String) = state.update { it.copy(searchModel = v) }
    fun setProfileModel(v: String) = state.update { it.copy(profileModel = v) }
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

    fun pickPlace(p: Place) = state.update {
        it.copy(locationName = p.label, lat = p.lat, lon = p.lon, timezone = p.timezone ?: it.timezone, places = emptyList(), placeQuery = "")
    }

    fun save() {
        val s = state.value
        viewModelScope.launch {
            runCatching {
                repo.patchMe(ProfilePatch(name = s.name.trim(), about = s.about, language = s.language.trim().ifBlank { "English" },
                    dailyRunTime = s.runTime, locationName = s.locationName, lat = s.lat, lon = s.lon,
                    timezone = s.timezone.ifBlank { null }))
            }.onSuccess { me -> state.update { it.fromUser(me).copy(message = "Saved") } }
                .onFailure { e -> state.update { it.copy(message = Repository.friendlyError(e)) } }
        }
    }

    fun saveModels() {
        val s = state.value
        viewModelScope.launch {
            runCatching {
                repo.patchMe(ProfilePatch(model = s.model.trim().ifBlank { UserProfile.DEFAULT_MODEL },
                    searchModel = s.searchModel.trim().ifBlank { UserProfile.DEFAULT_MODEL },
                    profileModel = s.profileModel.trim().ifBlank { UserProfile.DEFAULT_PROFILE_MODEL }))
            }.onSuccess { me -> state.update { it.fromUser(me).copy(message = "Models saved") } }
                .onFailure { e -> state.update { it.copy(message = Repository.friendlyError(e)) } }
        }
    }

    fun say(msg: String) = state.update { it.copy(message = msg) }

    fun setNotifications(on: Boolean) {
        viewModelScope.launch { settings.setNotifications(on) }
    }

    fun refreshNow() {
        viewModelScope.launch {
            val msg = runCatching { repo.startRun() }.getOrElse { Repository.friendlyError(it) }
            state.update { it.copy(message = msg, messageShowsToday = true) }
        }
    }

    fun messageShown() = state.update { it.copy(message = null, messageShowsToday = false) }

    /** Updates the "Calendar for events" line (calendars can change outside the app). */
    fun refreshCalendar() {
        viewModelScope.launch {
            val target = settings.current().calendarTarget
            val calendars = if (repo.hasCalendarAccess()) repo.calendars() else null
            state.update { it.copy(calendarTarget = target, calendarSummary = CalendarEvents.targetSummary(target, calendars)) }
        }
    }

    fun openCalendarChooser() {
        viewModelScope.launch {
            val calendars = repo.calendars()
            state.update { it.copy(calendarChoices = calendars) }
        }
    }

    fun closeCalendarChooser() = state.update { it.copy(calendarChoices = null) }

    fun setCalendarTarget(target: CalendarTarget) {
        closeCalendarChooser()
        viewModelScope.launch {
            repo.setCalendarTarget(target)
            refreshCalendar()
        }
    }

    suspend fun calendars(): List<CalendarInfo> = repo.calendars()

    fun requestCalendarSync(calendars: List<CalendarInfo>) = repo.requestCalendarSync(calendars)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    vm: SettingsViewModel,
    container: AppContainer,
    onOpenToday: () -> Unit,
    onInterests: () -> Unit,
    onTasteProfile: () -> Unit,
    onRequests: () -> Unit,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val cloudVm = viewModel { CloudSyncViewModel(container.cloud, container.settings, container.repository) }
    var editKey by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var pickTime by remember { mutableStateOf(false) }
    val chooseCalendar = rememberCalendarAccess { vm.openCalendarChooser() }
    LifecycleResumeEffect(vm) {
        vm.refreshCalendar()
        onPauseOrDispose { }
    }
    LaunchedEffect(ui.message) {
        val msg = ui.message ?: return@LaunchedEffect
        val result = snackbar.showSnackbar(msg, actionLabel = if (ui.messageShowsToday) "Show" else null,
            duration = SnackbarDuration.Short)
        vm.messageShown()
        if (result == SnackbarResult.ActionPerformed) onOpenToday()
    }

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
            val c = MaterialTheme.colorScheme
            LinkCard(Icons.Filled.Tune, "Your interests", "What aissist looks for every day",
                c.secondaryContainer, c.onSecondaryContainer, onInterests)
            LinkCard(Icons.Filled.Psychology, "What aissist knows about me", "The taste profile learned from your feedback",
                c.primaryContainer, c.onPrimaryContainer, onTasteProfile)
            LinkCard(Icons.Filled.AddComment, "Your requests", "Extras aissist adds to items, like videos or abstracts",
                c.tertiaryContainer, c.onTertiaryContainer, onRequests)

            Section("About you") {
                OutlinedTextField(ui.name, vm::setName, label = { Text("Your name") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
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
                SettingRow(Icons.Filled.Schedule, "Daily digest at", "${ui.runTime}  (${ui.timezone.ifBlank { "phone time" }})",
                    onClick = { pickTime = true })
                OutlinedTextField(ui.language, vm::setLanguage, label = { Text("Language") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                Button(onClick = vm::save, enabled = ui.dirty, modifier = Modifier.align(Alignment.End)) { Text("Save") }
            }

            Section("OpenRouter") {
                SettingRow(Icons.Filled.Key, if (ui.hasApiKey) "API key saved" else "Add your API key",
                    if (ui.hasApiKey) (ui.keyInfo ?: "Stored encrypted on this phone") else "Needed to prepare digests",
                    onClick = { editKey = true })
                SettingRow(Icons.Filled.Payments, "Spent this month", Fmt.usd(ui.costMonth) + " on digests (model calls and web searches)")
                Text("Models (OpenRouter ids)", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(ui.model, vm::setModel, label = { Text("Picks and headline") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                OutlinedTextField(ui.searchModel, vm::setSearchModel, label = { Text("Web search") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                OutlinedTextField(ui.profileModel, vm::setProfileModel, label = { Text("Taste profile") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp))
                Button(onClick = vm::saveModels, enabled = ui.modelsDirty, modifier = Modifier.align(Alignment.End)) { Text("Save models") }
            }

            Section("Cloud sync") {
                CloudSyncSection(cloudVm, onMessage = vm::say)
            }

            Section("This device") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Notifications, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(14.dp))
                    Text("Notify me when my digest is ready", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = ui.notifications, onCheckedChange = vm::setNotifications)
                }
                RefreshRow(ui.refresh, onRefresh = vm::refreshNow, onOpenToday = onOpenToday)
                SettingRow(Icons.Filled.CalendarMonth, "Calendar for events", ui.calendarSummary.ifBlank { "Where “Add to calendar” puts events" },
                    onClick = { chooseCalendar("settings") })
                SettingRow(Icons.Filled.Download, "Import from an aissist server", "Interests, requests and history from the server version",
                    onClick = { importing = true })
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
    ui.calendarChoices?.let { calendars ->
        CalendarChooserDialog(
            calendars = calendars,
            forItem = false,
            current = ui.calendarTarget,
            reload = vm::calendars,
            requestSync = vm::requestCalendarSync,
            onPick = { target, _ -> vm.setCalendarTarget(target) },
            onDismiss = vm::closeCalendarChooser,
        )
    }
    if (editKey) ApiKeyDialog(container.repository, onDismiss = { editKey = false }, onSaved = { vm.say(it); vm.loadKeyInfo() })
    if (importing) {
        ImportServerDialog(container.serverImport, initial = null, onDismiss = { importing = false }) {
            importing = false
            vm.say(it)
        }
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

/**
 * "Refresh suggestions now", with what is happening: waiting to start, how far a running refresh
 * has got, or when the last one ran and how it went (tap it to see Today).
 */
@Composable
private fun RefreshRow(r: RefreshState, onRefresh: () -> Unit, onOpenToday: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val running = r.running
    val last = r.current
    val status = when {
        running != null -> "Running now · " + (RunSummary.interestsLine(running.results) ?: "started " + Fmt.dayAndTime(running.startedAt))
        r.queued -> "Starting… (it needs a network connection)"
        last != null -> buildString {
            append("Last: ").append(Fmt.dayAndTime(last.finishedAt ?: last.startedAt))
            append(" · ").append(RunSummary.triggerLabel(last.trigger).lowercase()).append(" · ")
            if (last.status == "failed") {
                append("failed")
            } else {
                append(RunSummary.itemCount(last.nItems))
                val nFailed = last.results.count { it.status == InterestResult.FAILED }
                if (nFailed > 0) append(" · ").append(if (nFailed == 1) "1 interest failed" else "$nFailed interests failed")
            }
        }
        else -> null
    }
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = if (r.busy) onOpenToday else onRefresh)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (r.busy) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
            } else {
                Icon(Icons.Filled.Refresh, null, tint = c.onSurfaceVariant)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(if (r.busy) "Refreshing suggestions…" else "Refresh suggestions now", style = MaterialTheme.typography.bodyLarge)
                Text(
                    if (r.busy) "Tap to follow it on Today" else "Runs every interest again (costs a few cents)",
                    style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant,
                )
                status?.let {
                    val failed = last != null && running == null && !r.queued &&
                        (last.status == "failed" || last.results.any { x -> x.status == InterestResult.FAILED })
                    Text(it, style = MaterialTheme.typography.labelMedium, color = if (failed) c.error else c.primary,
                        modifier = Modifier.padding(top = 2.dp))
                }
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = c.onSurfaceVariant)
        }
        HorizontalDivider(Modifier.padding(top = 6.dp), color = c.outlineVariant.copy(alpha = 0.5f))
    }
}

/** A tappable card that opens another screen. */
@Composable
private fun LinkCard(icon: ImageVector, title: String, subtitle: String, container: Color, content: Color, onClick: () -> Unit) {
    Card(onClick = onClick, shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = container)) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = content, modifier = Modifier.size(30.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = content)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = content)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = content)
        }
    }
}
