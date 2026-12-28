package com.aissist.ui.digest

import android.os.SystemClock
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WbTwilight
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aissist.data.ItemEntity
import com.aissist.ui.common.CalendarChooserDialog
import com.aissist.ui.common.Categories
import com.aissist.ui.common.Fmt
import com.aissist.ui.common.IconBadge
import com.aissist.ui.common.ImpressionTracker
import com.aissist.ui.common.Sources
import com.aissist.ui.common.WeatherChip
import com.aissist.ui.common.accent
import com.aissist.ui.common.rememberCalendarAccess
import com.aissist.ui.common.startCalendarActivity
import com.aissist.ui.common.visibleFraction
import kotlinx.coroutines.delay
import java.time.LocalDateTime

private const val ITEM_KEY = "item:"

/**
 * One day's digest. The filter sheet's visibility is hoisted so Today can open it from the bottom bar;
 * [filterFab] adds a floating Filter button instead, for screens without that bar.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DigestScreen(
    vm: DigestViewModel,
    isToday: Boolean,
    userName: String?,
    showFilters: Boolean,
    onShowFilters: (Boolean) -> Unit,
    onBack: (() -> Unit)? = null,
    filterFab: Boolean = false,
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val snackbar = remember { SnackbarHostState() }
    var openItemId by rememberSaveable { mutableStateOf<String?>(null) }
    // The pager pages through the list as it was when the item was opened.
    var openIds by remember { mutableStateOf<List<String>?>(null) }
    var askFor by remember { mutableStateOf<ItemEntity?>(null) }
    // The item the pager last settled on; the list follows it behind the sheet.
    var pagedTo by remember { mutableStateOf<String?>(null) }
    var summaryExpanded by rememberSaveable { mutableStateOf(true) }
    val latestUi by rememberUpdatedState(ui)
    val density = LocalDensity.current
    val bottomPadding = if (filterFab) 110.dp else 24.dp

    LaunchedEffect(pagedTo) {
        val id = pagedTo ?: return@LaunchedEffect
        val u = latestUi
        val pos = u.items.indexOfFirst { it.id == id }
        if (pos < 0) return@LaunchedEffect
        with(density) {
            listState.bringIntoView(
                index = u.rowsAboveItems() + pos,
                key = ITEM_KEY + id,
                topClearPx = (if (u.filter != null) 64.dp else 0.dp).roundToPx(),
                bottomClearPx = (bottomPadding - 24.dp).roundToPx(),
                marginPx = 12.dp.roundToPx(),
            )
        }
    }

    LaunchedEffect(ui.message, ui.undoCalendar) {
        val msg = ui.message ?: return@LaunchedEffect
        val undo = ui.undoCalendar
        val result = snackbar.showSnackbar(
            msg, actionLabel = if (undo != null) "Undo" else null,
            duration = if (undo != null) SnackbarDuration.Long else SnackbarDuration.Short,
        )
        vm.clearMessage()
        if (result == SnackbarResult.ActionPerformed && undo != null) vm.undoCalendar(undo)
    }
    TrackImpressions(listState) { vm.seen(it) }

    val context = LocalContext.current
    val addToCalendar = rememberCalendarAccess { vm.addToCalendar(it) }
    val calendarChoice by vm.calendarChoice.collectAsStateWithLifecycle()
    LaunchedEffect(vm) {
        vm.calendarIntents.collect { if (!startCalendarActivity(context, it)) vm.say("No calendar app on this phone") }
    }
    LifecycleResumeEffect(vm) {
        vm.checkCalendar()
        onPauseOrDispose { }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0),
        floatingActionButton = {
            if (filterFab && ui.itemCount > 0 && ui.filters.size > 1) {
                ExtendedFloatingActionButton(
                    onClick = { onShowFilters(true) },
                    icon = { Icon(Icons.Filled.FilterList, null) },
                    text = { Text("Filter") },
                )
            }
        },
        floatingActionButtonPosition = FabPosition.Center,
        topBar = {
            if (onBack != null) {
                TopAppBar(
                    title = { Text(ui.summary?.let { Fmt.dayAndTime(it.finishedAt ?: it.startedAt) } ?: "") },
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
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomPadding),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // The rows above the items must match rowsAboveItems().
                item(key = "header") {
                    DigestHeader(
                        ui, isToday, userName, showDate = onBack == null,
                        summaryExpanded = summaryExpanded,
                        onToggleSummary = { summaryExpanded = !summaryExpanded },
                        onPickInterest = { key -> vm.setFilter(if (ui.filter?.key == key) null else key) },
                        onRetry = if (isToday) vm::generateNow else null,
                    )
                }
                ui.filter?.let { f ->
                    stickyHeader(key = "filter") { StopFilterPill(f, onStop = { vm.setFilter(null) }) }
                }
                if (ui.showNothingYet) item(key = "empty") { NothingYet(isToday, onGenerate = vm::generateNow) }
                if (ui.showNothingNew) item(key = "nothing-new") { NothingNew(ui, isToday) }
                ui.filter?.takeIf { ui.showNothingInFilter }?.let { f ->
                    item(key = "filtered-empty") { NothingInFilter(f.title) }
                }
                items(ui.items, key = { ITEM_KEY + it.id }) { item ->
                    SwipeRateBox(onRate = { vm.rate(item, it) }, modifier = Modifier.animateItem()) {
                        ItemCard(
                            item,
                            onClick = {
                                openIds = ui.items.map { it.id }
                                openItemId = item.id
                            },
                            onRate = { vm.rate(item, it) },
                            inCalendar = item.id in ui.inCalendar,
                            onAddToCalendar = { addToCalendar(item.id) },
                        )
                    }
                }
                if (ui.items.isNotEmpty()) item(key = "footer") { CaughtUp() }
            }
        }
    }

    val openId = openItemId
    if (openId != null && ui.item(openId) != null) {
        ItemPagerSheet(
            ids = openIds ?: ui.items.map { it.id }.ifEmpty { listOf(openId) },
            startId = openId,
            lookup = { ui.item(it) },
            onClose = { openItemId = null; openIds = null; pagedTo = null },
            onViewed = vm::viewed,
            onRate = { item, rating -> vm.rate(item, rating) },
            onOpenLink = vm::linkClicked,
            onComment = vm::comment,
            onHide = vm::dismiss,
            onAskForMore = { askFor = it },
            onPageChanged = { pagedTo = it },
            inCalendar = { it in ui.inCalendar },
            onAddToCalendar = addToCalendar,
            snackbar = snackbar,
        )
    }
    calendarChoice?.let { c ->
        CalendarChooserDialog(
            calendars = c.calendars,
            forItem = true,
            reload = vm::calendars,
            requestSync = vm::requestCalendarSync,
            onPick = { target, rememberIt -> vm.chooseCalendar(c.itemId, target, rememberIt) },
            onDismiss = vm::dismissCalendarChoice,
        )
    }
    askFor?.let { item ->
        AskForMoreDialog(
            item = item,
            onDismiss = { askFor = null },
            onSubmit = { text, interestId -> vm.addRequest(text, interestId, item.id); askFor = null },
        )
    }
    if (showFilters) {
        FilterSheet(
            filters = ui.filters,
            total = ui.itemCount,
            selected = ui.filter?.key,
            onPick = { key ->
                vm.setFilter(key)
                onShowFilters(false)
            },
            onDismiss = { onShowFilters(false) },
        )
    }
}

/** No refresh has ever finished (or the one opened is gone). */
private val DigestUi.showNothingYet get() = !loading && summary == null && !busy
/** The refresh on screen has nothing to show (it found nothing, or everything was hidden). */
private val DigestUi.showNothingNew get() = !loading && summary != null && itemCount == 0
private val DigestUi.showNothingInFilter get() = filter != null && items.isEmpty() && itemCount > 0

