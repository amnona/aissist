package com.aissist.data

import android.content.Context
import android.util.Log
import com.aissist.engine.Http
import com.aissist.engine.HttpStatusException
import com.aissist.engine.KeyInfo
import com.aissist.engine.LlmException
import com.aissist.engine.OpenRouter
import com.aissist.engine.Pipeline
import com.aissist.engine.STALE_RUNNING
import com.aissist.engine.newFeedbackCount
import com.aissist.engine.refreshProfile
import com.aissist.engine.sources.geocode
import com.aissist.engine.strings
import com.aissist.sync.CloudSync
import com.aissist.work.DigestWorker
import androidx.work.WorkInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "aissist-repo"

/**
 * What the screens use. Everything is read from and written to the local database; the engine
 * does the LLM and network work on the phone, and cloud sync (if on) copies changes, encrypted.
 */
class Repository(
    private val context: Context,
    private val store: RoomStore,
    private val settings: SettingsStore,
    private val pipeline: Pipeline,
    private val http: Http,
    private val llm: OpenRouter,
    private val cloud: CloudSync,
) {
    private val db = store.db
    private val feedbackLock = Mutex()
    private val seenThisSession: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** When "Refresh now" was last asked for in this process (to show "starting" until the run appears). */
    private val refreshRequestedAt = MutableStateFlow<Long?>(null)

    private fun now() = System.currentTimeMillis()

    // ------------------------------------------------------------------ refreshes and items

    /** Every refresh, newest first. */
    fun digests(): Flow<List<Digest>> = combine(db.runs().observeAll(), db.items().countsByRun()) { runs, counts ->
        buildDigests(runs, counts, now())
    }

    /** What Today shows, what is being prepared, and whether a requested refresh is still waiting to start. */
    fun refreshState(): Flow<RefreshState> =
        combine(digests(), DigestWorker.manualWork(context), refreshRequestedAt) { list, work, requested ->
            refreshStateOf(list, work.map { it.state }, requested)
        }.distinctUntilChanged()

    fun digest(runId: String): Flow<Digest?> = digests().map { list -> list.firstOrNull { it.runId == runId } }
    fun items(runId: String): Flow<List<ItemEntity>> = db.items().forRun(runId)
    fun allItems(): Flow<List<ItemEntity>> = db.items().observeAll()
    fun pendingSync(): Flow<Int> = db.pending().count()
    fun profileFlow(): Flow<UserProfile> = db.profile().observe().map { it ?: UserProfile() }

    suspend fun latestRun(): RunEntity? = db.runs().latest()

    /** Today's date where the user lives. */
    suspend fun today(): String = pipeline.localToday(store.profile()).toString()

    // ------------------------------------------------------------------ feedback (all local)

    private suspend fun updateItem(id: String, change: (ItemEntity) -> ItemEntity?) = feedbackLock.withLock {
        val item = db.items().get(id) ?: return@withLock
        val updated = change(item) ?: return@withLock
        store.saveItem(updated.copy(updatedAt = now()))
    }

    suspend fun rate(id: String, rating: Int) = updateItem(id) { it.copy(rating = rating, stateAt = now()) }

    suspend fun comment(id: String, comment: String, chips: List<String>) = updateItem(id) {
        it.copy(comment = comment.trim().ifBlank { null }, reasonChips = chips, stateAt = now())
    }

    suspend fun seen(id: String) {
        if (!seenThisSession.add(id)) return
        updateItem(id) { if (it.seenAt != null) null else it.copy(seenAt = now()) }
    }

    suspend fun opened(id: String, dwellMs: Long) = updateItem(id) {
        val t = now()
        it.copy(openedAt = it.openedAt ?: t, seenAt = it.seenAt ?: t, openCount = it.openCount + 1, dwellMs = it.dwellMs + dwellMs)
    }

    suspend fun linkClicked(id: String) = updateItem(id) { it.copy(linkClickedAt = it.linkClickedAt ?: now()) }

    suspend fun dismiss(id: String) = updateItem(id) { it.copy(dismissedAt = it.dismissedAt ?: now()) }

    // ------------------------------------------------------------------ calendar

    /** Items this phone put into a calendar: item id to event id. */
    fun calendarLinks(): Flow<Map<String, Long>> =
        db.calendarLinks().observeAll().map { links -> links.associate { it.itemId to it.eventId } }

    suspend fun setCalendarTarget(target: CalendarTarget) = settings.setCalendarTarget(target)

    fun hasCalendarAccess(): Boolean = DeviceCalendar.hasPermission(context)

    /** Calendars events can go into (none without calendar access). */
    suspend fun calendars(): List<CalendarInfo> =
        if (!hasCalendarAccess()) emptyList()
        else withContext(Dispatchers.IO) { runCatching { DeviceCalendar.writable(context) }.getOrDefault(emptyList()) }

    fun requestCalendarSync(calendars: List<CalendarInfo>) = DeviceCalendar.requestSync(calendars)

    private suspend fun zone(): ZoneId = runCatching { ZoneId.of(store.profile().timezone) }.getOrDefault(ZoneId.systemDefault())

    private suspend fun markCalendar(id: String) = updateItem(id) { if (it.calendarAt != null) null else it.copy(calendarAt = now()) }

    /**
     * "Add to calendar": into [calendarId] if given, else into the calendar the setting points to (by
     * default the one named "aissist"). If that isn't possible it says what to do instead: show the
     * event that is already there, let the user choose a calendar, or open the Calendar app's form.
     */
    suspend fun addToCalendar(itemId: String, calendarId: Long? = null): CalendarResult {
        val item = db.items().get(itemId) ?: return CalendarResult.Failed("That item is gone")
        val event = CalendarEvents.from(item, zone()) ?: return CalendarResult.Failed("This item has no date")
        if (!hasCalendarAccess()) return CalendarResult.Form(event).also { markCalendar(itemId) }
        return try {
            withContext(Dispatchers.IO) { addWithAccess(itemId, event, calendarId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "adding to the calendar failed", e)
            CalendarResult.Failed("Couldn't add it to the calendar: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun addWithAccess(itemId: String, event: CalendarEvent, calendarId: Long?): CalendarResult {
        db.calendarLinks().get(itemId)?.let { link ->
            if (DeviceCalendar.exists(context, link.eventId)) return CalendarResult.AlreadyIn(link.eventId, link.startMs)
            db.calendarLinks().delete(itemId) // the user deleted it in the calendar: add it again
        }
        val calendars = DeviceCalendar.writable(context)
        val target = settings.current().calendarTarget
        if ((calendarId == null && target == CalendarTarget.App) || calendars.isEmpty()) {
            markCalendar(itemId)
            return CalendarResult.Form(event)
        }
        val calendar = if (calendarId != null) calendars.firstOrNull { it.id == calendarId } else CalendarEvents.resolve(target, calendars)
        if (calendar == null) {
            // Maybe the aissist calendar was just made on the web and hasn't reached the phone yet.
            DeviceCalendar.requestSync(calendars)
            return CalendarResult.Choose(itemId, CalendarEvents.forChooser(calendars))
        }
        DeviceCalendar.showAndSync(context, calendar)
        val eventId = DeviceCalendar.insert(context, calendar.id, event)
        db.calendarLinks().upsert(CalendarLink(itemId, eventId, calendar.id, event.startMs, now()))
        markCalendar(itemId)
        return CalendarResult.Added(itemId, eventId, calendar.name)
    }

    /** The Calendar app's form for an item (the user picks the calendar there). */
    suspend fun calendarForm(itemId: String): CalendarEvent? {
        val event = db.items().get(itemId)?.let { CalendarEvents.from(it, zone()) } ?: return null
        markCalendar(itemId)
        return event
    }

    /** Undo right after adding: removes the event again. */
    suspend fun undoCalendar(itemId: String) {
        withContext(Dispatchers.IO) {
            val link = db.calendarLinks().get(itemId) ?: return@withContext
            runCatching { DeviceCalendar.delete(context, link.eventId) }
            db.calendarLinks().delete(itemId)
        }
        updateItem(itemId) { it.copy(calendarAt = null) }
    }

    /** Forgets events the user deleted in the calendar, so their items offer "Add to calendar" again. */
    suspend fun pruneCalendarLinks() {
        if (!hasCalendarAccess()) return
        withContext(Dispatchers.IO) {
            runCatching {
                db.calendarLinks().all().forEach { if (!DeviceCalendar.exists(context, it.eventId)) db.calendarLinks().delete(it.itemId) }
            }
        }
    }

    // ------------------------------------------------------------------ profile and settings

    suspend fun me(): UserProfile = store.profile()

    suspend fun patchMe(patch: ProfilePatch): UserProfile {
        val p = store.profile()
        patch.timezone?.let { tz -> require(runCatching { ZoneId.of(tz) }.isSuccess) { "Unknown time zone $tz" } }
        patch.dailyRunTime?.let { require(Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(it)) { "The daily time must be HH:MM" } }
        val updated = p.copy(
            name = patch.name ?: p.name,
            about = patch.about ?: p.about,
            timezone = patch.timezone ?: p.timezone,
            locationName = patch.locationName ?: p.locationName,
            lat = patch.lat ?: p.lat,
            lon = patch.lon ?: p.lon,
            language = patch.language?.trim()?.ifEmpty { null } ?: p.language,
            dailyRunTime = patch.dailyRunTime ?: p.dailyRunTime,
            model = patch.model?.trim()?.ifEmpty { null } ?: p.model,
            searchModel = patch.searchModel?.trim()?.ifEmpty { null } ?: p.searchModel,
            profileModel = patch.profileModel?.trim()?.ifEmpty { null } ?: p.profileModel,
            updatedAt = now(),
        )
        store.saveProfile(updated)
        if (updated.dailyRunTime != p.dailyRunTime || updated.timezone != p.timezone) DigestWorker.scheduleMorning(context, updated)
        return updated
    }

    suspend fun geocode(q: String): List<Place> = geocode(http, q)

    /** Checks the key with OpenRouter, then keeps it (encrypted) on this device. */
    suspend fun setApiKey(key: String): KeyInfo {
        val trimmed = key.trim()
        require(trimmed.isNotEmpty()) { "Paste your OpenRouter API key" }
        val info = OpenRouter(http, { trimmed }).keyInfo()
        settings.setApiKey(trimmed)
        store.markDirty(RecordType.SECRET, "openrouter")
        return info
    }

    suspend fun keyInfo(): KeyInfo = llm.keyInfo()

    suspend fun costSince(since: Long): Double = db.runs().costSince(since)

    // ------------------------------------------------------------------ interests

    suspend fun interests(): List<Interest> = db.interests().list()
    fun interestsFlow(): Flow<List<Interest>> = db.interests().observe()

    private fun validateConfig(sourceType: String, cfg: JsonObject) {
        require(sourceType in SOURCE_TYPES) { "Unknown source type $sourceType" }
        when (sourceType) {
            "rss" -> {
                val urls = cfg.strings("urls")
                require(urls.isNotEmpty()) { "Add at least one feed URL" }
                require(urls.all { it.startsWith("http://") || it.startsWith("https://") }) { "Feed URLs must start with http:// or https://" }
            }
            "arxiv" -> require(cfg.strings("query").isNotEmpty() || cfg.strings("categories").isNotEmpty() || cfg.strings("keywords").isNotEmpty()) {
                "Add arXiv categories, keywords or a query"
            }
            "pubmed" -> require(cfg.strings("query").isNotEmpty()) { "Add a PubMed query" }
        }
    }

    suspend fun createInterest(input: InterestInput): Interest {
        require(input.title.isNotBlank()) { "Give the interest a title" }
        validateConfig(input.sourceType, input.sourceConfig)
        val position = (db.interests().list().maxOfOrNull { it.position } ?: -1) + 1
        val t = now()
        val i = Interest(
            id = newId(), title = input.title.trim(), description = input.description.trim(), sourceType = input.sourceType,
            sourceConfig = input.sourceConfig, maxItems = input.maxItems.coerceIn(1, 10), enabled = input.enabled,
            position = position, createdAt = t, updatedAt = t,
        )
        store.saveInterest(i)
        return i
    }

    suspend fun patchInterest(id: String, patch: InterestPatch): Interest {
        val i = db.interests().get(id) ?: throw IllegalArgumentException("That interest no longer exists")
        val type = patch.sourceType ?: i.sourceType
        val cfg = patch.sourceConfig ?: i.sourceConfig
        if (patch.sourceType != null || patch.sourceConfig != null) validateConfig(type, cfg)
        val updated = i.copy(
            title = patch.title?.trim() ?: i.title,
            description = patch.description?.trim() ?: i.description,
            sourceType = type,
            sourceConfig = cfg,
            maxItems = patch.maxItems?.coerceIn(1, 10) ?: i.maxItems,
            enabled = patch.enabled ?: i.enabled,
            position = patch.position ?: i.position,
            updatedAt = now(),
        )
        store.saveInterest(updated)
        return updated
    }

    /** Past items keep their interest's name; requests limited to it go with it. */
    suspend fun deleteInterest(id: String) {
        db.instructions().forInterest(id).forEach { store.deleteInstruction(it.id) }
        store.deleteInterest(id)
    }

    /** Runs the interest for real (costs a little) without saving anything. */
    suspend fun preview(id: String): PreviewResult = pipeline.preview(id)

    // ------------------------------------------------------------------ standing requests

    suspend fun instructions(): List<RequestRow> {
        val titles = db.interests().list().associate { it.id to it.title }
        return db.instructions().list().map { it.toRow(titles) }
    }

    private fun Instruction.toRow(titles: Map<String, String>) =
        RequestRow(id, text, interestId, interestId?.let { titles[it] }, sourceItemId, enabled, createdAt)

    suspend fun createInstruction(input: RequestInput): RequestRow {
        require(input.text.trim().length >= 3) { "Write a few words" }
        val t = now()
        val ins = Instruction(newId(), input.text.trim().take(1000), input.interestId, input.sourceItemId, true, t, t)
        store.saveInstruction(ins)
        return ins.toRow(db.interests().list().associate { it.id to it.title })
    }

    suspend fun setInstructionEnabled(id: String, enabled: Boolean) {
        val ins = db.instructions().get(id) ?: return
        store.saveInstruction(ins.copy(enabled = enabled, updatedAt = now()))
    }

    suspend fun deleteInstruction(id: String) = store.deleteInstruction(id)

    // ------------------------------------------------------------------ taste profile

    suspend fun tasteProfile(): TasteProfileInfo {
        val latest = db.taste().latest()
        return TasteProfileInfo(latest?.text.orEmpty(), latest?.createdAt, newFeedbackCount(store), db.taste().count())
    }

    suspend fun refreshTasteProfile() {
        refreshProfile(store, llm, force = true)
    }

    // ------------------------------------------------------------------ runs and sync

    /** Prepares a digest now, in the background (it keeps going if the app is closed). */
    suspend fun startRun(): String {
        if (!settings.current().hasApiKey) return "Add your OpenRouter API key in Settings first"
        if (db.interests().list().none { it.enabled }) return "Add an interest first (Settings → Your interests)"
        if (pipeline.isRunning) return "A refresh is already running"
        refreshRequestedAt.value = now()
        DigestWorker.runNow(context)
        return "Refreshing: new suggestions will replace Today's, and those move to the Archive"
    }

    /** Pull-to-refresh: syncs with the cloud copy when sync is on. */
    suspend fun sync() {
        if (settings.current().syncOn) cloud.syncNow()
    }

    companion object {
        /**
         * One entry per run, newest first. Items whose run row is missing (not synced yet, or from an
         * old import) get an entry of their own. A run "running" for hours was killed: it counts as failed.
         */
        fun buildDigests(runs: List<RunEntity>, counts: List<RunCount>, now: Long): List<Digest> {
            val byRun = counts.associateBy { it.runId }
            val fromRuns = runs.map { r ->
                val stale = r.status == "running" && now - r.startedAt > STALE_RUNNING.toMillis()
                Digest(
                    runId = r.id, date = r.digestDate, trigger = r.trigger,
                    status = if (stale) "failed" else r.status,
                    startedAt = r.startedAt, finishedAt = r.finishedAt, headline = r.headline, weather = r.weather,
                    // The run's own count arrives with it; the item rows may land a moment later (or sync later).
                    nItems = maxOf(byRun[r.id]?.n ?: 0, r.nItems), costUsd = r.costUsd,
                    error = if (stale) "This refresh stopped before it finished" else r.error,
                    results = if (!stale) r.results else r.results.map {
                        if (it.status == InterestResult.PENDING) it.copy(status = InterestResult.FAILED, message = "the run stopped") else it
                    },
                )
            }
            val known = runs.mapTo(HashSet()) { it.id }
            val orphans = counts.filter { it.runId !in known }.map { c ->
                Digest(runId = c.runId, date = c.digestDate, trigger = "unknown", status = "done", startedAt = c.firstAt, nItems = c.n)
            }
            return (fromRuns + orphans).sortedWith(compareByDescending<Digest> { it.startedAt }.thenByDescending { it.runId })
        }

        /**
         * Today shows the newest finished refresh; a newer one still running is shown as progress.
         * [manualWork]: states of the "refresh now" job; [requestedAt]: when it was asked for.
         */
        fun refreshStateOf(list: List<Digest>, manualWork: List<WorkInfo.State>, requestedAt: Long?): RefreshState {
            val running = list.firstOrNull()?.takeIf { it.isRunning }
            val current = list.firstOrNull { !it.isRunning }
            val waiting = manualWork.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }
            // The job starts with a cloud sync, so its run can take a moment to appear.
            val starting = manualWork.any { it == WorkInfo.State.RUNNING } && requestedAt != null &&
                list.none { it.startedAt >= requestedAt }
            return RefreshState(current = current, running = running, queued = running == null && (waiting || starting))
        }

        fun friendlyError(e: Throwable): String = when (e) {
            is LlmException -> when (e.status) {
                401 -> "OpenRouter did not accept the API key. Check that it was copied whole."
                402 -> "Your OpenRouter account is out of credits."
                429 -> "OpenRouter is rate-limiting requests. Try again in a minute."
                else -> e.message ?: "The model request failed"
            }
            is HttpStatusException -> when (e.code) {
                401, 403 -> "The server refused access (HTTP ${e.code}). Check the token."
                404 -> "Not found (HTTP 404). Check the address."
                else -> "The website answered HTTP ${e.code}"
            }
            // Network failures name their cause, with the system's own message on a second line.
            is UnknownHostException -> "Can't find that address. Is the phone online?\n${e.message}"
            is SSLException -> "The secure connection failed.\n${e.message}"
            is ConnectException -> "Nothing answered at that address.\n${e.message}"
            is SocketTimeoutException -> "No answer in time. Try again.\n${e.message}"
            is IOException -> "Network problem.\n${e.javaClass.simpleName}: ${e.message}"
            is IllegalArgumentException, is IllegalStateException -> e.message ?: "That didn't work"
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}

/** The local date in [zone] for an epoch-millis time. */
fun localDate(ms: Long, zone: ZoneId): LocalDate = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

internal fun JsonObject.withStrings(key: String, values: List<String>): JsonObject =
    JsonObject(this + (key to JsonArray(values.map { JsonPrimitive(it) })))

/** [current]: the refresh Today shows. [running]: one being prepared now. [queued]: asked for, not started yet. */
data class RefreshState(val current: Digest? = null, val running: Digest? = null, val queued: Boolean = false) {
    val busy: Boolean get() = running != null || queued
}
