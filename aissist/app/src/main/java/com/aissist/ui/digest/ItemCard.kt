package com.aissist.ui.digest

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.automirrored.filled.Subject
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.aissist.data.CalendarEvents
import com.aissist.data.ItemEntity
import com.aissist.data.links
import com.aissist.data.opened
import com.aissist.data.seen
import com.aissist.ui.common.BrokenImages
import com.aissist.ui.common.CalendarIconButton
import com.aissist.ui.common.Categories
import com.aissist.ui.common.CategoryPill
import com.aissist.ui.common.Fmt
import com.aissist.ui.common.UrgencyBadge
import com.aissist.ui.common.accent
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

private val LikeGreen = Color(0xFF2E9D5B)
private val DislikeRed = Color(0xFFD9534F)

/** Swipe right = 👍, swipe left = 👎. The card springs back; the rating shows on the card. */
@Composable
fun SwipeRateBox(onRate: (Int) -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var drag by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(1) }
    var armed by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentOnRate by rememberUpdatedState(onRate)
    // Read width live inside the gesture callbacks (they are created once).
    fun threshold() = width * 0.28f

    Box(
        modifier
            .onSizeChanged { width = it.width.coerceAtLeast(1) }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        val value = drag
                        if (abs(value) > threshold()) currentOnRate(if (value > 0) 1 else -1)
                        armed = false
                        scope.launch {
                            animate(value, 0f, animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow)) { v, _ -> drag = v }
                        }
                    },
                    onDragCancel = {
                        armed = false
                        scope.launch { animate(drag, 0f) { v, _ -> drag = v } }
                    },
                    onHorizontalDrag = { change, delta ->
                        change.consume()
                        drag = (drag + delta * 0.85f).coerceIn(-width * 0.6f, width * 0.6f)
                        val nowArmed = abs(drag) > threshold()
                        if (nowArmed && !armed) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        armed = nowArmed
                    },
                )
            },
    ) {
        val progress = (drag / threshold()).coerceIn(-1f, 1f)
        if (drag != 0f) {
            val positive = drag > 0
            val color = if (positive) LikeGreen else DislikeRed
            Box(
                Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(26.dp))
                    .background(color.copy(alpha = 0.12f + 0.55f * abs(progress))),
                contentAlignment = if (positive) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Icon(
                    if (positive) Icons.Filled.ThumbUp else Icons.Filled.ThumbDown,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .padding(horizontal = 28.dp)
                        .size(30.dp)
                        .scale(0.6f + 0.6f * abs(progress)),
                )
            }
        }
        Box(Modifier.offset { IntOffset(drag.roundToInt(), 0) }) { content() }
    }
}

@Composable
fun ItemCard(
    item: ItemEntity,
    onClick: () -> Unit,
    onRate: (Int) -> Unit,
    modifier: Modifier = Modifier,
    inCalendar: Boolean = false,
    onAddToCalendar: (() -> Unit)? = null,
) {
    val style = Categories.of(item.category)
    val accent = style.accent()
    val colors = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        var imageFailed by remember(item.imageUrl) { mutableStateOf(BrokenImages.isBroken(item.imageUrl)) }
        if (item.imageUrl != null && !imageFailed) {
            Box {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current).data(item.imageUrl).crossfade(true).build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onError = { BrokenImages.add(item.imageUrl); imageFailed = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .background(accent.copy(alpha = 0.12f)),
                )
                Box(
                    Modifier
                        .matchParentSize()
                        .background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.35f))),
                )
            }
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .background(Brush.horizontalGradient(listOf(accent, accent.copy(alpha = 0.15f)))),
            )
        }
        Column(Modifier.padding(start = 18.dp, end = 10.dp, top = 14.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 8.dp)) {
                CategoryPill(style)
                Spacer(Modifier.width(8.dp))
                UrgencyBadge(item.urgency)
                Spacer(Modifier.weight(1f))
                if (!item.seen && !item.opened) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(colors.primary))
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(item.title, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = 8.dp))
            EventMeta(item, Modifier.padding(top = 6.dp, end = 8.dp))
            if (item.summary.isNotBlank()) {
                Text(item.summary, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp, end = 8.dp))
            }
            if (item.whyRelevant.isNotBlank()) {
                Row(Modifier.padding(top = 10.dp, end = 8.dp), verticalAlignment = Alignment.Top) {
                    Icon(Icons.Filled.AutoAwesome, null, tint = accent, modifier = Modifier.size(15.dp).padding(top = 2.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(item.whyRelevant, style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, color = accent,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                ExtrasMarker(item, accent)
                Text(
                    listOfNotNull(item.sourceName, item.interestTitle).distinct().joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant.copy(alpha = 0.8f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (onAddToCalendar != null && (inCalendar || item.isUpcomingEvent())) {
                    CalendarIconButton(inCalendar, accent, onAddToCalendar)
                }
                RateButtons(item.rating, onRate)
            }
        }
    }
}

/** Has a date that hasn't passed yet, so it can go into the calendar. */
@Composable
fun ItemEntity.isUpcomingEvent(): Boolean =
    remember(eventStart, eventEnd) { CalendarEvents.canAdd(this, Instant.now(), ZoneId.systemDefault()) }

/** A small hint that the detail view has extras a standing request asked for (a video, an abstract). */
@Composable
private fun ExtrasMarker(item: ItemEntity, tint: Color) {
    val hasVideo = remember(item.links) { item.links().any { youTubeId(it.url) != null || it.kind == "video" } }
    val icon = when {
        hasVideo -> Icons.Filled.PlayCircle
        item.details != null || item.links.isNotEmpty() -> Icons.AutoMirrored.Filled.Subject
        else -> return
    }
    Icon(icon, null, tint = tint, modifier = Modifier.padding(end = 6.dp).size(16.dp))
}

@Composable
fun RateButtons(rating: Int, onRate: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
        IconButton(onClick = { onRate(1) }) {
            Icon(if (rating == 1) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp, "More like this",
                tint = if (rating == 1) LikeGreen else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
        IconButton(onClick = { onRate(-1) }) {
            Icon(if (rating == -1) Icons.Filled.ThumbDown else Icons.Outlined.ThumbDown, "Less like this",
                tint = if (rating == -1) DislikeRed else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
fun EventMeta(item: ItemEntity, modifier: Modifier = Modifier) {
    val time = Fmt.eventTime(item.eventStart, item.eventEnd)
    if (time == null && item.location == null) return
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (time != null) {
            Icon(Icons.Filled.Schedule, null, tint = tint, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(4.dp))
            Text(time, style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 1)
            Spacer(Modifier.width(12.dp))
        }
        if (item.location != null) {
            Icon(Icons.Filled.Place, null, tint = tint, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(4.dp))
            Text(item.location, style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
