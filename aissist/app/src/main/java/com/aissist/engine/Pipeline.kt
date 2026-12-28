package com.aissist.engine

import android.util.Log
import com.aissist.data.CATEGORIES
import com.aissist.data.Interest
import com.aissist.data.InterestResult
import com.aissist.data.ItemEntity
import com.aissist.data.ItemLink
import com.aissist.data.PreviewCandidate
import com.aissist.data.PreviewResult
import com.aissist.data.RunEntity
import com.aissist.data.URGENCIES
import com.aissist.data.UserProfile
import com.aissist.data.newId
import com.aissist.engine.sources.Candidate
import com.aissist.engine.sources.EngineConfig
import com.aissist.engine.sources.FetchContext
import com.aissist.engine.sources.SourceResult
import com.aissist.engine.sources.WeatherInfo
import com.aissist.engine.sources.fetchForInterest
import com.aissist.engine.sources.fetchWeather
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

private const val TAG = "aissist-pipeline"
private val URGENCY_ORDER = mapOf("today" to 0, "soon" to 1, "fyi" to 2)
const val MIN_RELEVANCE = 0.3

/** An item on its way into the digest (the Python version's dict). */
data class Draft(
    val interestId: String?,
    val title: String,
    val summary: String,
    val whyRelevant: String,
    val category: String,
    val url: String?,
    val sourceName: String?,
    var imageUrl: String?,
    val eventStart: String?,
    val eventEnd: String?,
    val location: String?,
    val relevance: Double,
    val urgency: String,
    val dedupeKey: String,
    var detailsTitle: String? = null,
    var details: String? = null,
    val enrichQuery: String? = null,
    var links: List<ItemLink> = emptyList(),
)

class InterestOutcome(val interest: Interest) {
    var items: List<Draft> = emptyList()
    var candidates: List<Candidate> = emptyList()
    /** Why it failed (without the interest's title). */
    var error: String? = null
    /** Why nothing came of it, when it didn't fail. */
    var note: String? = null
    val usage = Usage()

    /** [kept]: how many of its items made it into the digest (null = use its own count). */
    fun result(kept: Int? = null): InterestResult {
        val n = kept ?: items.size
        return InterestResult(
            interestId = interest.id, title = interest.title, sourceType = interest.sourceType,
            status = when {
                error != null -> InterestResult.FAILED
                n > 0 -> InterestResult.OK
                else -> InterestResult.EMPTY
            },
            nItems = n, nCandidates = candidates.size, message = error ?: note.takeIf { n == 0 },
        )
    }
}

fun pendingResult(i: Interest) = InterestResult(i.id, i.title, i.sourceType, InterestResult.PENDING)

/** Parses ISO 8601 with or without an offset, or a bare date. */
fun parseIsoTime(value: String?): Pair<LocalDate, String>? {
    val v = value?.trim()?.ifEmpty { null } ?: return null
    runCatching { OffsetDateTime.parse(v.replace("Z", "+00:00")) }.getOrNull()?.let {
        return it.toLocalDate() to it.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
    }
    runCatching { LocalDateTime.parse(v) }.getOrNull()?.let { return it.toLocalDate() to it.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME) }
    // A date alone stays a date: the app shows it without a time and adds it to calendars as an all-day event.
    runCatching { LocalDate.parse(v) }.getOrNull()?.let { return it to it.toString() }
    return null
}

private fun textOrNull(v: String?, limit: Int): String? = v?.trim()?.ifEmpty { null }?.take(limit)

/**
 * Keeps only items backed by a real candidate; fixes URLs; drops past events and weak picks.
 * [allowExtras]: the user has standing requests for this interest, so requested details and the
 * enrichment search query are kept (otherwise they are dropped as noise).
 */
