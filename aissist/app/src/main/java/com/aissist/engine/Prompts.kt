package com.aissist.engine

import com.aissist.data.Instruction
import com.aissist.data.Interest
import com.aissist.data.ItemEntity
import com.aissist.data.UserProfile
import com.aissist.engine.sources.Candidate
import com.aissist.engine.sources.WeatherInfo
import com.aissist.engine.sources.longDate
import com.aissist.engine.sources.whereText
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/*
 * The bounded per-user context that goes into every curation prompt. It grows in meaning (the
 * taste profile keeps being refined) but not in size: profile + last N rated examples + passive
 * stats + recent titles.
 */

const val MAX_EXAMPLES = 25
const val MAX_IGNORED = 15
const val MAX_RECENT_TITLES = 60
const val MAX_REQUESTS = 20
private const val LIMIT_PROFILE = 4000
private const val LIMIT_EXAMPLES = 4500
private const val LIMIT_IGNORED = 1500
private const val LIMIT_RECENT = 3000
private const val LIMIT_ABOUT = 1500
private val DAY = Duration.ofDays(1)

fun zoneOf(p: UserProfile): ZoneId = runCatching { ZoneId.of(p.timezone) }.getOrDefault(ZoneId.systemDefault())

fun todayContext(p: UserProfile, weather: WeatherInfo?, now: Instant = Instant.now()): String {
    val local = ZonedDateTime.ofInstant(now, zoneOf(p))
    val lines = mutableListOf(
        "Today is ${longDate(local.toLocalDate())}; local time ${local.format(DateTimeFormatter.ofPattern("HH:mm"))} (${p.timezone}).",
        "User location: ${whereText(p)}.",
        "Write everything in ${p.language}.",
    )
    weather?.let { lines += it.summaryText() }
    return lines.joinToString("\n")
}

data class PassiveStats(
    var shown: Int = 0, var seen: Int = 0, var opened: Int = 0, var clicked: Int = 0,
    var liked: Int = 0, var disliked: Int = 0, var dismissed: Int = 0, var calendar: Int = 0,
) {
    fun line(): String =
        if (shown == 0) "No items shown for this interest in the last 30 days."
        else "Last 30 days: $shown shown, $seen seen, $opened opened, $clicked links clicked, " +
            (if (calendar > 0) "$calendar added to calendar, " else "") + "$liked 👍, $disliked 👎, $dismissed dismissed."
}

fun feedbackLine(item: ItemEntity): String {
    val mark = when (item.rating) { 1 -> "👍"; -1 -> "👎"; else -> "•" }
    var s = "$mark ${item.title}"
    item.comment?.let { s += " — “${it.trim()}”" }
    if (item.reasonChips.isNotEmpty()) s += " [${item.reasonChips.joinToString(", ")}]"
    val passive = when {
        item.calendarAt != null -> "added to calendar"
        item.linkClickedAt != null -> "opened link"
        item.openedAt != null -> "read details"
        else -> null
    }
    if (passive != null) s += " ($passive)"
    return s
}

suspend fun passiveStats(store: EngineStore, interestId: String, now: Instant, days: Long = 30): PassiveStats {
    val st = PassiveStats()
    for (it in store.itemsForInterestSince(interestId, now.minus(DAY.multipliedBy(days)).toEpochMilli())) {
        st.shown++
        if (it.seenAt != null) st.seen++
        if (it.openedAt != null) st.opened++
        if (it.linkClickedAt != null) st.clicked++
        if (it.rating > 0) st.liked++
        if (it.rating < 0) st.disliked++
        if (it.dismissedAt != null) st.dismissed++
        if (it.calendarAt != null) st.calendar++
    }
    return st
}

/** Seen but never opened or rated: a weak negative signal. */
suspend fun ignoredTitles(store: EngineStore, interestId: String, now: Instant, days: Long = 30, limit: Int = MAX_IGNORED): List<String> =
    store.itemsForInterestSince(interestId, now.minus(DAY.multipliedBy(days)).toEpochMilli())
        .filter { it.seenAt != null && it.openedAt == null && it.rating == 0 && it.comment == null }
        .take(limit).map { it.title }

suspend fun recentTitles(store: EngineStore, interestId: String, now: Instant, days: Long = 14, limit: Int = MAX_RECENT_TITLES): List<String> =
    store.itemsForInterestSince(interestId, now.minus(DAY.multipliedBy(days)).toEpochMilli()).take(limit).map { it.title }

/** Enabled requests for this interest: the global ones plus those limited to it. */
fun standingRequests(all: List<Instruction>, interestId: String?): List<String> =
    all.filter { it.enabled && (it.interestId == null || it.interestId == interestId) }
        .sortedBy { it.createdAt }.take(MAX_REQUESTS).map { it.text }

