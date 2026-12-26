package com.aissist.app.data

import com.aissist.app.data.api.AppJson
import com.aissist.app.data.api.ApiProvider
import com.aissist.app.data.api.DigestSummaryDto
import com.aissist.app.data.api.FeedbackBatchDto
import com.aissist.app.data.api.FeedbackEventDto
import com.aissist.app.data.api.FeedbackInDto
import com.aissist.app.data.api.GeocodeDto
import com.aissist.app.data.api.InstructionDto
import com.aissist.app.data.api.InstructionInDto
import com.aissist.app.data.api.InstructionPatchDto
import com.aissist.app.data.api.InterestDto
import com.aissist.app.data.api.InterestInDto
import com.aissist.app.data.api.InterestPatchDto
import com.aissist.app.data.api.Links
import com.aissist.app.data.api.NotConfiguredException
import com.aissist.app.data.api.PreviewDto
import com.aissist.app.data.api.RunDto
import com.aissist.app.data.api.TasteProfileDto
import com.aissist.app.data.api.UserDto
import com.aissist.app.data.api.UserPatchDto
import com.aissist.app.data.db.AppDatabase
import com.aissist.app.data.db.CHIP_SEP
import com.aissist.app.data.db.DigestEntity
import com.aissist.app.data.db.ItemEntity
import com.aissist.app.data.db.OutboxEntity
import com.aissist.app.data.db.toEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonNull
import retrofit2.HttpException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException

data class SyncResult(val newItems: Int, val latest: DigestEntity?)

/**
 * Single source of truth for the UI. Reads come from Room (works offline). Feedback is written
 * locally first, then queued in the outbox and uploaded; failed uploads are retried by WorkManager.
 */
