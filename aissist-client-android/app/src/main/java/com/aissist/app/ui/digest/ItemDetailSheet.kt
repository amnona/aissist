package com.aissist.app.ui.digest

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.aissist.app.data.db.ItemEntity
import com.aissist.app.ui.common.BrokenImages
import com.aissist.app.data.db.chips
import com.aissist.app.ui.common.Categories
import com.aissist.app.ui.common.CategoryPill
import com.aissist.app.ui.common.UrgencyBadge
import com.aissist.app.ui.common.accent
import com.aissist.app.ui.common.openUrl

val REASON_CHIPS = listOf(
    "More like this", "Great timing", "Not my style", "Too far", "Already knew", "Bad timing", "Too technical", "Not new",
)

/**
 * Full item view. Reports "opened" with the time spent when it closes; written feedback
 * (chips + text) is saved on Send or automatically when the sheet is dismissed.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ItemDetailSheet(
    item: ItemEntity,
    onClose: (dwellMs: Long) -> Unit,
    onRate: (Int) -> Unit,
    onOpenLink: () -> Unit,
    onComment: (String, List<String>) -> Unit,
    onHide: () -> Unit,
) {
    val context = LocalContext.current
    val openedAt = remember(item.id) { SystemClock.elapsedRealtime() }
    var chips by remember(item.id) { mutableStateOf(item.chips()) }
    var text by remember(item.id) { mutableStateOf(item.comment.orEmpty()) }
    var saved by remember(item.id) { mutableStateOf(Pair(item.comment.orEmpty(), item.chips())) }
    val style = Categories.of(item.category)
    val accent = style.accent()

    fun close() {
        if (Pair(text.trim(), chips) != Pair(saved.first.trim(), saved.second)) onComment(text, chips)
        onClose(SystemClock.elapsedRealtime() - openedAt)
    }

    ModalBottomSheet(
        onDismissRequest = { close() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier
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
                        onClick = { chips = if (selected) chips - chip else chips + chip },
                        label = { Text(chip) },
                        leadingIcon = if (selected) ({ Icon(Icons.Filled.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }) else null,
                    )
                }
            }
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text("e.g. love this venue, but weeknights are hard") },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                shape = RoundedCornerShape(16.dp),
                minLines = 2,
            )
            Row(Modifier.padding(top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { onHide(); close() }) {
                    Icon(Icons.Filled.VisibilityOff, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Not interested")
                }
                Spacer(Modifier.weight(1f))
                val dirty = Pair(text.trim(), chips) != Pair(saved.first.trim(), saved.second)
                Button(onClick = { onComment(text, chips); saved = Pair(text, chips) }, enabled = dirty) {
                    Text(if (dirty) "Send" else "Saved")
                }
            }
        }
    }
}