suspend fun userContext(store: EngineStore, p: UserProfile, taste: String, interest: Interest, now: Instant): String {
    val parts = mutableListOf<String>()
    if (p.about.isNotBlank()) parts += listOf("# About the user", clipLines(p.about.trim(), LIMIT_ABOUT), "")
    parts += listOf(
        "# Learned taste profile",
        if (taste.isNotBlank()) clipLines(taste.trim(), LIMIT_PROFILE) else "(nothing learned yet: rely on the interest description)",
        "",
    )
    val ex = store.feedbackExamples(interest.id, MAX_EXAMPLES).map(::feedbackLine)
    parts += listOf(
        "# Feedback on earlier items for this interest (most informative first)",
        if (ex.isNotEmpty()) clipLines(ex.joinToString("\n"), LIMIT_EXAMPLES) else "(none yet)",
        "",
    )
    parts += listOf("# Reading behaviour", passiveStats(store, interest.id, now).line(), "")
    val ign = ignoredTitles(store, interest.id, now)
    if (ign.isNotEmpty()) {
        parts += listOf("# Seen but not opened (weak negative signal)", clipLines(ign.joinToString("\n") { "- $it" }, LIMIT_IGNORED), "")
    }
    val rec = recentTitles(store, interest.id, now)
    if (rec.isNotEmpty()) {
        parts += listOf("# Already shown in the last 14 days (never repeat these)", clipLines(rec.joinToString("\n") { "- $it" }, LIMIT_RECENT), "")
    }
    return parts.joinToString("\n").trim()
}

const val CURATOR_SYSTEM = """You are aissist, a personal "heads-up" curator. Every morning you pick the few items from today's material that this specific person would genuinely want to know about, and describe them vividly and accurately.

Rules:
- Use ONLY the candidates and research notes provided. Never invent events, papers, people, dates, venues or URLs.
- Base every item on exactly one candidate: set candidate_id to its id and copy its url exactly. If there are no candidates (interest type "knowledge"), set candidate_id and url to null and draw on general knowledge plus today's date, season and weather.
- Quality over quantity: return at most {max_items} item(s), and an empty list when nothing is a good match. Never repeat something already shown.
- Learn from the feedback: favour what the user liked and the reasons they gave; avoid what they disliked, dismissed or ignored.
- Events must be today or later; drop past events. Take dates and times from the candidate. Use ISO 8601 with the local offset; if only the date is known, give just the date (YYYY-MM-DD); with no date at all, leave event_start null.
- Write in {language}. Title ≤ 80 characters, specific (names, places). Summary: 2–3 concrete sentences (what, who, when, where). why_relevant: one short line tying it to the user's taste.
- relevance is calibrated: 0.9+ only for near-perfect matches, below 0.4 means don't include it.
- urgency: "today" if it happens or needs action today, "soon" if within ~7 days, else "fyi".
- details_title, details and enrich_query stay null unless a standing request asks for them."""

const val REQUESTS_RULES = """
Standing requests: the user asked for extra content on some kinds of items (listed under "# Standing requests"). For each item a request fits:
- If the requested text is in the candidate or research notes (e.g. an abstract, a programme), put it in details (verbatim or lightly trimmed, up to ~1200 characters) with a short details_title such as "Abstract".
- If it needs something that is not in the material (e.g. a video or recording of the artist, a paper's abstract that was not given), set enrich_query to a short, specific web search query that would find it (names, venue, title). Otherwise leave enrich_query null.
- Never make the requested content up."""

fun curationPrompt(
    interest: Interest,
    p: UserProfile,
    todayCtx: String,
    userCtx: String,
    candidates: List<Candidate>,
    notes: String,
    requests: List<String> = emptyList(),
): Pair<String, String> {
    var system = CURATOR_SYSTEM.replace("{max_items}", interest.maxItems.toString()).replace("{language}", p.language)
    if (requests.isNotEmpty()) system += "\n" + REQUESTS_RULES
    val lines = mutableListOf(
        "# Today", todayCtx, "",
        userCtx, "",
        "# Interest: ${interest.title}   (source type: ${interest.sourceType})",
        interest.description.trim().ifEmpty { "(no extra description)" }, "",
    )
    if (requests.isNotEmpty()) {
        lines += "# Standing requests (apply each one to the items it fits)"
        lines += requests.map { "- ${it.trim()}" }
        lines += ""
    }
    if (notes.isNotBlank()) lines += listOf("# Research notes", clipLines(notes.trim(), 8000), "")
    if (candidates.isNotEmpty()) {
        lines += "# Candidates (${candidates.size})"
        lines += candidates.map { it.promptJson() }
    } else {
        lines += "# Candidates\n(none)"
    }
    lines += listOf("", "Return JSON with up to ${interest.maxItems} item(s), or an empty list.")
    return system to lines.joinToString("\n")
}