fun guardItems(
    curated: List<CuratedItem>,
    candidates: List<Candidate>,
    interest: Interest,
    today: LocalDate,
    allowExtras: Boolean = false,
): List<Draft> {
    val byId = candidates.associateBy { it.id }
    val byUrl = candidates.filter { it.url != null }.associateBy { normalizeUrl(it.url!!) }
    val used = mutableSetOf<String>()
    val out = mutableListOf<Draft>()
    for (it in curated) {
        // An exact URL match is stronger evidence than the id (models sometimes mis-number).
        val cand = it.url?.let { u -> byUrl[normalizeUrl(u)] } ?: byId[it.candidateId.orEmpty()]
        val url: String?
        val image: String?
        val source: String?
        val key: String
        if (interest.sourceType == "knowledge" && candidates.isEmpty()) {
            url = null; image = null; source = it.sourceName
            key = makeDedupeKey(null, "${interest.id}:${it.title}")
        } else if (cand == null) {
            Log.i(TAG, "dropping item not backed by a candidate: ${it.title} (${it.url})")
            continue
        } else {
            if (!used.add(cand.id)) continue
            url = cand.url; image = cand.imageUrl; source = cand.sourceName ?: it.sourceName
            key = cand.dedupeKey
        }
        val relevance = it.relevance.coerceIn(0.0, 1.0)
        if (relevance < MIN_RELEVANCE) continue
        val start = parseIsoTime(it.eventStart)
        val end = parseIsoTime(it.eventEnd)
        val last = end ?: start
        if (last != null && last.first.isBefore(today)) {
            Log.i(TAG, "dropping past event ${it.title} (${last.second})")
            continue
        }
        out += Draft(
            interestId = interest.id,
            title = it.title.trim().take(200),
            summary = it.summary.trim(),
            whyRelevant = it.whyRelevant.trim(),
            category = it.category.takeIf { c -> c in CATEGORIES } ?: "other",
            url = url,
            sourceName = source,
            imageUrl = image,
            eventStart = start?.second,
            eventEnd = end?.second,
            location = it.location?.ifBlank { null },
            relevance = relevance,
            urgency = it.urgency.takeIf { u -> u in URGENCIES } ?: "fyi",
            dedupeKey = key,
            detailsTitle = if (allowExtras && !it.details.isNullOrBlank()) textOrNull(it.detailsTitle, 60) else null,
            details = if (allowExtras) textOrNull(it.details, 2000) else null,
            enrichQuery = if (allowExtras) textOrNull(it.enrichQuery, 300) else null,
        )
    }
    return out.sortedByDescending { it.relevance }.take(interest.maxItems)
}

fun defaultOrder(items: List<Draft>): List<Draft> = items.sortedWith(compareBy({ URGENCY_ORDER[it.urgency] ?: 3 }, { -it.relevance }))

fun fallbackHeadline(items: List<Draft>): String = when (items.size) {
    0 -> "A quiet day: nothing new matched your interests."
    1 -> items[0].title
    else -> "${items.size} things for you today · ${items[0].title}"
}

const val EDITOR_SYSTEM = "You are aissist's editor. Order today's items for the user's morning digest " +
    "(most important and time-sensitive first, mixing topics so the top is varied) and write one short, " +
    "warm, specific headline (max ~110 characters) that teases the two or three best items. " +
    "Write the headline in {language}. Return every key exactly once."

