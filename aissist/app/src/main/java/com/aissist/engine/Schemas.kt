package com.aissist.engine

import com.aissist.data.CATEGORIES
import com.aissist.data.LINK_KINDS
import com.aissist.data.URGENCIES
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/* What the models return (strict JSON), and the JSON Schemas that ask for exactly that. */

@Serializable
data class CuratedItem(
    @SerialName("candidate_id") val candidateId: String? = null,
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
    val relevance: Double = 0.0,
    val urgency: String = "fyi",
    @SerialName("details_title") val detailsTitle: String? = null,
    val details: String? = null,
    @SerialName("enrich_query") val enrichQuery: String? = null,
)

@Serializable
data class CuratedList(val items: List<CuratedItem>)

@Serializable
data class LinkOut(val label: String = "", val url: String, val kind: String = "other")

@Serializable
data class Enrichment(
    @SerialName("details_title") val detailsTitle: String? = null,
    val details: String? = null,
    val links: List<LinkOut> = emptyList(),
)

@Serializable
data class DigestOrder(val headline: String, val order: List<String>)

object Schemas {
    private val curatedItem = Schema.obj(
        "candidate_id" to Schema.strOrNull("id of the candidate this item is based on (e.g. 'c3'), or null if no candidate"),
        "title" to Schema.str("short, specific, catchy title"),
        "summary" to Schema.str("2-3 sentences: what it is, when, where, key facts"),
        "why_relevant" to Schema.str("one line explaining why this matches the user's taste"),
        "category" to Schema.enumOf(CATEGORIES),
        "url" to Schema.strOrNull("the candidate's URL, copied exactly; null if none"),
        "source_name" to Schema.strOrNull("publisher / venue / feed name"),
        "image_url" to Schema.strOrNull("the candidate's image URL if given, else null"),
        "event_start" to Schema.strOrNull(
            "if it is an event: ISO 8601 start time with offset, or just the date (YYYY-MM-DD) when the time is unknown; else null",
        ),
        "event_end" to Schema.strOrNull("ISO 8601 end time with offset (or end date YYYY-MM-DD), else null"),
        "location" to Schema.strOrNull("venue / place, else null"),
        "relevance" to Schema.num("0.0-1.0 how strongly this matches the user"),
        "urgency" to Schema.enumOf(URGENCIES, "today = happens or matters today; soon = within a week; fyi = no deadline"),
        "details_title" to Schema.strOrNull("heading for details, e.g. 'Abstract'; null unless a standing request asks for extra text"),
        "details" to Schema.strOrNull("extra text a standing request asks for (e.g. the abstract), taken from the material; else null"),
        "enrich_query" to Schema.strOrNull(
            "if a standing request fits this item but needs something not in the material (e.g. a video of the artist), " +
                "a short web search query that would find it; else null",
        ),
    )

    val curatedList = Schema.obj("items" to Schema.arr(curatedItem))

    private val itemLink = Schema.obj(
        "label" to Schema.str("short label, e.g. 'Live at Zappa 2025 (YouTube)'"),
        "url" to Schema.str("the exact URL from the search results"),
        "kind" to Schema.enumOf(LINK_KINDS, "video | audio | article | tickets | other"),
    )

    val enrichment = Schema.obj(
        "details_title" to Schema.strOrNull("heading for details, e.g. 'Abstract', or null"),
        "details" to Schema.strOrNull("the requested text, from the search results only; else null"),
        "links" to Schema.arr(itemLink, "requested links found in the search results (at most 3)"),
    )

    val digestOrder = Schema.obj(
        "headline" to Schema.str("one short line (max ~110 chars) teasing today's most notable items"),
        "order" to Schema.arr(Schema.str(), "all item keys, most important first"),
    )
}
