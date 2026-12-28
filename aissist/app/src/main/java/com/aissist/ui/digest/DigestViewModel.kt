package com.aissist.ui.digest

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aissist.data.CalendarInfo
import com.aissist.data.CalendarResult
import com.aissist.data.CalendarTarget
import com.aissist.data.DeviceCalendar
import com.aissist.data.Digest
import com.aissist.data.Interest
import com.aissist.data.InterestResult
import com.aissist.data.ItemEntity
import com.aissist.data.Repository
import com.aissist.data.RequestInput
import com.aissist.data.RunSummary
import com.aissist.data.WeatherToday
import com.aissist.data.dismissed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DigestUi(
    val loading: Boolean = true,
    /** The refresh on screen: Today's newest finished one, or one opened from the archive. */
    val summary: Digest? = null,
    /** How each interest did in it. */
    val results: List<InterestResult> = emptyList(),
    /** A newer refresh being prepared right now (Today only). */
    val running: Digest? = null,
    /** A refresh was asked for and has not started yet (Today only). */
    val queued: Boolean = false,
    /** What the list shows: visible items in the refresh's random order, narrowed by the filter. */
    val items: List<ItemEntity> = emptyList(),
    /** Every item of the refresh, hidden ones included, for looking up live state by id. */
    val byId: Map<String, ItemEntity> = emptyMap(),
    /** Visible items before filtering. */
    val itemCount: Int = 0,
    val filters: List<InterestFilter> = emptyList(),
    val filter: InterestFilter? = null,
    val refreshing: Boolean = false,
    val message: String? = null,
    /** The message says an item was just added to the calendar: offer Undo. */
    val undoCalendar: String? = null,
    /** Items this phone put into a calendar. */
    val inCalendar: Set<String> = emptySet(),
) {
    fun item(id: String): ItemEntity? = byId[id]
    val date: String? get() = summary?.date
    val headline: String? get() = summary?.headline
    val weather: WeatherToday? get() = summary?.weather
    val busy: Boolean get() = running != null || queued
}

private data class Selection(val current: Digest?, val running: Digest?, val queued: Boolean)

private data class Content(val loading: Boolean, val sel: Selection, val all: List<ItemEntity> = emptyList())

private data class Extras(val interests: List<Interest>, val inCalendar: Set<String>)

/** A message to show, and the item to take out of the calendar again if it offers Undo. One value, so both change together. */
private data class Note(val text: String, val undoCalendar: String? = null)

/** Backs both Today (fixedRunId == null: the newest refresh) and a past refresh opened from the archive. */
@OptIn(ExperimentalCoroutinesApi::class)
class DigestViewModel(private val repo: Repository, private val fixedRunId: String?) : ViewModel() {
    private val refreshing = MutableStateFlow(false)
    private val note = MutableStateFlow<Note?>(null)

    /** A plain message (no action). */
    private var message: String?
        get() = note.value?.text
        set(v) {
            note.value = v?.let { Note(it) }
        }
    private val filterKey = MutableStateFlow<String?>(null)
    private val interests = MutableStateFlow<List<Interest>>(emptyList())
    private val choice = MutableStateFlow<CalendarResult.Choose?>(null)
    private val intents = Channel<Intent>(Channel.BUFFERED)

    /** No calendar to add to yet: the user picks one. */
    val calendarChoice: StateFlow<CalendarResult.Choose?> = choice

    /** Calendar screens to open (the Calendar app's form, or an event that is already there). */
    val calendarIntents: Flow<Intent> = intents.receiveAsFlow()

    private val extras: Flow<Extras> = combine(interests, repo.calendarLinks()) { i, links -> Extras(i, links.keys) }

    private val selection: Flow<Selection> =
        if (fixedRunId != null) repo.digest(fixedRunId).map { Selection(it, null, false) }
        else repo.refreshState().map { Selection(it.current, it.running, it.queued) }

    private val content: Flow<Content> = selection.flatMapLatest { sel ->
        val id = sel.current?.runId
        if (id == null) flowOf(Content(loading = false, sel = sel))
        else repo.items(id).map { Content(loading = false, sel = sel, all = it) }
    }