suspend fun finalPass(
    llm: OpenRouter,
    config: EngineConfig,
    p: UserProfile,
    taste: String,
    todayCtx: String,
    items: List<Draft>,
    titles: Map<String?, String>,
): Triple<String, List<Draft>, Usage> {
    if (items.size < 2) return Triple(fallbackHeadline(items), items, Usage())
    val keyed = items.mapIndexed { i, it -> "k${i + 1}" to it }.toMap()
    val lines = keyed.map { (k, it) ->
        buildJsonObject {
            put("key", k)
            put("interest", titles[it.interestId])
            put("title", it.title)
            put("why", it.whyRelevant)
            put("urgency", it.urgency)
            put("relevance", Math.round(it.relevance * 100) / 100.0)
            put("event_start", it.eventStart?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
        }.toString()
    }
    val prompt = "$todayCtx\n\n# Taste profile (excerpt)\n${taste.take(1500).ifEmpty { "(none yet)" }}\n\n# Items\n" + lines.joinToString("\n")
    val (res, usage) = try {
        llm.chatJson(EDITOR_SYSTEM.replace("{language}", p.language), prompt, Schemas.digestOrder, "digest_order",
            DigestOrder.serializer(), model = config.model, maxTokens = 1500)
    } catch (e: LlmException) {
        Log.w(TAG, "final pass failed: ${e.message}")
        val ordered = defaultOrder(items)
        return Triple(fallbackHeadline(ordered), ordered, e.usage)
    }
    val seen = mutableSetOf<String>()
    val ordered = mutableListOf<Draft>()
    for (k in res.order) {
        val it = keyed[k] ?: continue
        if (seen.add(k)) ordered += it
    }
    ordered += defaultOrder(keyed.filterKeys { it !in seen }.values.toList())
    val headline = res.headline.trim().ifEmpty { fallbackHeadline(ordered) }
    return Triple(headline.take(200), ordered, usage)
}

private val OG = Regex("<meta\\s[^>]*(?:property|name)\\s*=\\s*[\"'](?:og:image|twitter:image)(?::src)?[\"'][^>]*>", RegexOption.IGNORE_CASE)
private val CONTENT = Regex("content\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)

suspend fun fetchOgImage(http: Http, url: String): String? = try {
    val r = http.get(url, mapOf("User-Agent" to USER_AGENT), timeoutMs = 8_000, maxBytes = 300_000, stopAtHeadEnd = true)
    if (r.code >= 400 || r.contentType?.contains("html", ignoreCase = true) != true) null
    else OG.find(r.body)?.value?.let { CONTENT.find(it) }?.groupValues?.get(1)?.trim()?.let { src ->
        runCatching { URI(r.finalUrl).resolve(unescapeHtml(src)).toString() }.getOrNull()
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

suspend fun enrichImages(http: Http, items: List<Draft>, sourceTypes: Map<String?, String>) = coroutineScope {
    val sem = Semaphore(6)
    items.filter { it.url != null && it.imageUrl == null && sourceTypes[it.interestId] in setOf("web_search", "rss") }
        .map { d -> async { sem.withPermit { d.imageUrl = fetchOgImage(http, d.url!!) } } }
        .awaitAll()
}

/**
 * The daily run: fetch -> dedupe -> curate (LLM) -> guard -> order -> enrich -> store.
 * One instance per process, so two runs never overlap.
 */
class Pipeline(
    private val store: EngineStore,
    private val http: Http,
    private val llm: OpenRouter,
    private val clock: () -> Instant = Instant::now,
) {
    private val lock = Mutex()
    val isRunning: Boolean get() = lock.isLocked

    fun localToday(p: UserProfile): LocalDate = ZonedDateTime.ofInstant(clock(), zoneOf(p)).toLocalDate()

    private suspend fun weatherFor(p: UserProfile): WeatherInfo? {
        if (p.lat == null || p.lon == null) return null
        return try {
            fetchWeather(http, p.lat, p.lon, zoneOf(p).id, p.locationName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "weather fetch failed: $e")
            null
        }
    }

    private suspend fun processInterest(
        interest: Interest,
        p: UserProfile,
        taste: String,
        fctx: FetchContext,
        shown: Set<String>,
        todayCtx: String,
        requests: List<String>,
    ): InterestOutcome {
        val out = InterestOutcome(interest)
        val res: SourceResult = try {
            fetchForInterest(interest, fctx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmException) {
            out.error = "search failed: ${e.message}"
            out.usage.add(e.usage)
            return out
        } catch (e: Exception) { // one bad source must not stop the run
            out.error = "fetch failed: ${e.message ?: e.javaClass.simpleName}"
            return out
        }
        out.usage.add(res.usage)
        val seenKeys = mutableSetOf<String>()
        val cands = res.candidates.filter { c -> c.dedupeKey !in shown && seenKeys.add(c.dedupeKey) }.take(fctx.config.maxCandidates)
        cands.forEachIndexed { i, c -> c.id = "c${i + 1}" }
        out.candidates = cands
        if (cands.isEmpty() && interest.sourceType != "knowledge") {
            out.note = if (res.candidates.isEmpty()) "nothing found" else "nothing new since the last run"
            return out
        }
        val userCtx = userContext(store, p, taste, interest, clock())
        val (system, prompt) = curationPrompt(interest, p, todayCtx, userCtx, cands, res.notes, requests)
        val curated = try {
            val (list, usage) = llm.chatJson(system, prompt, Schemas.curatedList, "curated_items", CuratedList.serializer(), model = fctx.config.model)
            out.usage.add(usage)
            list
        } catch (e: LlmException) {
            out.error = "curation failed: ${e.message}"
            out.usage.add(e.usage)
            return out
        }
        out.items = guardItems(curated.items, cands, interest, fctx.today, allowExtras = requests.isNotEmpty())
        if (out.items.isEmpty()) {
            out.note = if (cands.isEmpty()) "nothing worth showing today" else "none of ${cands.size} new finds was a good match"
        }
        return out
    }

    private fun fetchContext(p: UserProfile, config: EngineConfig, since: Instant, weather: WeatherInfo?, taste: String, avoid: List<String>) =
        FetchContext(http, llm, config, p, since, localToday(p), weather, avoid, taste.take(800))

    /** Runs today's digest. Returns null if a run is already in progress. */
    suspend fun runDigest(trigger: String, interestIds: Set<String>? = null): RunEntity? {
        if (!lock.tryLock()) {
            Log.i(TAG, "a run is already in progress; skipping")
            return null
        }
        try {
            return run(trigger, interestIds)
        } finally {
            lock.unlock()
        }
    }

    private suspend fun run(trigger: String, interestIds: Set<String>?): RunEntity {
        // Runs left "running" by a killed process can never finish.
        for (r in store.runningRuns()) {
            store.saveRun(r.copy(status = "failed", error = "interrupted", finishedAt = clock().toEpochMilli(), updatedAt = clock().toEpochMilli()))
        }
        val p = store.profile()
        val config = EngineConfig.from(p)
        val taste = store.tasteProfile()?.text.orEmpty()
        val interests = store.interests().filter { it.enabled && (interestIds == null || it.id in interestIds) }
        val lastDone = store.lastDoneRun()
        val shown = store.shownKeys()
        val today = localToday(p)
        val now = clock()
        var run = RunEntity(
            id = newId(), digestDate = today.toString(), trigger = trigger, status = "running", model = config.model,
            startedAt = now.toEpochMilli(), updatedAt = now.toEpochMilli(), results = interests.map(::pendingResult),
        )
        store.saveRun(run)
        // Each interest's result is saved as soon as it is known, so the app can show progress.
        val progress = Mutex()

        var since = lastDone?.let { Instant.ofEpochMilli(it.startedAt) } ?: now.minus(Duration.ofDays(2))
        since = maxOf(minOf(since, now.minus(Duration.ofDays(1))), now.minus(Duration.ofDays(7)))

        try {
            val weather = weatherFor(p)
            val todayCtx = todayContext(p, weather, now)
            val titles: Map<String?, String> = interests.associate { it.id to it.title }
            val sourceTypes: Map<String?, String> = interests.associate { it.id to it.sourceType }
            val instructions = store.instructions()
            val sem = Semaphore(config.maxConcurrency)
            val outcomes = coroutineScope {
                interests.map { interest ->
                    async {
                        sem.withPermit {
                            val avoid = recentTitles(store, interest.id, now)
                            val fctx = fetchContext(p, config, since, weather, taste, avoid)
                            val o = processInterest(interest, p, taste, fctx, shown, todayCtx, standingRequests(instructions, interest.id))
                            progress.withLock {
                                val r = o.result()
                                run = run.copy(results = run.results.map { if (it.interestId == interest.id) r else it },
                                    updatedAt = clock().toEpochMilli())
                                store.saveRun(run)
                            }
                            o
                        }
                    }
                }.awaitAll()
            }
            val usage = Usage()
            val errors = mutableListOf<String>()
            val items = mutableListOf<Draft>()
            val keys = mutableSetOf<String>()
            for (o in outcomes) {
                usage.add(o.usage)
                o.error?.let { errors += "${o.interest.title}: $it"; Log.w(TAG, "${o.interest.title}: $it") }
                o.items.forEach { if (keys.add(it.dedupeKey)) items += it }
            }

            val (headline, ordered, u) = finalPass(llm, config, p, taste, todayCtx, items, titles)
            usage.add(u)
            val requestsByInterest: Map<String?, List<String>> = interests.associate { it.id to standingRequests(instructions, it.id) }
            usage.add(enrichItems(llm, config, p, ordered, requestsByInterest))
            enrichImages(http, ordered, sourceTypes)

            val stored = clock().toEpochMilli()
            store.saveItems(ordered.mapIndexed { rank, d ->
                ItemEntity(
                    id = newId(), runId = run.id, digestDate = today.toString(), interestId = d.interestId,
                    interestTitle = titles[d.interestId], title = d.title, summary = d.summary, whyRelevant = d.whyRelevant,
                    category = d.category, url = d.url, sourceName = d.sourceName, imageUrl = d.imageUrl,
                    eventStart = d.eventStart, eventEnd = d.eventEnd, location = d.location, detailsTitle = d.detailsTitle,
                    details = d.details, links = d.links, relevance = d.relevance, urgency = d.urgency, rank = rank,
                    dedupeKey = d.dedupeKey, createdAt = stored, updatedAt = stored,
                )
            })
            val allFailed = interests.isNotEmpty() && errors.size == interests.size
            // Counted after ordering: an item two interests both found is kept once.
            val kept = ordered.groupingBy { it.interestId }.eachCount()
            run = run.copy(
                status = if (allFailed) "failed" else "done",
                results = outcomes.map { it.result(kept[it.interest.id] ?: 0) },
                headline = headline,
                weather = weather?.today(),
                nItems = ordered.size,
                promptTokens = usage.promptTokens,
                completionTokens = usage.completionTokens,
                costUsd = Math.round(usage.costUsd * 1e6) / 1e6,
                error = errors.joinToString("\n").take(4000).ifEmpty { null },
                finishedAt = clock().toEpochMilli(),
                updatedAt = clock().toEpochMilli(),
            )
            store.saveRun(run)
            Log.i(TAG, "run ${run.id}: ${run.status}, ${run.nItems} items, $${run.costUsd}")
            return run
        } catch (e: Throwable) {
            val msg = if (e is CancellationException) "cancelled" else "${e.javaClass.simpleName}: ${e.message}"
            val results = run.results.map {
                if (it.status == InterestResult.PENDING) it.copy(status = InterestResult.FAILED, message = "the run stopped") else it
            }
            // Saved even when cancelled, or the run would look busy for hours.
            withContext(NonCancellable) {
                store.saveRun(run.copy(status = "failed", error = msg.take(4000), results = results,
                    finishedAt = clock().toEpochMilli(), updatedAt = clock().toEpochMilli()))
            }
            throw e
        }
    }

    /** Fetches and curates one interest without saving anything (the Preview button). */
    suspend fun preview(interestId: String): PreviewResult {
        val p = store.profile()
        val config = EngineConfig.from(p)
        val interest = store.interests().firstOrNull { it.id == interestId } ?: throw IllegalArgumentException("interest not found")
        val taste = store.tasteProfile()?.text.orEmpty()
        val now = clock()
        val weather = weatherFor(p)
        val fctx = fetchContext(p, config, now.minus(Duration.ofDays(2)), weather, taste, recentTitles(store, interestId, now))
        val o = processInterest(interest, p, taste, fctx, store.shownKeys(), todayContext(p, weather, now),
            standingRequests(store.instructions(), interestId))
        return PreviewResult(
            candidates = o.candidates.map { PreviewCandidate(it.id, it.title, it.url, it.published, it.sourceName) },
            items = o.items.mapIndexed { i, d ->
                ItemEntity(
                    id = "preview-$i", runId = "", digestDate = localToday(p).toString(), interestId = interest.id,
                    interestTitle = interest.title, title = d.title, summary = d.summary, whyRelevant = d.whyRelevant,
                    category = d.category, url = d.url, sourceName = d.sourceName, eventStart = d.eventStart,
                    location = d.location, relevance = d.relevance, urgency = d.urgency, dedupeKey = d.dedupeKey,
                )
            },
            note = o.error ?: o.note,
        )
    }
}
