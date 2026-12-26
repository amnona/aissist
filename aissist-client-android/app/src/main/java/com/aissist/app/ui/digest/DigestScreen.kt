package com.aissist.app.ui.digest

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.WbTwilight
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aissist.app.ui.common.Categories
import com.aissist.app.ui.common.Fmt
import com.aissist.app.ui.common.IconBadge
import com.aissist.app.ui.common.ImpressionTracker
import com.aissist.app.ui.common.WeatherChip
import com.aissist.app.ui.common.accent
import com.aissist.app.ui.common.visibleFraction
import kotlinx.coroutines.delay
import java.time.LocalDateTime

private const val ITEM_KEY = "item:"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DigestScreen(vm: DigestViewModel, isToday: Boolean, userName: String?, onBack: (() -> Unit)? = null) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val snackbar = remember { SnackbarHostState() }
    var openItemId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(ui.message) {
        ui.message?.let {
            snackbar.showSnackbar(it)
            vm.clearMessage()
        }
    }
    TrackImpressions(listState) { vm.seen(it) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0),
        topBar = {
            if (onBack != null) {
                TopAppBar(
                    title = { Text(ui.date?.let { Fmt.relativeDay(it) } ?: "") },
                    navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                )
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = ui.refreshing,
            onRefresh = vm::refresh,
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            LazyColumn(
                state = listState,
                modifier = if (onBack == null) Modifier.statusBarsPadding() else Modifier,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 40.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item(key = "header") { DigestHeader(ui, isToday, userName, showDate = onBack == null) }
                if (ui.status == "running") item(key = "running") { PreparingBanner() }
                if (!ui.loading && ui.itemCount == 0 && ui.status != "running") {
                    item(key = "empty") { NothingYet(isToday, onGenerate = vm::generateNow) }
                }
                ui.groups.forEach { group ->
                    item(key = "cat:${group.category}") { CategoryHeader(group, Modifier.animateItem()) }
                    items(group.items, key = { ITEM_KEY + it.id }) { item ->
                        SwipeRateBox(onRate = { vm.rate(item, it) }, modifier = Modifier.animateItem()) {
                            ItemCard(item, onClick = { openItemId = item.id }, onRate = { vm.rate(item, it) })
                        }
                    }
                }
                if (ui.itemCount > 0) item(key = "footer") { CaughtUp() }
            }
        }
    }

    val open = openItemId?.let { ui.item(it) }
    if (open != null) {
        ItemDetailSheet(
            item = open,
            onClose = { dwell ->
                vm.opened(open.id, dwell)
                openItemId = null
            },
            onRate = { vm.rate(open, it) },
            onOpenLink = { vm.linkClicked(open.id) },
            onComment = { text, chips -> vm.comment(open.id, text, chips) },
            onHide = { vm.dismiss(open.id) },
        )
    }
}

/** Reports items that stay ≥60% visible for 1.5 s as "seen" (a passive feedback signal). */
@Composable
private fun TrackImpressions(listState: LazyListState, onSeen: (String) -> Unit) {
    val callback by rememberUpdatedState(onSeen)
    LaunchedEffect(listState) {
        val tracker = ImpressionTracker()
        while (true) {
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo.mapNotNull { li ->
                val key = li.key as? String ?: return@mapNotNull null
                if (!key.startsWith(ITEM_KEY)) return@mapNotNull null
                if (visibleFraction(li.offset, li.size, info.viewportStartOffset, info.viewportEndOffset) >= 0.6f) {
                    key.removePrefix(ITEM_KEY)
                } else null
            }.toSet()
            tracker.update(visible, SystemClock.elapsedRealtime()).forEach { callback(it) }
            delay(400)
        }
    }
}

@Composable
private fun DigestHeader(ui: DigestUi, isToday: Boolean, userName: String?, showDate: Boolean) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp)) {
        if (showDate) {
            val (weekday, dayMonth) = Fmt.dayHeader(ui.date ?: java.time.LocalDate.now().toString())
            Text(weekday, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            Text(dayMonth, style = MaterialTheme.typography.displaySmall)
            if (isToday) {
                val greeting = Fmt.greeting(LocalDateTime.now().hour) + (userName?.let { ", ${it.replaceFirstChar { c -> c.uppercase() }}" } ?: "")
                Text(greeting, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(14.dp))
        }
        ui.weather?.let {
            WeatherChip(it)
            Spacer(Modifier.height(14.dp))
        }
        ui.headline?.let { HeadlineCard(it, ui.itemCount) }
    }
}

@Composable
private fun HeadlineCard(headline: String, count: Int) {
    val c = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(30.dp))
            .background(Brush.linearGradient(listOf(c.primaryContainer, c.tertiaryContainer)))
            .padding(22.dp),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AutoAwesome, null, tint = c.onPrimaryContainer, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (count == 1) "1 THING FOR YOU" else "$count THINGS FOR YOU", style = MaterialTheme.typography.labelSmall,
                    color = c.onPrimaryContainer)
            }
            Spacer(Modifier.height(10.dp))
            Text(headline, style = MaterialTheme.typography.headlineSmall, color = c.onPrimaryContainer)
        }
    }
}

@Composable
private fun CategoryHeader(group: CategoryGroup, modifier: Modifier = Modifier) {
    val style = Categories.of(group.category)
    Row(modifier.padding(top = 10.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconBadge(style.icon, style.accent(), size = 32)
        Spacer(Modifier.width(10.dp))
        Text(style.label, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.width(8.dp))
        Text("${group.items.size}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PreparingBanner() {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = MaterialTheme.colorScheme.onSecondaryContainer)
            Spacer(Modifier.width(14.dp))
            Text("aissist is reading the news, feeds and papers for you…", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

@Composable
private fun NothingYet(isToday: Boolean, onGenerate: () -> Unit) {
    com.aissist.app.ui.common.EmptyState(
        icon = Icons.Filled.WbTwilight,
        title = if (isToday) "Nothing here yet" else "Nothing on this day",
        body = if (isToday) "Your digest is prepared every morning. You can also ask for one now." else "No items were kept for this day.",
        action = if (isToday) ({ Button(onClick = onGenerate) { Text("Prepare my digest now") } }) else null,
    )
}

@Composable
private fun CaughtUp() {
    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("✦", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.secondary)
        Text("You're all caught up", style = MaterialTheme.typography.titleMedium)
        Text("Swipe right for more like this, left for less.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