class Repository(
    private val db: AppDatabase,
    private val settings: SettingsStore,
    private val apis: ApiProvider,
    private val scope: CoroutineScope,
    private val onFlushFailed: () -> Unit,
) {
    private val itemDao = db.items()
    private val digestDao = db.digests()
    private val outboxDao = db.outbox()
    private val syncMutex = Mutex()
    private val flushMutex = Mutex()
    private val seenThisSession: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun digests(): Flow<List<DigestEntity>> = digestDao.all()
    fun digest(date: String): Flow<DigestEntity?> = digestDao.observe(date)
    fun items(date: String): Flow<List<ItemEntity>> = itemDao.forDate(date)
    fun allItems(): Flow<List<ItemEntity>> = itemDao.all()
    fun pendingFeedback(): Flow<Int> = outboxDao.count()

    // ------------------------------------------------------------------ sync

    suspend fun sync(): SyncResult = syncMutex.withLock {
        flushOutbox()
        val api = apis.api()
        runCatching { api.me() }.getOrNull()?.let { settings.setProfile(it.name, it.dailyRunTime) }
        val summaries = api.digests(60)
        digestDao.upsertAll(summaries.map { it.toEntity() })
        var since = settings.current().itemsSince
        var added = 0
        while (true) {
            val page = api.items(since, PAGE)
            if (page.items.isNotEmpty()) {
                added += itemDao.insertAll(page.items.map { it.toEntity() }).count { it != -1L }
            }
            since = page.nextSince ?: since
            if (page.items.size < PAGE) break
        }
        settings.setItemsSince(since)
        SyncResult(added, summaries.firstOrNull()?.toEntity())
    }

    /** Uploads queued feedback. Returns false if something is left (offline, server error). */
    suspend fun flushOutbox(): Boolean = flushMutex.withLock { doFlush() }

    private suspend fun doFlush(): Boolean {
        val api = try {
            apis.api()
        } catch (e: NotConfiguredException) {
            return false
        }
        while (true) {
            val batch = outboxDao.batch(200)
            if (batch.isEmpty()) return true
            val payloads = batch.mapNotNull { runCatching { AppJson.decodeFromString(FeedbackInDto.serializer(), it.payload) }.getOrNull() }
            try {
                if (payloads.isNotEmpty()) api.feedback(FeedbackBatchDto(payloads))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return false
            }
            outboxDao.delete(batch.map { it.id })
        }
    }

    // ------------------------------------------------------------------ feedback (local first)

    private suspend fun enqueue(fb: FeedbackInDto) {
        outboxDao.insert(OutboxEntity(itemId = fb.itemId, payload = AppJson.encodeToString(FeedbackInDto.serializer(), fb)))
        scope.launch { if (!flushOutbox()) onFlushFailed() }
    }

    private fun event(id: String, type: String, dwellMs: Long? = null) = FeedbackInDto(
        itemId = id,
        events = listOf(FeedbackEventDto(id = UUID.randomUUID().toString(), type = type, at = now(), dwellMs = dwellMs)),
    )

    suspend fun rate(id: String, rating: Int) {
        itemDao.setRating(id, rating)
        enqueue(FeedbackInDto(itemId = id, rating = rating, stateAt = now()))
    }

    suspend fun comment(id: String, comment: String, chips: List<String>) {
        itemDao.setComment(id, comment.trim().ifBlank { null }, chips.joinToString(CHIP_SEP))
        enqueue(FeedbackInDto(itemId = id, comment = comment.trim(), reasonChips = chips, stateAt = now()))
    }

    suspend fun seen(id: String) {
        if (!seenThisSession.add(id)) return
        val item = itemDao.get(id) ?: return
        if (item.seen) return
        itemDao.markSeen(id)
        enqueue(event(id, "seen"))
    }

    suspend fun opened(id: String, dwellMs: Long) {
        itemDao.markOpened(id)
        enqueue(event(id, "opened", dwellMs))
    }

    suspend fun linkClicked(id: String) {
        itemDao.markLinkClicked(id)
        enqueue(event(id, "link_clicked"))
    }

    suspend fun dismiss(id: String) {
        itemDao.markDismissed(id)
        enqueue(event(id, "dismissed"))
    }

    // ------------------------------------------------------------------ server passthroughs

    suspend fun me(): UserDto = apis.api().me()
    suspend fun patchMe(patch: UserPatchDto): UserDto = apis.api().patchMe(patch).also {
        settings.setProfile(it.name, it.dailyRunTime)
    }
    suspend fun geocode(q: String): List<GeocodeDto> = apis.api().geocode(q)
    suspend fun interests(): List<InterestDto> = apis.api().interests()
    suspend fun createInterest(body: InterestInDto): InterestDto = apis.api().createInterest(body)
    suspend fun patchInterest(id: Int, body: InterestPatchDto): InterestDto = apis.api().patchInterest(id, body)
    suspend fun deleteInterest(id: Int) {
        val r = apis.api().deleteInterest(id)
        if (!r.isSuccessful) throw HttpException(r)
    }
    suspend fun preview(id: Int): PreviewDto = apis.api().preview(id)
    suspend fun instructions(): List<InstructionDto> = apis.api().instructions()
    suspend fun createInstruction(body: InstructionInDto): InstructionDto = apis.api().createInstruction(body)
    suspend fun setInstructionEnabled(id: Int, enabled: Boolean): InstructionDto =
        apis.api().patchInstruction(id, InstructionPatchDto(enabled = enabled))
    suspend fun deleteInstruction(id: Int) {
        val r = apis.api().deleteInstruction(id)
        if (!r.isSuccessful) throw HttpException(r)
    }
    suspend fun tasteProfile(): TasteProfileDto = apis.api().tasteProfile()
    suspend fun refreshTasteProfile() {
        apis.api().refreshTasteProfile()
    }

    suspend fun startRun(): String {
        val r = apis.api().startRun()
        return when (r.code()) {
            202 -> "On it: your digest is being prepared…"
            409 -> "A digest is already being prepared"
            429 -> "Daily refresh limit reached"
            401 -> "The server rejected this device's token"
            else -> "Server answered ${r.code()}"
        }
    }

    suspend fun latestRun(): RunDto? {
        val el = apis.api().latestRun()
        return if (el is JsonNull) null else AppJson.decodeFromJsonElement(RunDto.serializer(), el)
    }

    /** Verifies the server and token, then stores them. Local data is reset when the account changes. */
    suspend fun connect(url: String, token: String): UserDto {
        val base = Links.normalizeBaseUrl(url)
        val me = apis.build(base, token.trim()).me()
        val old = settings.current()
        if (old.serverUrl != base || old.token != token.trim()) {
            itemDao.clear()
            digestDao.clear()
            outboxDao.clear()
        }
        settings.setServer(base, token.trim(), me.name)
        settings.setProfile(me.name, me.dailyRunTime)
        return me
    }

    suspend fun disconnect() {
        itemDao.clear()
        digestDao.clear()
        outboxDao.clear()
        settings.disconnect()
    }

    companion object {
        private const val PAGE = 300
        fun now(): String = Instant.now().toString()

        fun friendlyError(e: Throwable): String = when (e) {
            is NotConfiguredException -> "Connect to your aissist server first"
            is HttpException -> when (e.code()) {
                401 -> "The server rejected this device's token"
                404 -> "Not found on the server"
                422 -> "The server didn't accept that: check the fields"
                else -> "Server error ${e.code()}"
            }
            // Network failures name their cause, with the system's own message on a second line.
            is UnknownHostException ->
                "Can't find the server's name. Check the address and that Tailscale is on.\n${e.message}"
            is SSLException ->
                "The secure connection failed. Use the full https://<machine>.<tailnet>.ts.net address.\n${e.message}"
            is ConnectException -> "Nothing answered at that address and port.\n${e.message}"
            is SocketTimeoutException -> "The server didn't answer in time. Is Tailscale on?\n${e.message}"
            is IOException -> "Can't reach the server. Is Tailscale on?\n${e.javaClass.simpleName}: ${e.message}"
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}

private fun DigestSummaryDto.toEntity() = DigestEntity(
    date = date,
    headline = headline,
    weatherJson = weather?.let { AppJson.encodeToString(com.aissist.app.data.api.WeatherDto.serializer(), it) },
    nItems = nItems,
    status = status,
)
