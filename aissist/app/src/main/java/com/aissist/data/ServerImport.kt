package com.aissist.data

import com.aissist.engine.AppJson
import com.aissist.engine.Http
import com.aissist.engine.HttpStatusException
import com.aissist.engine.makeDedupeKey
import com.aissist.engine.urlWithParams
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * One-time import from an aissist server (the earlier, server-based version): profile, interests,
 * standing requests, taste profile, past digests and every item with its feedback.
 * Uses the same URL and token the old app used (or its aissist://setup QR code).
 */
class ServerImport(private val http: Http, private val store: RoomStore) {

    data class Summary(val interests: Int, val requests: Int, val items: Int, val days: Int)

    @Serializable
    private data class UserDto(
        val name: String = "",
        val timezone: String = "UTC",
        @SerialName("location_name") val locationName: String? = null,
        val lat: Double? = null,
        val lon: Double? = null,
        val language: String = "English",
        @SerialName("daily_run_time") val dailyRunTime: String = "06:30",
        val about: String = "",
    )

    @Serializable
    private data class InterestDto(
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
    private data class InstructionDto(
        val id: Int? = null,
        val text: String,
        @SerialName("interest_id") val interestId: Int? = null,
        @SerialName("source_item_id") val sourceItemId: String? = null,
        val enabled: Boolean = true,
        @SerialName("created_at") val createdAt: String = "",
    )

    @Serializable
    private data class TasteDto(val text: String = "", @SerialName("updated_at") val updatedAt: String? = null)

    @Serializable
    private data class DigestDto(
        val date: String,
        val headline: String? = null,
        val weather: WeatherToday? = null,
        @SerialName("n_items") val nItems: Int = 0,
        val status: String = "done",
    )

    @Serializable
    private data class FeedbackDto(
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
    private data class ItemDto(
        val id: String,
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
        val links: List<ItemLink> = emptyList(),
        val relevance: Double = 0.5,
        val urgency: String = "fyi",
        val rank: Int = 0,
        @SerialName("created_at") val createdAt: String = "",
        val feedback: FeedbackDto = FeedbackDto(),
    )

    @Serializable
    private data class ItemsPage(val items: List<ItemDto> = emptyList(), @SerialName("next_since") val nextSince: String? = null)

    private suspend fun <T> fetch(base: String, token: String, path: String, params: Map<String, Any?>, ser: KSerializer<T>): T {
        val r = http.get(urlWithParams("$base/api/v1$path", params), mapOf("Authorization" to "Bearer $token"), timeoutMs = 60_000)
        if (r.code == 401) throw IllegalStateException("The server did not accept the token")
        if (!r.ok) throw HttpStatusException(r.code, "The server answered ${r.code} for $path")
        return AppJson.decodeFromString(ser, r.body)
    }

    suspend fun import(rawUrl: String, token: String): Summary {
        val base = normalizeBaseUrl(rawUrl)
        val tok = token.trim()
        require(base.isNotEmpty() && tok.isNotEmpty()) { "Enter the server address and token" }
        val now = System.currentTimeMillis()

        val me = fetch(base, tok, "/me", emptyMap(), UserDto.serializer())
        val interests = fetch(base, tok, "/interests", emptyMap(), ListSerializer(InterestDto.serializer()))
        val requests = runCatching { fetch(base, tok, "/instructions", emptyMap(), ListSerializer(InstructionDto.serializer())) }.getOrDefault(emptyList())
        val taste = runCatching { fetch(base, tok, "/taste-profile", emptyMap(), TasteDto.serializer()) }.getOrNull()
        val digests = fetch(base, tok, "/digests", mapOf("limit" to 365), ListSerializer(DigestDto.serializer()))
        val items = mutableListOf<ItemDto>()
        var since: String? = null
        while (true) {
            val page = fetch(base, tok, "/items", mapOf("since" to since, "limit" to 500), ItemsPage.serializer())
            items += page.items
            if (page.items.size < 500 || page.nextSince == null || page.nextSince == since) break
            since = page.nextSince
        }

        val p = store.profile()
        val zone = runCatching { ZoneId.of(me.timezone) }.getOrDefault(ZoneId.systemDefault())
        store.saveProfile(
            p.copy(
                name = me.name.ifBlank { p.name }, about = me.about, timezone = zone.id, locationName = me.locationName,
                lat = me.lat, lon = me.lon, language = me.language, dailyRunTime = me.dailyRunTime, updatedAt = now,
            ),
        )

        // Ids are derived from the server's, so importing again updates instead of duplicating.
        // An interest that already exists here (same id or title) is kept as it is.
        val local = store.interests()
        val ids = interests.associate { i ->
            val mine = local.firstOrNull { it.id == "srv-int-${i.id}" } ?: local.firstOrNull { it.title.equals(i.title, ignoreCase = true) }
            i.id to (mine?.id ?: "srv-int-${i.id}")
        }
        val existing = local.map { it.id }.toSet()
        for (i in interests) {
            if (ids.getValue(i.id) in existing) continue
            store.saveInterest(
                Interest(
                    id = ids.getValue(i.id), title = i.title, description = i.description, sourceType = i.sourceType,
                    sourceConfig = i.sourceConfig, maxItems = i.maxItems, enabled = i.enabled, position = i.position,
                    createdAt = now, updatedAt = now,
                ),
            )
        }
        for (r in requests) {
            val t = parseTime(r.createdAt) ?: now
            store.saveInstruction(Instruction(r.id?.let { "srv-req-$it" } ?: newId(), r.text, r.interestId?.let { ids[it] }, r.sourceItemId, r.enabled, t, now))
        }
        if (taste != null && taste.text.isNotBlank()) {
            store.saveTasteProfile(TasteProfileVersion("srv-taste", taste.text, "imported", 0, parseTime(taste.updatedAt) ?: now))
        }

        val firstCreated = items.groupBy { it.digestDate }.mapValues { (_, v) -> v.mapNotNull { parseTime(it.createdAt) }.minOrNull() }
        for (d in digests) {
            val started = firstCreated[d.date] ?: LocalDate.parse(d.date).atTime(6, 0).atZone(zone).toInstant().toEpochMilli()
            store.saveRun(
                RunEntity(
                    id = "srv-${d.date}", digestDate = d.date, trigger = "scheduled",
                    status = if (d.status == "running") "done" else d.status, startedAt = started, finishedAt = started,
                    headline = d.headline, weather = d.weather, nItems = d.nItems, model = "imported", updatedAt = now,
                ),
            )
        }
        store.saveItems(items.map { it.toEntity(ids, now) })
        return Summary(interests.size, requests.size, items.size, digests.size)
    }

    private fun ItemDto.toEntity(ids: Map<Int, String>, now: Long): ItemEntity {
        val created = parseTime(createdAt) ?: now
        val interest = interestId?.let { ids[it] }
        val fb = feedback
        return ItemEntity(
            id = id, runId = "srv-$digestDate", digestDate = digestDate, interestId = interest, interestTitle = interestTitle,
            title = title, summary = summary, whyRelevant = whyRelevant, category = category, url = url, sourceName = sourceName,
            imageUrl = imageUrl, eventStart = eventStart, eventEnd = eventEnd, location = location, detailsTitle = detailsTitle,
            details = details, links = links, relevance = relevance, urgency = urgency, rank = rank,
            dedupeKey = makeDedupeKey(url, if (url == null) "$interest:$title" else title),
            createdAt = created, rating = fb.rating, comment = fb.comment, reasonChips = fb.reasonChips,
            stateAt = if (fb.rating != 0 || fb.comment != null) created else null,
            seenAt = if (fb.seen || fb.opened) created else null, openedAt = if (fb.opened) created else null,
            openCount = if (fb.opened) 1 else 0, linkClickedAt = if (fb.linkClicked) created else null,
            dismissedAt = if (fb.dismissed) created else null, dwellMs = fb.dwellMs, updatedAt = now,
        )
    }

    data class Link(val url: String, val token: String)

    companion object {
        /** Parses `aissist://setup?url=...&token=...` (the QR code printed by `aissist user create`). */
        fun parseSetupLink(link: String): Link? {
            val uri = runCatching { java.net.URI(link.trim()) }.getOrNull() ?: return null
            if (!uri.scheme.equals("aissist", ignoreCase = true) || !uri.host.equals("setup", ignoreCase = true)) return null
            val params = (uri.rawQuery ?: return null).split("&").mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) null else part.substring(0, i) to java.net.URLDecoder.decode(part.substring(i + 1), "UTF-8")
            }.toMap()
            val url = params["url"]?.takeIf { it.isNotBlank() } ?: return null
            val token = params["token"]?.takeIf { it.isNotBlank() } ?: return null
            return Link(normalizeBaseUrl(url), token)
        }

        fun normalizeBaseUrl(raw: String): String {
            var s = raw.trim().trimEnd('/')
            if (s.isEmpty()) return ""
            if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
            return s.removeSuffix("/api/v1")
        }

        fun parseTime(s: String?): Long? {
            if (s.isNullOrBlank()) return null
            return runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
        }
    }
}
