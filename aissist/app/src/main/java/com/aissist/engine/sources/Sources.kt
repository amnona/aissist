package com.aissist.engine.sources

import com.aissist.data.Interest
import com.aissist.data.UserProfile
import com.aissist.engine.Http
import com.aissist.engine.OpenRouter
import com.aissist.engine.Usage
import com.aissist.engine.makeDedupeKey
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate

class SourceException(message: String) : Exception(message)

/** A real thing a source found; the curation call may only pick from these. */
data class Candidate(
    val title: String,
    val url: String? = null,
    val summary: String = "",
    val published: String? = null,
    val sourceName: String? = null,
    val imageUrl: String? = null,
    val publishedAt: Instant? = null,
    var id: String = "", // assigned by the pipeline ("c1", "c2", ...)
) {
    val dedupeKey: String get() = makeDedupeKey(url, title)

    fun promptJson(): String = buildJsonObject {
        put("id", id)
        put("title", title)
        url?.let { put("url", it) }
        published?.let { put("published", it) }
        sourceName?.let { put("source", it) }
        imageUrl?.let { put("image_url", it) }
        if (summary.isNotEmpty()) put("summary", summary)
    }.toString()
}

class SourceResult(
    val candidates: List<Candidate>,
    val notes: String = "", // extra material for the prompt (web-search notes, forecast advice, ...)
    val usage: Usage = Usage(),
)

/** Tunables of the engine; most come from the user's profile. */
data class EngineConfig(
    val model: String = UserProfile.DEFAULT_MODEL,
    val searchModel: String = UserProfile.DEFAULT_MODEL,
    val profileModel: String = UserProfile.DEFAULT_PROFILE_MODEL,
    val searchEngine: String = "exa",
    val searchMaxResults: Int = 8,
    val maxEnrichments: Int = 6,
    val enrichMaxResults: Int = 5,
    val maxConcurrency: Int = 4,
    val maxCandidates: Int = 50,
    val profileMinNewFeedback: Int = 10,
    val profileRefreshHour: Int = 2,
) {
    companion object {
        fun from(p: UserProfile) = EngineConfig(
            model = p.model.ifBlank { UserProfile.DEFAULT_MODEL },
            searchModel = p.searchModel.ifBlank { UserProfile.DEFAULT_MODEL },
            profileModel = p.profileModel.ifBlank { UserProfile.DEFAULT_PROFILE_MODEL },
            searchEngine = p.searchEngine.ifBlank { "exa" },
            maxEnrichments = p.maxEnrichments,
        )
    }
}

class FetchContext(
    val http: Http,
    val llm: OpenRouter,
    val config: EngineConfig,
    val profile: UserProfile,
    val since: Instant, // fetch things newer than this
    val today: LocalDate, // the user's local date
    val weather: WeatherInfo? = null,
    val avoidTitles: List<String> = emptyList(),
    val tasteExcerpt: String = "",
)

suspend fun fetchForInterest(interest: Interest, ctx: FetchContext): SourceResult = when (interest.sourceType) {
    "rss" -> fetchRss(interest, ctx)
    "arxiv" -> fetchArxiv(interest, ctx)
    "pubmed" -> fetchPubmed(interest, ctx)
    "weather_alerts" -> fetchWeatherAlerts(ctx)
    "web_search" -> fetchWebSearch(interest, ctx)
    "knowledge" -> SourceResult(emptyList())
    else -> throw SourceException("unknown source type ${interest.sourceType}")
}

/** "Saturday, 27 December 2026" */
fun longDate(d: LocalDate): String =
    d.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, dd MMMM yyyy", java.util.Locale.ENGLISH))

fun whereText(p: UserProfile): String =
    p.locationName ?: if (p.lat != null && p.lon != null) "%.3f,%.3f".format(java.util.Locale.US, p.lat, p.lon) else "unknown"
