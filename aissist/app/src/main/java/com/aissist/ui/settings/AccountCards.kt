package com.aissist.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aissist.data.Repository
import com.aissist.data.ServerImport
import com.aissist.data.SettingsStore
import com.aissist.sync.CloudSync
import com.aissist.ui.common.Fmt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

// ---------------------------------------------------------------------- cloud sync

enum class SyncPhase { UNAVAILABLE, OFF, NEEDS_KEY, ON }

data class CloudUi(
    val phase: SyncPhase = SyncPhase.OFF,
    val email: String? = null,
    /** In NEEDS_KEY: does the account already have a passphrase (another device chose it)? null = checking. */
    val cloudHasKey: Boolean? = null,
    val busy: Boolean = false,
    val message: String? = null,
    val lastSyncAt: Long? = null,
    val lastError: String? = null,
    val pending: Int = 0,
)

class CloudSyncViewModel(private val cloud: CloudSync, private val settings: SettingsStore, repo: Repository) : ViewModel() {
    private val state = MutableStateFlow(CloudUi(phase = if (cloud.available) SyncPhase.OFF else SyncPhase.UNAVAILABLE))
    val ui: StateFlow<CloudUi> = state

    init {
        if (cloud.available) {
            viewModelScope.launch {
                settings.flow.collect { s ->
                    state.update { it.copy(lastSyncAt = s.lastSyncAt, lastError = s.lastSyncError) }
                    refreshPhase(s.syncOn, s.syncEmail)
                }
            }
            viewModelScope.launch { repo.pendingSync().collect { n -> state.update { it.copy(pending = n) } } }
        }
    }

    private fun refreshPhase(syncOn: Boolean, email: String?) {
        val account = cloud.account()
        when {
            syncOn -> state.update { it.copy(phase = SyncPhase.ON, email = email ?: account?.email) }
            account != null -> {
                val wasNeeding = state.value.phase == SyncPhase.NEEDS_KEY
                state.update { it.copy(phase = SyncPhase.NEEDS_KEY, email = account.email) }
                if (!wasNeeding || state.value.cloudHasKey == null) checkCloudKey()
            }
            else -> state.update { it.copy(phase = SyncPhase.OFF, email = null, cloudHasKey = null) }
        }
    }

    private fun checkCloudKey() {
        viewModelScope.launch {
            state.update { it.copy(cloudHasKey = null) }
            runCatching { cloud.hasCloudKey() }
                .onSuccess { has -> state.update { it.copy(cloudHasKey = has) } }
                .onFailure { e -> state.update { it.copy(message = Repository.friendlyError(e)) } }
        }
    }

    private fun act(success: String? = null, block: suspend () -> Unit) {
        if (state.value.busy) return
        viewModelScope.launch {
            state.update { it.copy(busy = true) }
            val msg = try {
                block()
                success
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Repository.friendlyError(e)
            }
            state.update { it.copy(busy = false, message = msg) }
            val s = settings.current()
            refreshPhase(s.syncOn, s.syncEmail)
        }
    }

    fun signIn(activity: Activity) = act { cloud.signIn(activity) }

    fun createKey(passphrase: String) = act("Sync is on. This phone's data is being encrypted and uploaded.") {
        cloud.createKey(passphrase)
        cloud.syncNow()
    }

    fun unlock(passphrase: String) = act("Sync is on. Your data is coming in.") {
        cloud.unlock(passphrase)
        cloud.syncNow()
    }

    fun syncNow() = act("Synced") {
        val r = cloud.syncNow()
        if (r.unreadable > 0) error("${r.unreadable} records couldn't be read")
    }

    fun turnOff() = act("Sync is off on this phone") { cloud.turnOff() }

    fun erase() = act("The cloud copy was erased. Turn sync on again to start fresh.") { cloud.eraseCloud() }

    fun messageShown() = state.update { it.copy(message = null) }
}

