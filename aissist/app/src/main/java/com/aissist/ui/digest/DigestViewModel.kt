package com.aissist.ui.digest

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aissist.data.Repository
import com.aissist.data.Interest
import com.aissist.data.ItemEntity
import com.aissist.data.RequestInput
import com.aissist.data.WeatherToday
import com.aissist.data.dismissed
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DigestUi(
    val loading: Boolean = true,
    val date: String? = null,
    val headline: String? = null,
    val weather: WeatherToday? = null,
    val status: String = "none",
    /** Why the day's newest run failed (shown as a banner), if it did. */
    val error: String? = null,
    /** What the list shows: visible items in the day's random order, narrowed by the filter. */
    val items: List<ItemEntity> = emptyList(),
    /** Every item of the day, hidden ones included, for looking up live state by id. */
    val byId: Map<String, ItemEntity> = emptyMap(),
    /** Visible items before filtering. */
    val itemCount: Int = 0,
    val filters: List<InterestFilter> = emptyList(),
    val filter: InterestFilter? = null,
    val refreshing: Boolean = false,
    val message: String? = null,
) {
    fun item(id: String): ItemEntity? = byId[id]
}

private data class DayContent(
    val loading: Boolean,
    val date: String? = null,
    val headline: String? = null,
    val weather: WeatherToday? = null,
    val status: String = "none",
    val error: String? = null,
    val all: List<ItemEntity> = emptyList(),
)

/** Backs both "Today" (fixedDate == null: the latest digest) and a past day from the archive. */
@OptIn(ExperimentalCoroutinesApi::class)
class DigestViewModel(private val repo: Repository, private val fixedDate: String?) : ViewModel() {
    private val refreshing = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)
    private val filterKey = MutableStateFlow<String?>(null)
    private val interests = MutableStateFlow<List<Interest>>(emptyList())

    private val selectedDate: Flow<String?> =
        if (fixedDate != null) flowOf(fixedDate)
        else repo.digests().map { list ->
            (list.firstOrNull { it.nItems > 0 || it.status == "running" } ?: list.firstOrNull())?.date
        }.distinctUntilChanged()

    private val content: Flow<DayContent> = selectedDate.flatMapLatest { date ->
        if (date == null) flowOf(DayContent(loading = false))
        else combine(repo.digest(date), repo.items(date)) { digest, items ->
            DayContent(
                loading = false,
                date = date,
                headline = digest?.headline,
                weather = digest?.weather,
                status = digest?.status ?: "none",
                error = digest?.error,
                all = items,
            )
        }
    }

    val ui: StateFlow<DigestUi> = combine(content, filterKey, interests, refreshing, message) { c, key, ints, r, m ->
        val visible = stableShuffle(c.all.filter { !it.dismissed }, seed = c.date.orEmpty())
        val filters = interestFilters(visible, ints)
        val active = key?.let { k -> filters.firstOrNull { it.key == k } }
        DigestUi(
            loading = c.loading, date = c.date, headline = c.headline, weather = c.weather, status = c.status, error = c.error,
            items = filterItems(visible, active?.key), byId = c.all.associateBy { it.id },
            itemCount = visible.size, filters = filters, filter = active, refreshing = r, message = m,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DigestUi())

    init {
        if (fixedDate == null) refresh()
        // Interests change in Settings; keep the filter sheet's list current.
        viewModelScope.launch { repo.interestsFlow().collect { interests.value = it } }
    }

    fun setFilter(key: String?) {
        filterKey.value = key
    }

    /** Pull to refresh: syncs with the cloud copy (when sync is on). Everything else is already local. */
    fun refresh() {
        viewModelScope.launch {
            refreshing.value = true
            try {
                repo.sync()
            } catch (e: CancellationException) {
                throw e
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

    /** A page of the detail pager was on screen for dwellMs: a real read counts as "opened". */
    fun viewed(id: String, dwellMs: Long) {
        if (dwellMs >= OPENED_MIN_MS) opened(id, dwellMs) else seen(id)
    }

    fun addRequest(text: String, interestId: String?, sourceItemId: String?) {
        viewModelScope.launch {
            message.value = try {
                repo.createInstruction(RequestInput(text.trim(), interestId, sourceItemId))
                "Got it. aissist will do this from the next digest"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Repository.friendlyError(e)
            }
        }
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

    companion object {
        /** Shorter looks while paging through items count as "seen", not "opened". */
        const val OPENED_MIN_MS = 3_000L
    }
}
