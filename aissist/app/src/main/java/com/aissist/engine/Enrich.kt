package com.aissist.engine

import android.util.Log
import com.aissist.data.ItemLink
import com.aissist.data.LINK_KINDS
import com.aissist.data.UserProfile
import com.aissist.engine.sources.EngineConfig
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * Standing requests that need more than the fetched material. The curation call marks an item
 * with enrichQuery when a request fits it but the requested thing (a video of the artist, a
 * seminar's abstract) is not in the candidate. Each such item gets one web search, then a
 * strict-JSON call picks the requested links and text out of the results. A link survives only
 * if its URL is one the search actually returned.
 */

private const val TAG = "aissist-enrich"
const val MAX_LINKS = 3
const val MAX_DETAILS = 2000

const val ENRICH_SEARCH_INSTRUCTIONS =
    "You are a research assistant adding requested extras to one item of a personal daily digest. " +
        "Use web search to find exactly what the user asked for, for this specific item. Report only what " +
        "you actually found, each with its exact URL. Prefer official sources: the artist's or speaker's own " +
        "pages and channels, the venue, the publisher. For videos, find pages of this specific artist " +
        "(e.g. YouTube), recent ones first. If you cannot find it, say so."

const val EXTRACT_SYSTEM = """You attach the extras a user asked for to one item of their daily digest.
Use ONLY the research notes and the found URLs given.
- links: at most {max_links}, each url copied exactly from "Found URLs", and only when it is what a request asks for (e.g. a video of this artist, not of someone else). Empty list if none fits.
- details: requested text (e.g. an abstract) taken from the notes, up to ~1200 characters, with a short details_title such as "Abstract"; otherwise both null.
- Write labels and details in {language}. Never invent anything."""

private fun itemBlock(d: Draft): List<String> {
    val lines = mutableListOf("Title: ${d.title}")
    if (d.summary.isNotEmpty()) lines += "Summary: ${d.summary}"
    d.eventStart?.let { lines += "When: $it" }
    d.location?.let { lines += "Where: $it" }
    d.url?.let { lines += "Source: $it" }
    return lines
}

fun enrichSearchPrompt(d: Draft, requests: List<String>): String = (
    listOf("# Item") + itemBlock(d) + "" +
        listOf("# The user's requests for items like this") + requests.map { "- $it" } + "" +
        "Suggested search: ${d.enrichQuery}"
    ).joinToString("\n")

fun enrichExtractPrompt(d: Draft, requests: List<String>, res: SearchResult): String {
    val found = res.citations.take(12).map {
        buildJsonObject { put("url", it.url); put("title", it.title); put("snippet", it.content.take(300)) }.toString()
    }
    return (
        listOf("# Item") + itemBlock(d) + "" +
            listOf("# Requests") + requests.map { "- $it" } + "" +
            listOf("# Research notes", res.text.trim().take(6000).ifEmpty { "(none)" }, "") +
            listOf("# Found URLs") + found.ifEmpty { listOf("(none)") }
        ).joinToString("\n")
}

/** Merges the extracted extras into the item, keeping only URLs the search returned. */
fun applyEnrichment(d: Draft, enr: Enrichment, res: SearchResult) {
    val allowed = res.citations.associate { normalizeUrl(it.url) to it.url }
    val links = d.links.toMutableList()
    val taken = links.map { normalizeUrl(it.url) }.toMutableSet()
    d.url?.let { taken += normalizeUrl(it) }
    for (link in enr.links) {
        val key = normalizeUrl(link.url)
        val real = allowed[key]
        if (real == null) {
            Log.i(TAG, "dropping extra link not in the search results: ${link.url}")
            continue
        }
        if (!taken.add(key)) continue
        links += ItemLink(
            label = link.label.trim().take(120).ifEmpty { hostOf(real) ?: real },
            url = real,
            kind = link.kind.takeIf { it in LINK_KINDS } ?: "other",
        )
        if (links.size >= MAX_LINKS) break
    }
    d.links = links
    if (!enr.details.isNullOrBlank() && d.details == null) {
        d.details = enr.details.trim().take(MAX_DETAILS)
        d.detailsTitle = (enr.detailsTitle ?: "Details").trim().take(60)
    }
}

suspend fun enrichItem(llm: OpenRouter, config: EngineConfig, p: UserProfile, d: Draft, requests: List<String>): Usage {
    val usage = Usage()
    try {
        val res = llm.webSearch(
            prompt = enrichSearchPrompt(d, requests), model = config.searchModel, instructions = ENRICH_SEARCH_INSTRUCTIONS,
            maxResults = config.enrichMaxResults, engine = config.searchEngine, maxOutputTokens = 2500,
        )
        usage.add(res.usage)
        if (res.citations.isEmpty()) return usage
        val (enr, u) = llm.chatJson(
            EXTRACT_SYSTEM.replace("{max_links}", MAX_LINKS.toString()).replace("{language}", p.language),
            enrichExtractPrompt(d, requests, res), Schemas.enrichment, "item_extras", Enrichment.serializer(),
            model = config.model, maxTokens = 2000,
        )
        usage.add(u)
        applyEnrichment(d, enr, res)
    } catch (e: LlmException) {
        usage.add(e.usage)
        Log.w(TAG, "enrichment failed for ${d.title}: ${e.message}")
    }
    return usage
}

/** One search for each of the first N items (in digest order) that asked for one. */
suspend fun enrichItems(
    llm: OpenRouter,
    config: EngineConfig,
    p: UserProfile,
    items: List<Draft>,
    requestsByInterest: Map<String?, List<String>>,
): Usage = coroutineScope {
    val targets = items.filter { it.enrichQuery != null && !requestsByInterest[it.interestId].isNullOrEmpty() }.take(config.maxEnrichments)
    val sem = Semaphore(config.maxConcurrency)
    val total = Usage()
    targets.map { d -> async { sem.withPermit { total.add(enrichItem(llm, config, p, d, requestsByInterest[d.interestId]!!)) } } }.awaitAll()
    total
}
