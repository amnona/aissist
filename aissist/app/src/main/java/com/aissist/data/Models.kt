package com.aissist.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.util.UUID

/*
 * Everything aissist knows lives in these rows on the phone. Each synced row is also a
 * @Serializable record: cloud sync encrypts its JSON before it leaves the device.
 * Ids are random UUIDs so two devices never pick the same one. Times are epoch milliseconds.
 */

fun newId(): String = UUID.randomUUID().toString().replace("-", "")

val SOURCE_TYPES = listOf("web_search", "rss", "arxiv", "pubmed", "weather_alerts", "knowledge")
val CATEGORIES = listOf("music", "science", "event", "weather", "garden", "news", "other")
val URGENCIES = listOf("today", "soon", "fyi")
val LINK_KINDS = listOf("video", "audio", "article", "tickets", "other")

/** The single user of this app: who they are, where, and which models do the work. */
@Serializable
@Entity(tableName = "profile")
data class UserProfile(
    @PrimaryKey val id: String = ME,
    val name: String = "",
    val about: String = "",
    val timezone: String = java.util.TimeZone.getDefault().id,
    val locationName: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val language: String = "English",
    val dailyRunTime: String = "06:30",
    /** Curation (one call per interest a day) and the final ordering/headline pass. */
    val model: String = DEFAULT_MODEL,
    /** Drives OpenRouter's web search tool. */
    val searchModel: String = DEFAULT_MODEL,
    /** Rewrites the taste profile (runs rarely). */
    val profileModel: String = DEFAULT_PROFILE_MODEL,
    val searchEngine: String = "exa",
    /** Items per run that may get an extra web search for a standing request (~1-2 cents each). */
    val maxEnrichments: Int = 6,
    val updatedAt: Long = 0,
) {
    companion object {
        const val ME = "me"
        const val DEFAULT_MODEL = "anthropic/claude-haiku-5.5"
        const val DEFAULT_PROFILE_MODEL = "anthropic/claude-sonnet-5.6"
    }
}

data class ProfilePatch(
    val name: String? = null,
    val about: String? = null,
    val timezone: String? = null,
    val locationName: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val language: String? = null,
    val dailyRunTime: String? = null,
    val model: String? = null,
    val searchModel: String? = null,
    val profileModel: String? = null,
)

@Serializable
@Entity(tableName = "interests")
data class Interest(
    @PrimaryKey val id: String,
    val title: String,
    val description: String = "",
    val sourceType: String = "web_search",
    val sourceConfig: JsonObject = JsonObject(emptyMap()),
    val maxItems: Int = 3,
    val enabled: Boolean = true,
    val position: Int = 0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
)

data class InterestInput(
    val title: String,
    val description: String,
    val sourceType: String,
    val sourceConfig: JsonObject,
    val maxItems: Int,
    val enabled: Boolean,
)

data class InterestPatch(
    val title: String? = null,
    val description: String? = null,
    val sourceType: String? = null,
    val sourceConfig: JsonObject? = null,
    val maxItems: Int? = null,
    val enabled: Boolean? = null,
    val position: Int? = null,
)

@Serializable
data class ItemLink(
    val label: String,
    val url: String,
    val kind: String = "other",
)

/** One item of a digest, with the user's feedback on it. */
@Serializable
@Entity(tableName = "items", indices = [Index("digestDate"), Index("interestId"), Index("dedupeKey"), Index("runId")])
data class ItemEntity(
    @PrimaryKey val id: String,
    val runId: String,
    val digestDate: String,
    val interestId: String? = null,
    val interestTitle: String? = null,
    val title: String,
    val summary: String = "",
    val whyRelevant: String = "",
    val category: String = "other",
    val url: String? = null,
    val sourceName: String? = null,
    val imageUrl: String? = null,
    val eventStart: String? = null,
    val eventEnd: String? = null,
    val location: String? = null,
    /** Extras a standing request asked for, e.g. "Abstract" and its text, or a video link. */
    val detailsTitle: String? = null,
    val details: String? = null,
    val links: List<ItemLink> = emptyList(),
    val relevance: Double = 0.5,
    val urgency: String = "fyi",
    val rank: Int = 0,
    val dedupeKey: String = "",
    val createdAt: Long = 0,
    // Feedback. rating/comment/chips change together; stateAt says when (newest wins in sync).
    val rating: Int = 0,
    val comment: String? = null,
    val reasonChips: List<String> = emptyList(),
    val stateAt: Long? = null,
    val seenAt: Long? = null,
    val openedAt: Long? = null,
    val openCount: Int = 0,
    val linkClickedAt: Long? = null,
    val dismissedAt: Long? = null,
    /** When the user asked to put this event in their calendar (a strong "yes", kept even if they later delete the event). */
    val calendarAt: Long? = null,
    val dwellMs: Long = 0,
    val updatedAt: Long = 0,
)

val ItemEntity.seen: Boolean get() = seenAt != null
val ItemEntity.opened: Boolean get() = openedAt != null
val ItemEntity.linkClicked: Boolean get() = linkClickedAt != null
val ItemEntity.dismissed: Boolean get() = dismissedAt != null
fun ItemEntity.chips(): List<String> = reasonChips
fun ItemEntity.links(): List<ItemLink> = links
fun ItemEntity.hasFeedback(): Boolean =
    rating != 0 || comment != null || seenAt != null || openedAt != null || dismissedAt != null || calendarAt != null