/** The cloud sync controls, used in Settings and on the setup screen ("restore"). */
@Composable
fun CloudSyncSection(vm: CloudSyncViewModel, onMessage: (String) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var passphraseDialog by remember { mutableStateOf<Boolean?>(null) } // true = create, false = unlock
    var confirmErase by remember { mutableStateOf(false) }
    var confirmOff by remember { mutableStateOf(false) }
    LaunchedEffect(ui.message) { ui.message?.let { onMessage(it); vm.messageShown() } }

    val c = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (ui.phase) {
            SyncPhase.UNAVAILABLE -> StatusLine(Icons.Filled.CloudOff, "Not set up in this build",
                "Cloud sync needs a Firebase project (google-services.json). See the README.")
            SyncPhase.OFF -> {
                StatusLine(Icons.Filled.Lock, "End-to-end encrypted",
                    "Keeps phones in step through your Google account. Everything is encrypted on the phone with a passphrase only you know, so Google stores only scrambled data.")
                Button(onClick = { context.findActivity()?.let(vm::signIn) }, enabled = !ui.busy) {
                    BusyOr(ui.busy) { Text("Sign in with Google") }
                }
            }
            SyncPhase.NEEDS_KEY -> {
                StatusLine(Icons.Filled.Lock, ui.email ?: "Signed in",
                    when (ui.cloudHasKey) {
                        null -> "Checking your cloud copy…"
                        true -> "This account already has a sync passphrase. Enter it to unlock your data on this phone."
                        false -> "Choose a sync passphrase. It encrypts everything before it leaves the phone."
                    })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { passphraseDialog = ui.cloudHasKey == false }, enabled = !ui.busy && ui.cloudHasKey != null) {
                        BusyOr(ui.busy) { Text(if (ui.cloudHasKey == true) "Enter passphrase" else "Choose passphrase") }
                    }
                    TextButton(onClick = vm::turnOff, enabled = !ui.busy) { Text("Sign out") }
                }
            }
            SyncPhase.ON -> {
                val status = buildString {
                    append(ui.email ?: "On")
                    append("\n")
                    append(ui.lastSyncAt?.let { "Last synced ${Fmt.ago(it)}" } ?: "Not synced yet")
                    if (ui.pending > 0) append(" · ${ui.pending} changes to upload")
                    ui.lastError?.let { append("\n⚠ $it") }
                }
                StatusLine(Icons.Filled.CloudDone, "Sync is on", status, tint = if (ui.lastError != null) c.error else c.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = vm::syncNow, enabled = !ui.busy) {
                        BusyOr(ui.busy) {
                            Icon(Icons.Filled.CloudSync, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Sync now")
                        }
                    }
                    TextButton(onClick = { confirmOff = true }, enabled = !ui.busy) { Text("Turn off") }
                }
            }
        }
    }

    passphraseDialog?.let { create ->
        PassphraseDialog(
            create = create,
            onDismiss = { passphraseDialog = null },
            onSubmit = { p -> passphraseDialog = null; if (create) vm.createKey(p) else vm.unlock(p) },
            onForgot = { passphraseDialog = null; confirmErase = true },
        )
    }
    if (confirmOff) {
        AlertDialog(
            onDismissRequest = { confirmOff = false },
            title = { Text("Turn sync off?") },
            text = { Text("This phone keeps all its data but stops syncing. The encrypted cloud copy stays for your other devices.") },
            confirmButton = { TextButton(onClick = { confirmOff = false; vm.turnOff() }) { Text("Turn off") } },
            dismissButton = { TextButton(onClick = { confirmOff = false }) { Text("Cancel") } },
        )
    }
    if (confirmErase) {
        AlertDialog(
            onDismissRequest = { confirmErase = false },
            title = { Text("Erase the cloud copy?") },
            text = {
                Text("Without the passphrase nobody can read the cloud copy, not even you. Erasing it deletes it for good; " +
                    "what is on this phone stays. Then you can turn sync on with a new passphrase.")
            },
            confirmButton = { TextButton(onClick = { confirmErase = false; vm.erase() }) { Text("Erase", color = c.error) } },
            dismissButton = { TextButton(onClick = { confirmErase = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun BusyOr(busy: Boolean, content: @Composable () -> Unit) {
    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Row(verticalAlignment = Alignment.CenterVertically) { content() }
}

@Composable
private fun StatusLine(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String,
                       tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PassphraseDialog(create: Boolean, onDismiss: () -> Unit, onSubmit: (String) -> Unit, onForgot: () -> Unit) {
    var pass by rememberSaveable { mutableStateOf("") }
    var again by rememberSaveable { mutableStateOf("") }
    var show by rememberSaveable { mutableStateOf(false) }
    val tooShort = pass.length < 8
    val mismatch = create && again.isNotEmpty() && again != pass
    val visual = if (show) VisualTransformation.None else PasswordVisualTransformation()
    val eye: @Composable () -> Unit = {
        IconButton(onClick = { show = !show }) { Icon(if (show) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, "Show") }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (create) "Choose a sync passphrase" else "Enter your sync passphrase") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (create) "You'll type it once on each new phone. Write it down: if it's lost, the cloud copy can't be read by anyone."
                    else "The one you chose when you first turned sync on.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(pass, { pass = it }, label = { Text("Passphrase") }, singleLine = true,
                    visualTransformation = visual, trailingIcon = eye, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), shape = RoundedCornerShape(14.dp),
                    supportingText = { if (create && pass.isNotEmpty() && tooShort) Text("At least 8 characters") })
                if (create) {
                    OutlinedTextField(again, { again = it }, label = { Text("Again") }, singleLine = true,
                        visualTransformation = visual, modifier = Modifier.fillMaxWidth(), isError = mismatch,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), shape = RoundedCornerShape(14.dp),
                        supportingText = { if (mismatch) Text("The two don't match") })
                } else {
                    TextButton(onClick = onForgot) { Text("Forgot it?") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(pass) }, enabled = if (create) !tooShort && again == pass else pass.isNotEmpty()) {
                Text(if (create) "Turn on sync" else "Unlock")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------------- OpenRouter key

/** The OpenRouter key field with a link to get one. Calls [onSaved] once OpenRouter accepted it. */
@Composable
fun ApiKeyForm(repo: Repository, buttonText: String, onSaved: (String) -> Unit) {
    var key by rememberSaveable { mutableStateOf("") }
    var show by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = key, onValueChange = { key = it; error = null },
            label = { Text("OpenRouter API key") }, placeholder = { Text("sk-or-v1-…") },
            singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                IconButton(onClick = { show = !show }) { Icon(if (show) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, "Show") }
            },
            isError = error != null,
            supportingText = { error?.let { Text(it) } },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { uri.openUri("https://openrouter.ai/keys") }) { Text("Get a key at openrouter.ai") }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = {
                    busy = true
                    scope.launch {
                        runCatching { repo.setApiKey(key) }
                            .onSuccess { info ->
                                key = ""
                                onSaved(info.limitUsd?.let { "Key saved. Credit used: $%.2f of $%.2f".format(info.usageUsd ?: 0.0, it) } ?: "Key saved")
                            }
                            .onFailure { error = Repository.friendlyError(it) }
                        busy = false
                    }
                },
                enabled = !busy && key.isNotBlank(),
            ) { if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(buttonText) }
        }
    }
}

