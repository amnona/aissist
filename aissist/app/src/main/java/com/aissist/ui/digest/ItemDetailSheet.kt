package com.aissist.ui.digest

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ConfirmationNumber
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.aissist.data.ItemLink
import com.aissist.data.ItemEntity
import com.aissist.data.chips
import com.aissist.data.links
import com.aissist.ui.common.BrokenImages
import com.aissist.ui.common.CalendarChip
import com.aissist.ui.common.Categories
import com.aissist.ui.common.CategoryPill
import com.aissist.ui.common.UrgencyBadge
import com.aissist.ui.common.accent
import com.aissist.ui.common.openInApp
import com.aissist.ui.common.openUrl
import kotlinx.coroutines.launch
import java.net.URI

val REASON_CHIPS = listOf(
    "More like this", "Great timing", "Not my style", "Too far", "Already knew", "Bad timing", "Too technical", "Not new",
)

private data class Draft(val text: String, val chips: List<String>)

/**
 * Full item view as a pager: swipe left/right for the next/previous item of the list as it was
 * when the sheet opened. Each page reports how long it was looked at when you leave it, and its
 * written feedback (chips + text) is saved on Send, on leaving the page, or when the sheet closes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemPagerSheet(
    ids: List<String>,
    startId: String,
    lookup: (String) -> ItemEntity?,
    onClose: () -> Unit,
    onViewed: (id: String, dwellMs: Long) -> Unit,
    onRate: (ItemEntity, Int) -> Unit,
    onOpenLink: (String) -> Unit,
    onComment: (id: String, text: String, chips: List<String>) -> Unit,
    onHide: (String) -> Unit,
    onAskForMore: (ItemEntity) -> Unit,
    onPageChanged: (String) -> Unit = {},
    inCalendar: (String) -> Boolean = { false },
    onAddToCalendar: (String) -> Unit = {},
    /** Messages show inside the sheet too (the screen's own snackbar is hidden behind it). */
    snackbar: SnackbarHostState? = null,
) {
    val pageIds = remember { mutableStateListOf(*ids.toTypedArray()) }
    val pager = rememberPagerState(initialPage = ids.indexOf(startId).coerceAtLeast(0)) { pageIds.size }
    val scope = rememberCoroutineScope()
    // Unsaved text per page; not snapshot state, it's only read when leaving a page.
    val drafts = remember { HashMap<String, Draft>() }
    var currentId by remember { mutableStateOf(pageIds.getOrNull(pager.currentPage)) }
    var since by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val latestLookup by rememberUpdatedState(lookup)

    fun flush(id: String) {
        val d = drafts.remove(id) ?: return
        val item = latestLookup(id) ?: return
        if (d.text.trim() != item.comment.orEmpty().trim() || d.chips != item.chips()) onComment(id, d.text, d.chips)
    }

    fun leave(id: String?) {
        if (id == null) return
        flush(id)
        onViewed(id, SystemClock.elapsedRealtime() - since)
    }

    fun close() {
        leave(currentId)
        drafts.keys.toList().forEach(::flush)
        onClose()
    }

    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { page ->
            val id = pageIds.getOrNull(page)
            if (id != null && id != currentId) {
                leave(currentId)
                currentId = id
                since = SystemClock.elapsedRealtime()
                onPageChanged(id)
            }
        }
    }

    fun hide(id: String) {
        onHide(id)
        leave(id)
        pageIds.remove(id)
        if (pageIds.isEmpty()) {
            currentId = null
            onClose()
        } else {
            currentId = pageIds[pager.currentPage.coerceAtMost(pageIds.lastIndex)]
            since = SystemClock.elapsedRealtime()
            currentId?.let(onPageChanged)
        }
    }

    ModalBottomSheet(
        onDismissRequest = { close() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        if (pageIds.size > 1) {
            PagerHeader(
                index = pager.currentPage, count = pageIds.size,
                onPrev = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } },
                onNext = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
            )
        }
        Box(Modifier.fillMaxSize()) {
            HorizontalPager(
                state = pager,
                key = { pageIds.getOrElse(it) { "gone-$it" } },
                pageSpacing = 16.dp,
                beyondViewportPageCount = 1,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val id = pageIds.getOrNull(page) ?: return@HorizontalPager
                val item = lookup(id) ?: return@HorizontalPager
                ItemDetailPage(
                    item = item,
                    initialDraft = drafts[id],
                    onDraft = { drafts[id] = it },
                    onRate = { onRate(item, it) },
                    onOpenLink = { onOpenLink(id) },
                    onSend = { text, chips -> drafts.remove(id); onComment(id, text, chips) },
                    onHide = { hide(id) },
                    onAskForMore = { onAskForMore(item) },
                    inCalendar = inCalendar(id),
                    onAddToCalendar = { onAddToCalendar(id) },
                )
            }
            snackbar?.let { SnackbarHost(it, Modifier.align(Alignment.BottomCenter).navigationBarsPadding()) }
        }
    }
}

