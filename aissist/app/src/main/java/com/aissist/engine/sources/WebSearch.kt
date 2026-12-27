package com.aissist.engine.sources

import com.aissist.data.Interest
import com.aissist.engine.hostOf
import com.aissist.engine.int
import com.aissist.engine.string
import com.aissist.engine.strings

/*
 * Step 1 (here): a search-enabled model researches the interest and writes notes; its URL
 * citations become the candidates. Step 2 (the normal curation call) picks and describes items
 * from those candidates only, so every URL is one the search actually found.
 */

const val SEARCH_INSTRUCTIONS =
    "You are a meticulous research assistant for a personal daily digest. Use web search to find " +
        "specific, real, current items. Report only what you actually found in search results, each " +
        "with its exact source URL. Never guess dates, venues or links. Prefer specific pages (an event " +
        "page, an article, a paper) over generic home pages."

fun buildSearchPrompt(interest: Interest, ctx: FetchContext): String {
    val cfg = interest.sourceConfig
    val p = ctx.profile
    val lines = mutableListOf(
        "Today is ${longDate(ctx.today)}. The user lives in ${whereText(p)} (timezone ${p.timezone}).",
        "",
        "Interest: ${interest.title}",
    )
    if (interest.description.isNotBlank()) lines += "Details: ${interest.description}"
    cfg.string("query")?.takeIf { it.isNotBlank() }?.let { lines += "Search hint: $it" }
    cfg.strings("domains").takeIf { it.isNotEmpty() }?.let { lines += "Preferred sites: " + it.joinToString(", ") }
    if (ctx.tasteExcerpt.isNotBlank()) lines += listOf("", "What we know about the user's taste:", ctx.tasteExcerpt)
    val horizon = cfg.int("horizon_days") ?: 7
    lines += listOf(
        "",
        "Find items that are NEW (published in the last 3 days) or happening between today and " +
            "the next $horizon days. Aim for up to ${maxOf(interest.maxItems * 3, 6)} candidates.",
        "For each item give: title, exact date and time (if any), venue/place (if any), one or two " +
            "sentences of concrete detail, and its URL.",
    )
    if (ctx.avoidTitles.isNotEmpty()) {
        lines += listOf("", "Already shown to the user (skip these):")
        lines += ctx.avoidTitles.take(40).map { "- $it" }
    }
    return lines.joinToString("\n")
}

suspend fun fetchWebSearch(interest: Interest, ctx: FetchContext): SourceResult {
    val cfg = interest.sourceConfig
    val res = ctx.llm.webSearch(
        prompt = buildSearchPrompt(interest, ctx),
        model = ctx.config.searchModel,
        instructions = SEARCH_INSTRUCTIONS,
        maxResults = cfg.int("max_results") ?: ctx.config.searchMaxResults,
        engine = ctx.config.searchEngine,
        allowedDomains = cfg.strings("domains"),
    )
    val cands = res.citations.map { Candidate(title = it.title.ifEmpty { it.url }, url = it.url, summary = it.content, sourceName = hostOf(it.url)) }
    return SourceResult(cands, notes = res.text, usage = res.usage)
}
