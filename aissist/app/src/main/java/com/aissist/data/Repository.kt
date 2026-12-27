package com.aissist.data

import android.content.Context
import com.aissist.engine.Http
import com.aissist.engine.HttpStatusException
import com.aissist.engine.KeyInfo
import com.aissist.engine.LlmException
import com.aissist.engine.OpenRouter
import com.aissist.engine.Pipeline
import com.aissist.engine.newFeedbackCount
import com.aissist.engine.refreshProfile
import com.aissist.engine.sources.geocode
import com.aissist.engine.strings
import com.aissist.sync.CloudSync
import com.aissist.work.DigestWorker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    private fun now() = System.currentTimeMillis()

    // ------------------------------------------------------------------ digests and items

    fun digests(): Flow<List<Digest>> = combine(db.runs().observeAll(), db.items().countsByDate()) { runs, counts ->
        buildDigests(runs, counts.associate { it.digestDate to it.n })
    }

    fun digest(date: String): Flow<Digest?> = digests().map { list -> list.firstOrNull { it.date == date } }
    fun items(date: String): Flow<List<ItemEntity>> = db.items().forDate(date)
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
        if (pipeline.isRunning) return "A digest is already being prepared"
        DigestWorker.runNow(context)
        return "On it: your digest is being prepared…"
    }

    /** Pull-to-refresh: syncs with the cloud copy when sync is on. */
    suspend fun sync() {
        if (settings.current().syncOn) cloud.syncNow()
    }

    companion object {
        fun buildDigests(runs: List<RunEntity>, counts: Map<String, Int>): List<Digest> {
            val byDate = runs.groupBy { it.digestDate }
            val dates = (byDate.keys + counts.keys).toSortedSet(compareByDescending<String> { it })
            return dates.map { date ->
                val rs = byDate[date].orEmpty().sortedByDescending { it.startedAt }
                val latest = rs.firstOrNull()
                val done = rs.firstOrNull { it.status == "done" }
                val source = done ?: latest
                Digest(
                    date = date,
                    headline = source?.headline,
                    weather = source?.weather ?: rs.firstNotNullOfOrNull { it.weather },
                    nItems = counts[date] ?: 0,
                    status = when {
                        rs.any { it.status == "running" } -> "running"
                        latest == null -> "done"
                        else -> latest.status
                    },
                    costUsd = rs.sumOf { it.costUsd },
                    error = latest?.takeIf { it.status == "failed" }?.error,
                )
            }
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