/** How many list rows come before the first item. */
private fun DigestUi.rowsAboveItems(): Int =
    1 + listOf(filter != null, showNothingYet, showNothingNew, showNothingInFilter).count { it }

/**
 * Scrolls instantly so the row at [index] (with [key]) is fully visible, leaving [topClearPx] for the
 * pinned filter pill. Does nothing if the row is already in view.
 */
private suspend fun LazyListState.bringIntoView(index: Int, key: Any, topClearPx: Int, bottomClearPx: Int, marginPx: Int) {
    val info = layoutInfo
    val row = info.visibleItemsInfo.firstOrNull { it.key == key }
    val top = info.viewportStartOffset + topClearPx
    val bottom = info.viewportEndOffset - bottomClearPx
    if (row != null && row.offset >= top && row.offset + row.size <= bottom) return
    scrollToItem(index, -(topClearPx + marginPx))
}

/** Pinned under the header while a filter is on; tapping it shows everything again. */
@Composable
private fun StopFilterPill(filter: InterestFilter, onStop: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        Surface(
            onClick = onStop,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
            shadowElevation = 6.dp,
        ) {
            Row(Modifier.padding(start = 14.dp, end = 18.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Close, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Stop filter", style = MaterialTheme.typography.labelLarge)
                Text("  ·  ${filter.title}", style = MaterialTheme.typography.labelLarge, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
            }
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterSheet(
    filters: List<InterestFilter>,
    total: Int,
    selected: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            Text("Show only…", style = MaterialTheme.typography.headlineSmall)
            Text("Pick one of your interests", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 28.dp),
            ) {
                item(key = "all") {
                    FilterRow(
                        icon = Icons.Filled.AutoAwesome, tint = MaterialTheme.colorScheme.primary,
                        title = "Everything", subtitle = if (total == 1) "1 item today" else "$total items today",
                        count = total, selected = selected == null, onClick = { onPick(null) },
                    )
                }
                items(filters, key = { "f:${it.key}" }) { f ->
                    val style = Categories.of(f.category)
                    val source = f.sourceType?.let { Sources.of(it) }
                    FilterRow(
                        icon = source?.icon ?: style.icon,
                        tint = style.accent(),
                        title = f.title,
                        subtitle = listOfNotNull(source?.label, if (f.count == 0) "nothing today" else "${f.count} today").joinToString(" · "),
                        count = f.count,
                        selected = selected == f.key,
                        onClick = { onPick(f.key) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: androidx.compose.ui.graphics.Color,
    title: String,
    subtitle: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val enabled = count > 0
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(22.dp),
        color = if (selected) tint.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.45f),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBadge(icon, tint, size = 44)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(10.dp))
            if (selected) {
                Box(Modifier.size(30.dp).clip(CircleShape).background(tint), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Check, "Selected", tint = MaterialTheme.colorScheme.surface, modifier = Modifier.size(18.dp))
                }
            } else if (enabled) {
                Box(
                    Modifier.clip(CircleShape).background(tint.copy(alpha = 0.14f)).padding(horizontal = 11.dp, vertical = 5.dp),
                ) { Text("$count", style = MaterialTheme.typography.labelLarge, color = tint) }
            }
        }
    }
}

@Composable
private fun NothingInFilter(title: String) {
    com.aissist.ui.common.EmptyState(
        icon = Icons.Filled.FilterList,
        title = "Nothing from “$title”",
        body = "Nothing from this interest is left in this digest. Tap Stop filter to see everything.",
    )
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
private fun DigestHeader(
    ui: DigestUi,
    isToday: Boolean,
    userName: String?,
    showDate: Boolean,
    summaryExpanded: Boolean,
    onToggleSummary: () -> Unit,
    onPickInterest: (String) -> Unit,
    onRetry: (() -> Unit)?,
) {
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
        if (ui.busy) {
            RefreshProgressCard(ui.running, ui.queued, hasCurrent = ui.summary != null)
            Spacer(Modifier.height(14.dp))
        }
        ui.summary?.let { d ->
            RefreshSummaryCard(
                d, ui.results, isToday = isToday, expanded = summaryExpanded, onToggle = onToggleSummary,
                selectedKey = ui.filter?.key, onPickInterest = onPickInterest, onRetry = onRetry,
            )
            Spacer(Modifier.height(14.dp))
        }
        ui.weather?.let {
            WeatherChip(it)
            Spacer(Modifier.height(14.dp))
        }
        if (ui.itemCount > 0) ui.headline?.let { HeadlineCard(it, ui.itemCount) }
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
private fun NothingYet(isToday: Boolean, onGenerate: () -> Unit) {
    com.aissist.ui.common.EmptyState(
        icon = Icons.Filled.WbTwilight,
        title = if (isToday) "Nothing here yet" else "Nothing on this day",
        body = if (isToday) "Your digest is prepared every morning. You can also ask for one now." else "This refresh is no longer on this phone.",
        action = if (isToday) ({ Button(onClick = onGenerate) { Text("Prepare my digest now") } }) else null,
    )
}

@Composable
private fun NothingNew(ui: DigestUi, isToday: Boolean) {
    val hidden = (ui.summary?.nItems ?: 0) > 0
    com.aissist.ui.common.EmptyState(
        icon = if (hidden) Icons.Filled.VisibilityOff else Icons.Filled.WbTwilight,
        title = if (hidden) "Everything here is hidden" else "Nothing new this time",
        body = when {
            hidden -> "You hid every item of this refresh."
            isToday -> "This refresh found nothing new for your interests. Earlier suggestions are in the Archive."
            else -> "This refresh found nothing new."
        },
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