    val ui: StateFlow<DigestUi> = combine(content, filterKey, extras, refreshing, note) { c, key, x, r, n ->
        val current = c.sel.current
        val visible = stableShuffle(c.all.filter { !it.dismissed }, seed = current?.runId.orEmpty())
        val filters = interestFilters(visible, x.interests)
        val active = key?.let { k -> filters.firstOrNull { it.key == k } }
        DigestUi(
            loading = c.loading, summary = current,
            results = current?.let { RunSummary.resultsOrFromItems(it, c.all) }.orEmpty(),
            running = c.sel.running, queued = c.sel.queued,
            items = filterItems(visible, active?.key), byId = c.all.associateBy { it.id },
            itemCount = visible.size, filters = filters, filter = active, refreshing = r, message = n?.text,
            undoCalendar = n?.undoCalendar, inCalendar = x.inCalendar,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DigestUi())

    init {
        if (fixedRunId == null) {
            refresh()
            watchForFinish()
        }
        // Interests change in Settings; keep the filter sheet's list current.
        viewModelScope.launch { repo.interestsFlow().collect { interests.value = it } }
    }

    /** Says so when a refresh that was running while Today was open finishes. */
    private fun watchForFinish() {
        viewModelScope.launch {
            var watching: String? = null
            repo.refreshState().collect { s ->
                val running = s.running?.runId
                if (running != null) {
                    watching = running
                    return@collect
                }
                val done = s.current
                if (watching != null && done != null && done.runId == watching) {
                    message = RunSummary.finishedMessage(done)
                    filterKey.value = null // the new refresh has other items
                }
                watching = null
            }
        }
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
                message = Repository.friendlyError(e)
            } finally {
                refreshing.value = false
            }
        }
    }

    fun generateNow() {
        viewModelScope.launch {
            message = runCatching { repo.startRun() }.getOrElse { Repository.friendlyError(it) }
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
            message = try {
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
            message = "Hidden. aissist will show fewer like this"
        }
    }

    fun clearMessage() {
        message = null
    }

    fun say(text: String) {
        message = text
    }

    // ------------------------------------------------------------------ calendar

    /** "Add to calendar" (after asking for calendar access), or show the event if it is already there. */
    fun addToCalendar(itemId: String) {
        viewModelScope.launch { handle(repo.addToCalendar(itemId)) }
    }

    /** The user picked a calendar in the chooser; [rememberIt] makes it the setting. */
    fun chooseCalendar(itemId: String, target: CalendarTarget, rememberIt: Boolean) {
        choice.value = null
        viewModelScope.launch {
            if (rememberIt) repo.setCalendarTarget(target)
            if (target is CalendarTarget.Fixed) handle(repo.addToCalendar(itemId, target.calendarId))
            else repo.calendarForm(itemId)?.let { intents.send(DeviceCalendar.insertIntent(it)) }
        }
    }

    fun dismissCalendarChoice() {
        choice.value = null
    }

    suspend fun calendars(): List<CalendarInfo> = repo.calendars()

    fun requestCalendarSync(calendars: List<CalendarInfo>) = repo.requestCalendarSync(calendars)

    fun undoCalendar(itemId: String) {
        viewModelScope.launch { repo.undoCalendar(itemId) }
    }

    /** Back on screen: events deleted in the calendar meanwhile offer "Add to calendar" again. */
    fun checkCalendar() {
        viewModelScope.launch { repo.pruneCalendarLinks() }
    }

    private suspend fun handle(r: CalendarResult) {
        when (r) {
            is CalendarResult.Added -> note.value = Note("Added to your ${r.calendarName} calendar", undoCalendar = r.itemId)
            is CalendarResult.AlreadyIn -> intents.send(DeviceCalendar.viewIntent(r.eventId, r.startMs))
            is CalendarResult.Choose -> choice.value = r
            is CalendarResult.Form -> intents.send(DeviceCalendar.insertIntent(r.event))
            is CalendarResult.Failed -> say(r.message)
        }
    }

    companion object {
        /** Shorter looks while paging through items count as "seen", not "opened". */
        const val OPENED_MIN_MS = 3_000L
    }
}
