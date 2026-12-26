package com.aissist.app.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.aissist.app.AissistApp
import com.aissist.app.AppContainer
import com.aissist.app.data.Repository
import com.aissist.app.data.api.Links
import com.aissist.app.sync.Notifications
import com.aissist.app.sync.SyncWorker
import com.aissist.app.ui.archive.ArchiveScreen
import com.aissist.app.ui.archive.ArchiveViewModel
import com.aissist.app.ui.digest.DigestScreen
import com.aissist.app.ui.digest.DigestViewModel
import com.aissist.app.ui.interests.InterestEditScreen
import com.aissist.app.ui.interests.InterestEditViewModel
import com.aissist.app.ui.interests.InterestsScreen
import com.aissist.app.ui.interests.InterestsViewModel
import com.aissist.app.ui.settings.SettingsScreen
import com.aissist.app.ui.settings.RequestsScreen
import com.aissist.app.ui.settings.RequestsViewModel
import com.aissist.app.ui.settings.SettingsViewModel
import com.aissist.app.ui.settings.SetupScreen
import com.aissist.app.ui.settings.TasteProfileScreen
import com.aissist.app.ui.settings.TasteProfileViewModel
import kotlinx.coroutines.launch

@Composable
fun appContainer(): AppContainer = (LocalContext.current.applicationContext as AissistApp).container

@Composable
fun AissistRoot(pendingSetup: Links.SetupLink?, onSetupConsumed: () -> Unit) {
    val container = appContainer()
    val settings by container.settings.flow.collectAsStateWithLifecycle(initialValue = null)
    val s = settings ?: run {
        Box(Modifier.fillMaxSize())
        return
    }

    if (pendingSetup != null) SetupLinkDialog(pendingSetup, container.repository, onSetupConsumed)

    if (!s.isConfigured) {
        SetupScreen(container.repository, initialUrl = pendingSetup?.url ?: "")
    } else {
        AskForNotifications()
        MainScaffold(container, s.userName)
    }
}

@Composable
private fun SetupLinkDialog(link: Links.SetupLink, repo: Repository, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Connect to aissist?") },
        text = { Text(error ?: "Server: ${link.url}") },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    runCatching { repo.connect(link.url, link.token) }
                        .onSuccess { SyncWorker.syncNow(context); onDone() }
                        .onFailure { error = Repository.friendlyError(it); busy = false }
                }
            }) { Text(if (busy) "Connecting…" else "Connect") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Cancel") } },
    )
}

@Composable
private fun AskForNotifications() {
    if (Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (!Notifications.canNotify(context)) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab("today", "Today", Icons.Filled.Today),
    Tab("archive", "Archive", Icons.Filled.History),
    Tab("interests", "Interests", Icons.Filled.Tune),
    Tab("settings", "Settings", Icons.Filled.Settings),
)

@Composable
private fun MainScaffold(container: AppContainer, userName: String?) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val repo = container.repository

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.navigationBars,
        bottomBar = {
            if (TABS.any { it.route == route }) {
                NavigationBar {
                    TABS.forEach { tab ->
                        NavigationBarItem(
                            selected = route == tab.route,
                            onClick = {
                                nav.navigate(tab.route) {
                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, null) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = "today", modifier = Modifier.padding(bottom = padding.calculateBottomPadding())) {
            composable("today") {
                DigestScreen(viewModel { DigestViewModel(repo, null) }, isToday = true, userName = userName)
            }
            composable("day/{date}") { e ->
                val date = e.arguments?.getString("date").orEmpty()
                DigestScreen(viewModel { DigestViewModel(repo, date) }, isToday = false, userName = userName, onBack = { nav.popBackStack() })
            }
            composable("archive") {
                ArchiveScreen(viewModel { ArchiveViewModel(repo) }, onOpenDay = { nav.navigate("day/$it") })
            }
            composable("interests") {
                InterestsScreen(viewModel { InterestsViewModel(repo) }, onEdit = { id -> nav.navigate("interest/${id ?: -1}") })
            }
            composable("interest/{id}") { e ->
                val id = e.arguments?.getString("id")?.toIntOrNull()?.takeIf { it >= 0 }
                InterestEditScreen(viewModel { InterestEditViewModel(repo, id) }, onDone = { nav.popBackStack() })
            }
            composable("settings") {
                SettingsScreen(viewModel { SettingsViewModel(repo, container.settings) },
                    onTasteProfile = { nav.navigate("profile") }, onRequests = { nav.navigate("requests") })
            }
            composable("requests") {
                RequestsScreen(viewModel { RequestsViewModel(repo) }, onBack = { nav.popBackStack() })
            }
            composable("profile") {
                TasteProfileScreen(viewModel { TasteProfileViewModel(repo) }, onBack = { nav.popBackStack() })
            }
        }
    }
}