/** Today's weather as shown in the app (from Open-Meteo). */
@Serializable
data class WeatherToday(
    val date: String? = null,
    val code: Int = 0,
    val description: String = "",
    val icon: String = "cloudy",
    val tmax: Double? = null,
    val tmin: Double? = null,
    @SerialName("precip_prob") val precipProb: Double? = null,
    val location: String? = null,
    val flags: List<String> = emptyList(),
)

/** How one interest did in one run. */
@Serializable
data class InterestResult(
    val interestId: String,
    val title: String,
    val sourceType: String? = null,
    /** pending (not finished yet) | ok (items kept) | empty (worked, nothing kept) | failed */
    val status: String = PENDING,
    /** Items this interest added to the digest. */
    val nItems: Int = 0,
    /** New candidates it fetched (before the model picked). */
    val nCandidates: Int = 0,
    /** Why it failed, or why nothing was kept. */
    val message: String? = null,
) {
    companion object {
        const val PENDING = "pending"
        const val OK = "ok"
        const val EMPTY = "empty"
        const val FAILED = "failed"
    }
}

/**
 * One refresh: a run of every interest. Today shows the newest finished one; older ones are in the
 * archive. [results] fills in interest by interest while the run is going.
 */
@Serializable
@Entity(tableName = "runs", indices = [Index("digestDate")])
data class RunEntity(
    @PrimaryKey val id: String,
    val digestDate: String,
    val trigger: String = "scheduled", // scheduled | manual | import
    val status: String = "running", // running | done | failed
    val startedAt: Long = 0,
    val finishedAt: Long? = null,
    val error: String? = null,
    val headline: String? = null,
    val weather: WeatherToday? = null,
    val model: String? = null,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val costUsd: Double = 0.0,
    val nItems: Int = 0,
    @ColumnInfo(defaultValue = "[]") val results: List<InterestResult> = emptyList(),
    val updatedAt: Long = 0,
)

/** One refresh as the Today and Archive screens show it. */
data class Digest(
    val runId: String,
    val date: String,
    val trigger: String,
    /** running | done | failed (a run stuck in "running" for hours counts as failed). */
    val status: String,
    val startedAt: Long,
    val finishedAt: Long? = null,
    val headline: String? = null,
    val weather: WeatherToday? = null,
    val nItems: Int = 0,
    val costUsd: Double = 0.0,
    /** Why the run failed, or which interests did, if any. */
    val error: String? = null,
    val results: List<InterestResult> = emptyList(),
) {
    val isRunning: Boolean get() = status == "running"
}

/** A standing request, e.g. "for seminars, include the abstract". interestId null = every interest. */
@Serializable
@Entity(tableName = "instructions")
data class Instruction(
    @PrimaryKey val id: String,
    val text: String,
    val interestId: String? = null,
    val sourceItemId: String? = null,
    val enabled: Boolean = true,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
)

/** A standing request with its interest's title, for the Requests screen. */
data class RequestRow(
    val id: String,
    val text: String,
    val interestId: String?,
    val interestTitle: String?,
    val sourceItemId: String?,
    val enabled: Boolean,
    val createdAt: Long,
)

data class RequestInput(val text: String, val interestId: String? = null, val sourceItemId: String? = null)

/** Every version of the taste profile is kept; the newest one is used. */
@Serializable
@Entity(tableName = "taste_profiles", indices = [Index("createdAt")])
data class TasteProfileVersion(
    @PrimaryKey val id: String,
    val text: String,
    val model: String? = null,
    val feedbackCount: Int = 0,
    val createdAt: Long = 0,
)

data class TasteProfileInfo(
    val text: String = "",
    val updatedAt: Long? = null,
    val newFeedback: Int = 0,
    val versions: Int = 0,
)

data class Place(
    val name: String,
    val country: String? = null,
    val admin1: String? = null,
    val lat: Double,
    val lon: Double,
    val timezone: String? = null,
) {
    val label: String get() = listOfNotNull(name, admin1?.takeIf { it != name }, country).joinToString(", ")
}

data class PreviewCandidate(val id: String, val title: String, val url: String?, val published: String?, val sourceName: String?)

/** What an interest would produce today, without saving anything. */
data class PreviewResult(
    val candidates: List<PreviewCandidate> = emptyList(),
    val items: List<ItemEntity> = emptyList(),
    val note: String? = null,
)

/**
 * An item this phone put into a calendar, and the event's id in Android's calendar store. Event ids
 * only mean something on this phone, so these rows are never synced.
 */
@Entity(tableName = "calendar_links")
data class CalendarLink(
    @PrimaryKey val itemId: String,
    val eventId: Long,
    val calendarId: Long,
    val startMs: Long,
    val addedAt: Long,
)

/** A row change waiting to be uploaded by cloud sync ("type/id"). */
@Entity(tableName = "pending_sync")
data class PendingSync(
    @PrimaryKey val key: String,
    val at: Long,
)
