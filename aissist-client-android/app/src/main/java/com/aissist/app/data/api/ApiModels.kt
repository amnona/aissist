package com.aissist.app.data.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Shared JSON config: tolerant of new server fields; omits nulls and defaults when sending. */
val AppJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
}

@Serializable
data class UserDto(
    val id: Int,
    val name: String,
    val timezone: String = "UTC",
    @SerialName("location_name") val locationName: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val language: String = "English",
    @SerialName("daily_run_time") val dailyRunTime: String = "06:30",
    val about: String = "",
)

@Serializable
data class UserPatchDto(
    val timezone: String? = null,
    @SerialName("location_name") val locationName: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val language: String? = null,
    @SerialName("daily_run_time") val dailyRunTime: String? = null,
    val about: String? = null,
)

@Serializable
data class GeocodeDto(
    val name: String,
    val country: String? = null,
    val admin1: String? = null,
    val lat: Double,
    val lon: Double,
    val timezone: String? = null,
) {
    val label: String get() = listOfNotNull(name, admin1?.takeIf { it != name }, country).joinToString(", ")
}

@Serializable
data class InterestDto(
    val id: Int,
    val title: String,
    val description: String = "",
    @SerialName("source_type") val sourceType: String = "web_search",
    @SerialName("source_config") val sourceConfig: JsonObject = JsonObject(emptyMap()),
    @SerialName("max_items") val maxItems: Int = 3,
    val enabled: Boolean = true,
    val position: Int = 0,
)

@Serializable
data class InterestInDto(
    val title: String,
    val description: String,
    @SerialName("source_type") val sourceType: String,
    @SerialName("source_config") val sourceConfig: JsonObject,
    @SerialName("max_items") val maxItems: Int,
    val enabled: Boolean,
)

@Serializable
data class InterestPatchDto(
    val title: String? = null,
    val description: String? = null,
    @SerialName("source_type") val sourceType: String? = null,
    @SerialName("source_config") val sourceConfig: JsonObject? = null,
    @SerialName("max_items") val maxItems: Int? = null,
    val enabled: Boolean? = null,
    val position: Int? = null,
)

@Serializable
data class FeedbackStateDto(
    val rating: Int = 0,
    val comment: String? = null,
    @SerialName("reason_chips") val reasonChips: List<String> = emptyList(),
    val seen: Boolean = false,
    val opened: Boolean = false,
    @SerialName("link_clicked") val linkClicked: Boolean = false,
    val dismissed: Boolean = false,
    @SerialName("dwell_ms") val dwellMs: Long = 0,
)

@Serializable
data class ItemLinkDto(
    val label: String,
    val url: String,
    val kind: String = "other",
)

@Serializable
data class ItemDto(
    val id: String,
    @SerialName("run_id") val runId: Int = 0,
    @SerialName("digest_date") val digestDate: String,
    @SerialName("interest_id") val interestId: Int? = null,
    @SerialName("interest_title") val interestTitle: String? = null,
    val title: String,
    val summary: String = "",
    @SerialName("why_relevant") val whyRelevant: String = "",
    val category: String = "other",
    val url: String? = null,
    @SerialName("source_name") val sourceName: String? = null,
    @SerialName("image_url") val imageUrl: String? = null,
    @SerialName("event_start") val eventStart: String? = null,
    @SerialName("event_end") val eventEnd: String? = null,
    val location: String? = null,
    @SerialName("details_title") val detailsTitle: String? = null,
    val details: String? = null,
    val links: List<ItemLinkDto> = emptyList(),
    val relevance: Double = 0.5,
    val urgency: String = "fyi",
    val rank: Int = 0,
    @SerialName("created_at") val createdAt: String = "",
    val feedback: FeedbackStateDto = FeedbackStateDto(),
)

@Serializable
data class WeatherDto(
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

@Serializable
data class DigestSummaryDto(
    val date: String,
    val headline: String? = null,
    val weather: WeatherDto? = null,
    @SerialName("n_items") val nItems: Int = 0,
    val status: String = "none",
)

@Serializable
data class ItemsPageDto(
    val items: List<ItemDto> = emptyList(),
    @SerialName("next_since") val nextSince: String? = null,
)

@Serializable
data class FeedbackEventDto(
    val id: String,
    val type: String,
    val at: String,
    @SerialName("dwell_ms") val dwellMs: Long? = null,
)

@Serializable
data class FeedbackInDto(
    @SerialName("item_id") val itemId: String,
    val rating: Int? = null,
    val comment: String? = null,
    @SerialName("reason_chips") val reasonChips: List<String>? = null,
    @SerialName("state_at") val stateAt: String? = null,
    val events: List<FeedbackEventDto> = emptyList(),
)

@Serializable
data class FeedbackBatchDto(val items: List<FeedbackInDto>)

@Serializable
data class FeedbackResultDto(
    val accepted: Int = 0,
    @SerialName("unknown_item_ids") val unknownItemIds: List<String> = emptyList(),
)

@Serializable
data class RunDto(
    val id: Int,
    @SerialName("digest_date") val digestDate: String,
    val trigger: String = "",
    val status: String = "",
    @SerialName("started_at") val startedAt: String = "",
    @SerialName("finished_at") val finishedAt: String? = null,
    val error: String? = null,
    val headline: String? = null,
    @SerialName("n_items") val nItems: Int = 0,
    @SerialName("cost_usd") val costUsd: Double = 0.0,
)

@Serializable
data class TasteProfileDto(
    val text: String = "",
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("new_feedback_since_update") val newFeedback: Int = 0,
    val versions: Int = 0,
)

/** A standing request: something aissist should add to items, e.g. "for seminars, include the abstract". */
@Serializable
data class InstructionDto(
    val id: Int,
    val text: String,
    @SerialName("interest_id") val interestId: Int? = null,
    @SerialName("interest_title") val interestTitle: String? = null,
    @SerialName("source_item_id") val sourceItemId: String? = null,
    val enabled: Boolean = true,
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class InstructionInDto(
    val text: String,
    @SerialName("interest_id") val interestId: Int? = null,
    @SerialName("source_item_id") val sourceItemId: String? = null,
)

@Serializable
data class InstructionPatchDto(
    val text: String? = null,
    val enabled: Boolean? = null,
)

@Serializable
data class CandidateDto(
    val id: String,
    val title: String,
    val url: String? = null,
    val published: String? = null,
    @SerialName("source_name") val sourceName: String? = null,
)

@Serializable
data class PreviewDto(
    val candidates: List<CandidateDto> = emptyList(),
    val items: List<JsonObject> = emptyList(),
    val note: String? = null,
)
