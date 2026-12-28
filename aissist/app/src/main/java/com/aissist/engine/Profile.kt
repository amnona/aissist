package com.aissist.engine

import android.util.Log
import com.aissist.data.Interest
import com.aissist.data.ItemEntity
import com.aissist.data.TasteProfileVersion
import com.aissist.data.newId
import com.aissist.engine.sources.EngineConfig
import java.time.Instant

/* Condenses all feedback into a compact taste profile: the long-term memory. */

private const val TAG = "aissist-profile"
const val MAX_FEEDBACK_LINES = 300

const val PROFILE_SYSTEM = """You maintain the taste profile of one person for "aissist", a daily personal heads-up service (events, live music, papers, news, weather, garden...). The profile is given to the curator every day, so it must be compact, specific and actionable.

Write the updated profile in {language}, at most ~450 words, as markdown with these sections:
## Overall
## One section per interest (use the interest title): concrete likes, dislikes, patterns (artists, venues, genres, topics, methods, authors, sources)
## Logistics & timing (distances, days, times, prices, formats that work or don't)
## Avoid
Only state what the evidence supports. Keep points from the current profile that are still valid, update ones contradicted by newer feedback, and drop stale guesses. Written comments outweigh thumbs; thumbs outweigh passive signals ("seen, not opened" is a weak negative; "opened link" or long reading time is a weak positive). "added to calendar" means they plan to go: as strong as a 👍."""

fun profileLine(item: ItemEntity, interestTitle: String?): String {
    val mark = when (item.rating) { 1 -> "👍"; -1 -> "👎"; else -> "·" }
    val bits = mutableListOf("[${item.digestDate}] $mark (${interestTitle ?: "other"}) ${item.title}")
    item.comment?.let { bits += "— “${it.trim()}”" }
    if (item.reasonChips.isNotEmpty()) bits += "[${item.reasonChips.joinToString(", ")}]"
    val passive = mutableListOf<String>()
    when {
        item.linkClickedAt != null -> passive += "opened link"
        item.openedAt != null -> passive += "read details"
        item.seenAt != null && item.rating == 0 -> passive += "seen, not opened"
    }
    if (item.dismissedAt != null) passive += "dismissed"
    if (item.calendarAt != null) passive += "added to calendar"
    if (item.dwellMs >= 15_000) passive += "read ${item.dwellMs / 1000}s"
    if (passive.isNotEmpty()) bits += "(${passive.joinToString(", ")})"
    return bits.joinToString(" ")
}

suspend fun buildProfilePrompt(store: EngineStore, now: Instant): Triple<String, String, Int> {
    val p = store.profile()
    val current = store.tasteProfile()?.text.orEmpty()
    val interests: List<Interest> = store.interests()
    val titles = interests.associate { it.id to it.title }
    val rows = store.itemsWithFeedback(MAX_FEEDBACK_LINES)
    val stats = interests.map { it.title to passiveStats(store, it.id, now).line() }
    val lines = listOf("# Current profile", current.trim().ifEmpty { "(empty: first version)" }, "") +
        listOf("# About the user (their own words)", p.about.trim().ifEmpty { "(nothing)" }, "") +
        listOf("# Interests") + interests.map { "- ${it.title} (${it.sourceType}): ${it.description}" } + "" +
        listOf("# Reading behaviour per interest") + stats.map { (t, l) -> "- $t: $l" } + "" +
        listOf("# Feedback, most recent first (${rows.size} items)") + rows.map { profileLine(it, titles[it.interestId]) }
    return Triple(PROFILE_SYSTEM.replace("{language}", p.language), lines.joinToString("\n"), rows.size)
}

suspend fun newFeedbackCount(store: EngineStore): Int = store.feedbackCountSince(store.tasteProfile()?.createdAt ?: 0)

/** Rewrites the taste profile when enough new feedback arrived (or when forced). Returns the new text. */
suspend fun refreshProfile(store: EngineStore, llm: OpenRouter, force: Boolean = false, now: Instant = Instant.now()): String? {
    val config = EngineConfig.from(store.profile())
    val nNew = newFeedbackCount(store)
    if (!force && nNew < config.profileMinNewFeedback) {
        Log.i(TAG, "only $nNew new feedback events; profile unchanged")
        return null
    }
    val (system, prompt, n) = buildProfilePrompt(store, now)
    if (n == 0 && !force) return null
    val (text, usage) = llm.chatText(system, prompt, model = config.profileModel, maxTokens = 2500)
    if (text.isBlank()) return null
    store.saveTasteProfile(TasteProfileVersion(newId(), text, config.profileModel, n, Instant.now().toEpochMilli()))
    Log.i(TAG, "taste profile refreshed from $n feedback items ($${usage.costUsd})")
    return text
}
