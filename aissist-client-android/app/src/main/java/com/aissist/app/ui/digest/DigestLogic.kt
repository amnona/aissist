package com.aissist.app.ui.digest

import com.aissist.app.data.api.InterestDto
import com.aissist.app.data.db.ItemEntity

/** Filter key for items whose interest no longer exists. */
const val NO_INTEREST = -1

/** One row of the filter sheet: an interest and how many of the day's items came from it. */
data class InterestFilter(
    val key: Int,
    val title: String,
    val sourceType: String?,
    val category: String,
    val count: Int,
)

/**
 * A random order that is stable for the day: each item's place depends only on its own id and
 * the seed, so rating, hiding or syncing items never reshuffles the rest of the list.
 */
fun stableShuffle(items: List<ItemEntity>, seed: String): List<ItemEntity> =
    items.sortedWith(compareBy<ItemEntity> { fnv1a("$seed|${it.id}") }.thenBy { it.id })

/** 64-bit FNV-1a: small, deterministic, and mixes well enough for ordering. */
internal fun fnv1a(s: String): Long {
    var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
    for (c in s) {
        h = h xor c.code.toLong()
        h *= 0x100000001b3L
    }
    return h
}

fun ItemEntity.filterKey(): Int = interestId ?: NO_INTEREST

fun filterItems(items: List<ItemEntity>, key: Int?): List<ItemEntity> =
    if (key == null) items else items.filter { it.filterKey() == key }

private val SOURCE_CATEGORY = mapOf(
    "web_search" to "event", "rss" to "news", "arxiv" to "science", "pubmed" to "science",
    "weather_alerts" to "weather", "knowledge" to "garden",
)

/**
 * Every interest (in the user's order), plus groups that only exist in the items (an interest
 * deleted since, or the interest list not loaded yet because the phone is offline). Interests
 * with items today come first.
 */
fun interestFilters(items: List<ItemEntity>, interests: List<InterestDto>): List<InterestFilter> {
    val byKey = items.groupBy { it.filterKey() }
    fun dominant(list: List<ItemEntity>?): String? =
        list?.groupingBy { it.category }?.eachCount()?.maxByOrNull { it.value }?.key

    val known = interests.filter { it.enabled || byKey.containsKey(it.id) }.map { i ->
        InterestFilter(
            key = i.id, title = i.title, sourceType = i.sourceType,
            category = dominant(byKey[i.id]) ?: SOURCE_CATEGORY[i.sourceType] ?: "other",
            count = byKey[i.id]?.size ?: 0,
        )
    }
    val knownKeys = known.map { it.key }.toSet()
    val extra = byKey.filterKeys { it !in knownKeys }.map { (key, list) ->
        InterestFilter(
            key = key,
            title = if (key == NO_INTEREST) "Other" else list.firstNotNullOfOrNull { it.interestTitle } ?: "Other",
            sourceType = null, category = dominant(list) ?: "other", count = list.size,
        )
    }.sortedBy { it.title }
    val all = known + extra
    return all.filter { it.count > 0 } + all.filter { it.count == 0 }
}

private val YOUTUBE_ID = Regex("^[A-Za-z0-9_-]{11}$")

/** The video id of a YouTube link (watch, youtu.be, shorts, live, embed), or null. */
fun youTubeId(url: String): String? {
    val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return null
    val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
    val path = uri.path.orEmpty().trim('/').split('/')
    val id = when (host) {
        "youtu.be" -> path.firstOrNull()
        "youtube.com", "music.youtube.com", "youtube-nocookie.com" -> when (path.firstOrNull()) {
            "watch" -> uri.rawQuery.orEmpty().split('&')
                .firstOrNull { it.startsWith("v=") }?.removePrefix("v=")
            "shorts", "live", "embed", "v" -> path.getOrNull(1)
            else -> null
        }
        else -> null
    }
    return id?.takeIf { YOUTUBE_ID.matches(it) }
}

fun youTubeThumbnail(id: String) = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
