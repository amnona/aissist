package com.aissist.ui.digest

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aissist.data.Digest
import com.aissist.data.InterestResult
import com.aissist.data.RunSummary
import com.aissist.ui.common.Fmt
import com.aissist.ui.common.IconBadge

private fun triggerIcon(trigger: String): ImageVector = when (trigger) {
    "manual" -> Icons.Filled.TouchApp
    "scheduled" -> Icons.Filled.Schedule
    "import" -> Icons.Filled.Download
    else -> Icons.Filled.Devices
}

/**
 * When the refresh on screen ran, who started it, and how each interest did. Tapping an interest
 * that found something filters the list to it. [onRetry] (Today only) shows when the whole run failed.
 */
@Composable
fun RefreshSummaryCard(
    d: Digest,
    results: List<InterestResult>,
    isToday: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    selectedKey: String?,
    onPickInterest: (String) -> Unit,
    onRetry: (() -> Unit)?,
) {
    val c = MaterialTheme.colorScheme
    val failed = d.status == "failed"
    val container = if (failed) c.errorContainer else c.surfaceContainerLow
    val onContainer = if (failed) c.onErrorContainer else c.onSurface
    val muted = if (failed) c.onErrorContainer.copy(alpha = 0.8f) else c.onSurfaceVariant
    val nFailed = results.count { it.status == InterestResult.FAILED }
    Surface(shape = RoundedCornerShape(24.dp), color = container, contentColor = onContainer) {
        Column(Modifier.fillMaxWidth().animateContentSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = results.isNotEmpty(), onClick = onToggle)
                    .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconBadge(if (failed) Icons.Filled.ErrorOutline else triggerIcon(d.trigger), if (failed) c.error else c.primary, size = 40)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            failed -> "REFRESH FAILED"
                            isToday -> "LAST REFRESH"
                            else -> "REFRESH"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (failed) c.error else c.primary,
                    )
                    Text(
                        Fmt.dayAndTime(d.finishedAt ?: d.startedAt) + " · " + RunSummary.triggerLabel(d.trigger),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    // Older runs did not record each interest's result; their rows come from the items.
                    val line = if (d.results.isEmpty()) {
                        RunSummary.itemCount(d.nItems) + if (results.isNotEmpty()) " from ${results.size} interests" else ""
                    } else {
                        listOfNotNull(RunSummary.itemCount(d.nItems), RunSummary.interestsLine(results)).joinToString(" · ")
                    }
                    Text(line, style = MaterialTheme.typography.bodySmall, color = if (nFailed > 0 && !failed) c.error else muted)
                }
                if (results.isNotEmpty()) {
                    Icon(
                        if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        if (expanded) "Hide details" else "Show each interest",
                        tint = muted,
                    )
                }
            }
            if (expanded && results.isNotEmpty()) {
                HorizontalDivider(color = c.outlineVariant.copy(alpha = 0.5f))
                Column(Modifier.padding(vertical = 6.dp)) {
                    results.forEach { r ->
                        ResultRow(r, selected = selectedKey == r.interestId, muted = muted,
                            onClick = if (r.nItems > 0) ({ onPickInterest(r.interestId) }) else null)
                    }
                }
                val facts = listOfNotNull(
                    d.finishedAt?.let { "Took " + Fmt.duration(it - d.startedAt) },
                    d.costUsd.takeIf { it > 0 }?.let { Fmt.usd(it) },
                    if (results.any { it.nItems > 0 }) "Tap an interest to see only its items" else null,
                )
                if (facts.isNotEmpty()) {
                    Text(facts.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = muted,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
                }
            }
            // A failed run without per-interest results (e.g. it stopped early) still says why.
            if (failed && (results.none { it.status == InterestResult.FAILED } || !expanded)) {
                d.error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = if (onRetry == null) 14.dp else 0.dp))
                }
            }
            if (failed && onRetry != null) {
                TextButton(onClick = onRetry, modifier = Modifier.align(Alignment.End).padding(end = 8.dp, bottom = 4.dp)) {
                    Text("Try again", color = onContainer)
                }
            }
        }
    }
}

/** Shown on Today while a refresh is waiting to start or running, with each interest's result as it comes in. */
@Composable
fun RefreshProgressCard(running: Digest?, queued: Boolean, hasCurrent: Boolean) {
    val c = MaterialTheme.colorScheme
    val results = running?.results.orEmpty()
    val done = results.count { it.status != InterestResult.PENDING }
    Surface(shape = RoundedCornerShape(24.dp), color = c.secondaryContainer, contentColor = c.onSecondaryContainer) {
        Column(Modifier.fillMaxWidth().animateContentSize().padding(vertical = 14.dp)) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp, color = c.onSecondaryContainer)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            running == null -> "Starting a refresh…"
                            results.isNotEmpty() && done == results.size -> "Almost done: ordering and adding extras…"
                            else -> "Refreshing your suggestions…"
                        },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        if (running == null) "It starts as soon as the phone is online"
                        else "Started " + Fmt.dayAndTime(running.startedAt) + " · " + RunSummary.triggerLabel(running.trigger),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.onSecondaryContainer.copy(alpha = 0.8f),
                    )
                }
            }
            if (results.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = { done.toFloat() / results.size },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(6.dp).clip(CircleShape),
                    color = c.onSecondaryContainer,
                    trackColor = c.onSecondaryContainer.copy(alpha = 0.15f),
                    drawStopIndicator = {},
                )
                Text(RunSummary.interestsLine(results).orEmpty(), style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp))
                results.forEach { ResultRow(it, selected = false, muted = c.onSecondaryContainer.copy(alpha = 0.8f), onClick = null) }
            }
            if (hasCurrent && (queued || running != null)) {
                Text("When it's done, the new suggestions show here and the current ones move to the Archive.",
                    style = MaterialTheme.typography.bodySmall, color = c.onSecondaryContainer.copy(alpha = 0.8f),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
            }
        }
    }
}

/** One interest: a status mark, its title, why (when it failed or found nothing), and the item count. */
@Composable
private fun ResultRow(r: InterestResult, selected: Boolean, muted: Color, onClick: (() -> Unit)?) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (selected) Modifier.background(c.primary.copy(alpha = 0.10f)) else Modifier)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            when (r.status) {
                InterestResult.PENDING -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = muted)
                InterestResult.FAILED -> Icon(Icons.Filled.Error, "Failed", tint = c.error, modifier = Modifier.size(20.dp))
                InterestResult.EMPTY -> Icon(Icons.Filled.RemoveCircleOutline, "Nothing new", tint = muted, modifier = Modifier.size(20.dp))
                else -> Icon(Icons.Filled.CheckCircle, "Worked", tint = c.primary, modifier = Modifier.size(20.dp))
            }
        }
        Column(Modifier.weight(1f)) {
            Text(r.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val why = when (r.status) {
                InterestResult.FAILED -> r.message ?: "failed"
                InterestResult.EMPTY -> r.message ?: "nothing new"
                InterestResult.PENDING -> "working…"
                else -> null
            }
            why?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (r.status == InterestResult.FAILED) c.error else muted)
            }
        }
        when (r.status) {
            InterestResult.OK -> CountPill(RunSummary.itemCount(r.nItems), c.primary)
            InterestResult.EMPTY -> CountPill("0", muted)
            InterestResult.FAILED -> Text("failed", style = MaterialTheme.typography.labelMedium, color = c.error)
        }
    }
}

@Composable
private fun CountPill(text: String, tint: Color) {
    Box(
        Modifier
            .widthIn(min = 28.dp)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelMedium, color = tint) }
}