@Composable
fun ApiKeyDialog(repo: Repository, onDismiss: () -> Unit, onSaved: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("OpenRouter API key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("aissist calls the models with your own key. It is stored encrypted on this phone" +
                    " (and in your encrypted cloud copy if sync is on).", style = MaterialTheme.typography.bodyMedium)
                ApiKeyForm(repo, "Save") { onSaved(it); onDismiss() }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------------- import from server

@Composable
fun ImportServerDialog(importer: ServerImport, initial: ServerImport.Link?, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var url by rememberSaveable { mutableStateOf(initial?.url.orEmpty()) }
    var token by rememberSaveable { mutableStateOf(initial?.token.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Import from an aissist server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Copies your profile, interests, requests, taste profile and every past item with your feedback " +
                    "from the server version of aissist. The server must be running. Nothing is changed there.",
                    style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(url, { url = it; error = null }, label = { Text("Server address") },
                    placeholder = { Text("https://mymac.tailnet.ts.net") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), shape = RoundedCornerShape(14.dp))
                OutlinedTextField(token, { token = it; error = null }, label = { Text("Token") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && url.isNotBlank() && token.isNotBlank(),
                onClick = {
                    busy = true
                    scope.launch {
                        runCatching { importer.import(url, token) }
                            .onSuccess { s ->
                                onDone("Imported ${s.interests} interests, ${s.requests} requests and ${s.items} items from ${s.days} days")
                            }
                            .onFailure { error = Repository.friendlyError(it); busy = false }
                    }
                },
            ) { Text(if (busy) "Importing…" else "Import") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } },
    )
}
