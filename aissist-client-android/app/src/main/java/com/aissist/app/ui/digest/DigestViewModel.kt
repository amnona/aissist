package com.aissist.app.ui.digest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aissist.app.data.Repository
import com.aissist.app.data.api.AppJson
import com.aissist.app.data.api.NotConfiguredException
import com.aissist.app.data.api.WeatherDto
import com.aissist.app.data.db.ItemEntity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class CategoryGroup(val category: String, val items: List<ItemEntity>)

data class DigestUi(
    val loading: Boolean = true,
    val date: String? = null,
    val headline: String? = null,
    val weather: WeatherDto? = null,
    val status: String = "none",
    val groups: List<CategoryGroup> = emptyList(),
    val itemCount: Int = 0,
    val refreshing: Boolean = false,
    val message: String? = null,
) {
    fun item(id: String): ItemEntity? = groups.firstNotNullOfOrNull { g -> g.items.firstOrNull { it.id == id } }
}

/** Backs both "Today" (fixedDate == null: the latest digest) and a past day from the archive. */
@OptIn(ExperimentalCoroutinesApi::class)
class DigestViewModel(private val repo: Repository, private val fixedDate: String?) : ViewModel() {
    private val refreshing = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)

    private val selectedDate: Flow<String?> =
        if (fixedDate != null) flowOf(fixedDate)
        else repo.digests().map { list ->
            (list.firstOrNull { it.nItems > 0 || it.status == "running" } ?: list.firstOrNull())?.date
        }.distinctUntilChanged()

    private val content: Flow<DigestUi> = selectedDate.flatMapLatest { date ->
        if (date == null) flowOf(DigestUi(loading = false))
        else combine(repo.digest(date), repo.items(date)) { digest, items ->
            val visible = items.filter { !it.dismissed }
            DigestUi(
                loading = false,
                date = date,
                headline = digest?.headline,
                weather = digest?.weatherJson?.let { runCatching { AppJson.decodeFromString(WeatherDto.serializer(), it) }.getOrNull() },
                status = digest?.status ?: "none",
                // Groups keep the editor's order: a category appears where its best item ranks.
                groups = visible.groupBy { it.category }.map { (k, v) -> CategoryGroup(k, v) },
                itemCount = visible.size,
            )
        }
    }

    val ui: StateFlow<DigestUi> = combine(content, refreshing, message) { c, r, m -> c.copy(refreshing = r, message = m) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DigestUi())

    init {
        if (fixedDate == null) refresh()
        viewModelScope.launch {
            // While the server is preparing the digest, check back every 20 s.
            ui.map { it.status }.distinctUntilChanged().collectLatest { status ->
                while (status == "running") {
                    delay(20_000)
                    try {
                        repo.sync()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Offline or server hiccup: try again on the next tick.
                    }
                }
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            refreshing.value = true
            try {
                repo.sync()
            } catch (e: NotConfiguredException) {
                // Setup screen handles this.
            } catch (e: Exception) {
                message.value = Repository.friendlyError(e)
            } finally {
                refreshing.value = false
            }
        }
    }

    fun generateNow() {
        viewModelScope.launch {
            message.value = runCatching { repo.startRun() }.getOrElse { Repository.friendlyError(it) }
            delay(1_500)
            refresh()
        }
    }

    fun rate(item: ItemEntity, rating: Int) {
        viewModelScope.launch { repo.rate(item.id, if (item.rating == rating) 0 else rating) }
    }

    fun seen(id: String) {
        viewModelScope.launch { repo.seen(id) }
    }

    fun opened(id: String, dwellMs: Long) {
        viewModelScope.launch { repo.opened(id, dwellMs) }
    }

    fun linkClicked(id: String) {
        viewModelScope.launch { repo.linkClicked(id) }
    }

    fun comment(id: String, text: String, chips: List<String>) {
        viewModelScope.launch { repo.comment(id, text, chips) }
    }

    fun dismiss(id: String) {
        viewModelScope.launch {
            repo.dismiss(id)
            message.value = "Hidden. aissist will show fewer like this"
        }
    }

    fun clearMessage() {
        message.value = null
    }
}
