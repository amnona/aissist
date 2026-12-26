package com.aissist.app.ui.archive

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aissist.app.data.Repository
import com.aissist.app.data.api.AppJson
import com.aissist.app.data.api.WeatherDto
import com.aissist.app.data.db.DigestEntity
import com.aissist.app.data.db.ItemEntity
import com.aissist.app.ui.common.Categories
import com.aissist.app.ui.common.EmptyState
import com.aissist.app.ui.common.Fmt
import com.aissist.app.ui.common.IconBadge
import com.aissist.app.ui.common.accent
import com.aissist.app.ui.common.weatherIcon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class ArchiveUi(
    val digests: List<DigestEntity> = emptyList(),
    val query: String = "",
    val likedOnly: Boolean = false,
    val category: String? = null,
    val results: List<ItemEntity>? = null, // non-null while searching/filtering
)

class ArchiveViewModel(repo: Repository) : ViewModel() {
    private val query = MutableStateFlow("")
    private val likedOnly = MutableStateFlow(false)
    private val category = MutableStateFlow<String?>(null)

    val ui: StateFlow<ArchiveUi> = combine(repo.digests(), repo.allItems(), query, likedOnly, category) { digests, items, q, liked, cat ->
        val filtering = q.isNotBlank() || liked || cat != null
        val results = if (!filtering) null else items.filter { item ->
            (q.isBlank() || item.title.contains(q, true) || item.summary.contains(q, true) ||
                item.interestTitle?.contains(q, true) == true || item.comment?.contains(q, true) == true) &&
                (!liked || item.rating > 0) && (cat == null || item.category == cat)
        }
        ArchiveUi(digests.filter { it.nItems > 0 }, q, liked, cat, results)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ArchiveUi())

    fun setQuery(q: String) { query.value = q }
    fun toggleLiked() { likedOnly.value = !likedOnly.value }
    fun setCategory(c: String?) { category.value = if (category.value == c) null else c }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchiveScreen(vm: ArchiveViewModel, onOpenDay: (String) -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = { LargeTopAppBar(title = { Text("Archive", style = MaterialTheme.typography.headlineMedium) }, scrollBehavior = scroll) },
    ) { padding ->
        LazyColumn(
            Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "search") {
                OutlinedTextField(
                    value = ui.query,
                    onValueChange = vm::setQuery,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search everything aissist showed you") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = {
                        if (ui.query.isNotEmpty()) IconButton(onClick = { vm.setQuery("") }) { Icon(Icons.Filled.Clear, "Clear") }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                )
            }
            item(key = "filters") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(selected = ui.likedOnly, onClick = vm::toggleLiked, label = { Text("Liked") },
                            leadingIcon = { Icon(Icons.Filled.ThumbUp, null, Modifier.size(16.dp)) })
                    }
                    items(Categories.all) { style ->
                        FilterChip(selected = ui.category == style.key, onClick = { vm.setCategory(style.key) },
                            label = { Text(style.label) }, leadingIcon = { Icon(style.icon, null, Modifier.size(16.dp)) })
                    }
                }
            }
            val results = ui.results
            if (results != null) {
                if (results.isEmpty()) item(key = "none") { EmptyState(Icons.Filled.Search, "No matches", "Try another word or filter.") }
                items(results, key = { "r:" + it.id }) { ItemRow(it) { onOpenDay(it.digestDate) } }
            } else {
                if (ui.digests.isEmpty()) {
                    item(key = "empty") { EmptyState(Icons.Filled.History, "No history yet", "Past digests will collect here.") }
                }
                items(ui.digests, key = { "d:" + it.date }) { DayCard(it) { onOpenDay(it.date) } }
            }
        }
    }
}

@Composable
private fun DayCard(d: DigestEntity, onClick: () -> Unit) {
    val weather = d.weatherJson?.let { runCatching { AppJson.decodeFromString(WeatherDto.serializer(), it) }.getOrNull() }
    Card(onClick = onClick, shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(Fmt.relativeDay(d.date), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.width(8.dp))
                    Text("· ${d.nItems} items", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    weather?.let {
                        Spacer(Modifier.width(8.dp))
                        Icon(weatherIcon(it.icon), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.secondary)
                    }
                }
                d.headline?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                }
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ItemRow(item: ItemEntity, onClick: () -> Unit) {
    val style = Categories.of(item.category)
    Card(onClick = onClick, shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBadge(style.icon, style.accent(), size = 36)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(Fmt.relativeDay(item.digestDate), item.interestTitle).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (item.rating != 0) Text(if (item.rating > 0) "👍" else "👎")
        }
    }
}