@Composable
private fun PagerHeader(index: Int, count: Int, onPrev: () -> Unit, onNext: () -> Unit) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        IconButton(onClick = onPrev, enabled = index > 0) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Previous", tint = tint)
        }
        Text("${index + 1} of $count", style = MaterialTheme.typography.labelLarge, color = tint)
        IconButton(onClick = onNext, enabled = index < count - 1) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Next", tint = tint)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemDetailPage(
    item: ItemEntity,
    initialDraft: Draft?,
    onDraft: (Draft) -> Unit,
    onRate: (Int) -> Unit,
    onOpenLink: () -> Unit,
    onSend: (String, List<String>) -> Unit,
    onHide: () -> Unit,
    onAskForMore: () -> Unit,
    inCalendar: Boolean,
    onAddToCalendar: () -> Unit,
) {
    val context = LocalContext.current
    var chips by remember(item.id) { mutableStateOf(initialDraft?.chips ?: item.chips()) }
    var text by remember(item.id) { mutableStateOf(initialDraft?.text ?: item.comment.orEmpty()) }
    val style = Categories.of(item.category)
    val accent = style.accent()
    val links = remember(item.links) { item.links() }

    fun update(newText: String = text, newChips: List<String> = chips) {
        text = newText
        chips = newChips
        onDraft(Draft(newText, newChips))
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp)
            .navigationBarsPadding()
            .imePadding(),
    ) {
        var imageFailed by remember(item.imageUrl) { mutableStateOf(BrokenImages.isBroken(item.imageUrl)) }
        if (item.imageUrl != null && !imageFailed) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(item.imageUrl).crossfade(true).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onError = { BrokenImages.add(item.imageUrl); imageFailed = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    .clip(RoundedCornerShape(22.dp)),
            )
            Spacer(Modifier.height(16.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            CategoryPill(style)
            Spacer(Modifier.width(8.dp))
            UrgencyBadge(item.urgency)
        }
        Spacer(Modifier.height(12.dp))
        Text(item.title, style = MaterialTheme.typography.headlineSmall)
        EventMeta(item, Modifier.padding(top = 10.dp))
        if (inCalendar || item.isUpcomingEvent()) CalendarChip(inCalendar, accent, onAddToCalendar, Modifier.padding(top = 4.dp))
        listOfNotNull(item.sourceName, item.interestTitle).distinct().takeIf { it.isNotEmpty() }?.let {
            Text(it.joinToString(" · "), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(item.summary, style = MaterialTheme.typography.bodyLarge)

        if (item.whyRelevant.isNotBlank()) {
            Surface(shape = RoundedCornerShape(18.dp), color = accent.copy(alpha = 0.10f), modifier = Modifier.padding(top = 16.dp)) {
                Row(Modifier.padding(14.dp)) {
                    Icon(Icons.Filled.AutoAwesome, null, tint = accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(item.whyRelevant, style = MaterialTheme.typography.bodyMedium, color = accent)
                }
            }
        }

        item.details?.takeIf { it.isNotBlank() }?.let { DetailsBlock(item.detailsTitle ?: "Details", it, accent) }
        if (links.isNotEmpty()) {
            LinksBlock(links, accent) { link ->
                onOpenLink()
                if (youTubeId(link.url) != null) openInApp(context, link.url) else openUrl(context, link.url)
            }
        }

        Row(Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            if (item.url != null) {
                Button(onClick = { onOpenLink(); openUrl(context, item.url) }) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Open")
                }
            }
            Spacer(Modifier.weight(1f))
            RateButtons(item.rating, onRate)
        }

        Text("Tell aissist why", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 20.dp, bottom = 8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            REASON_CHIPS.forEach { chip ->
                val selected = chip in chips
                FilterChip(
                    selected = selected,
                    onClick = { update(newChips = if (selected) chips - chip else chips + chip) },
                    label = { Text(chip) },
                    leadingIcon = if (selected) ({ Icon(Icons.Filled.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
                )
            }
        }
        OutlinedTextField(
            value = text,
            onValueChange = { update(newText = it) },
            placeholder = { Text("e.g. love this venue, but weeknights are hard") },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            shape = RoundedCornerShape(16.dp),
            minLines = 2,
        )
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onHide) {
                Icon(Icons.Filled.VisibilityOff, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Not interested")
            }
            Spacer(Modifier.weight(1f))
            val dirty = text.trim() != item.comment.orEmpty().trim() || chips != item.chips()
            Button(onClick = { onSend(text, chips) }, enabled = dirty) {
                Text(if (dirty) "Send" else "Saved")
            }
        }

        OutlinedButton(
            onClick = onAskForMore,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp, bottom = 20.dp),
        ) {
            Icon(Icons.Filled.AddComment, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Ask aissist to add something to items like this")
        }
    }
}

@Composable
private fun DetailsBlock(title: String, text: String, accent: Color) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title.uppercase(), style = MaterialTheme.typography.labelSmall, color = accent)
            Spacer(Modifier.height(6.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun LinksBlock(links: List<ItemLink>, accent: Color, onOpen: (ItemLink) -> Unit) {
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        links.forEach { link ->
            val videoId = youTubeId(link.url)
            if (videoId != null) YouTubeCard(link, videoId) { onOpen(link) } else LinkRow(link, accent) { onOpen(link) }
        }
    }
}

@Composable
private fun YouTubeCard(link: ItemLink, videoId: String, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentAlignment = Alignment.Center) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(youTubeThumbnail(videoId)).crossfade(true).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().background(Color.Black),
            )
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.45f))))
            Box(
                Modifier.size(58.dp).clip(CircleShape).background(Color(0xFFE53935)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.PlayArrow, "Play", tint = Color.White, modifier = Modifier.size(34.dp))
            }
        }
        Text(
            link.label, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun LinkRow(link: ItemLink, accent: Color, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(linkIcon(link.kind), null, tint = accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(link.label, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            runCatching { URI(link.url).host?.removePrefix("www.") }.getOrNull()?.let {
                Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(Icons.AutoMirrored.Filled.OpenInNew, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
    }
}

private fun linkIcon(kind: String): ImageVector = when (kind) {
    "video" -> Icons.Filled.PlayCircle
    "audio" -> Icons.Filled.Headphones
    "article" -> Icons.AutoMirrored.Filled.Article
    "tickets" -> Icons.Filled.ConfirmationNumber
    else -> Icons.Filled.Link
}

/** Write a standing request from an item: global by default, or just for the item's interest. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AskForMoreDialog(item: ItemEntity, onDismiss: () -> Unit, onSubmit: (text: String, interestId: String?) -> Unit) {
    var text by remember { mutableStateOf("") }
    var onlyThisInterest by remember { mutableStateOf(false) }
    val example = when (item.category) {
        "music" -> "For music shows, add a YouTube video of recent music by the artist"
        "science", "event" -> "For seminars and papers, include the abstract if available"
        "garden" -> "For garden tasks, say which plants in a balcony garden it applies to"
        else -> "For items like this, add …"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.AddComment, null) },
        title = { Text("Ask aissist for more") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Tell aissist what to add to items like this one. It applies from the next digest, and you can change it in Settings.",
                    style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    placeholder = { Text(example) },
                    minLines = 3, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
                )
                if (item.interestId != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = !onlyThisInterest, onClick = { onlyThisInterest = false },
                            label = { Text("All interests") })
                        FilterChip(selected = onlyThisInterest, onClick = { onlyThisInterest = true },
                            label = { Text("Only ${item.interestTitle ?: "this interest"}", maxLines = 1, overflow = TextOverflow.Ellipsis) })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(text, if (onlyThisInterest) item.interestId else null) },
                enabled = text.trim().length >= 3) { Text("Add request") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
