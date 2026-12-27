package com.aissist.engine.sources

import com.aissist.data.Interest
import com.aissist.engine.attr
import com.aissist.engine.children
import com.aissist.engine.Gates
import com.aissist.engine.getPolitely
import com.aissist.engine.htmlToText
import com.aissist.engine.int
import com.aissist.engine.parseFeedDate
import com.aissist.engine.parseXml
import com.aissist.engine.string
import com.aissist.engine.strings
import com.aissist.engine.text
import com.aissist.engine.urlWithParams
import kotlinx.serialization.json.JsonObject
import java.time.Duration
import java.time.Instant

const val ARXIV_API = "https://export.arxiv.org/api/query"

private fun term(field: String, value: String): String {
    val v = value.trim()
    return if (' ' in v) "$field:\"$v\"" else "$field:$v"
}

fun buildArxivQuery(cfg: JsonObject): String {
    cfg.string("query")?.takeIf { it.isNotBlank() }?.let { return it }
    val parts = mutableListOf<String>()
    val cats = cfg.strings("categories")
    val kws = cfg.strings("keywords")
    if (cats.isNotEmpty()) parts += "(" + cats.joinToString(" OR ") { term("cat", it) } + ")"
    if (kws.isNotEmpty()) parts += "(" + kws.joinToString(" OR ") { term("all", it) } + ")"
    return parts.joinToString(" AND ")
}

fun parseArxiv(text: String, cutoff: Instant?): List<Candidate> {
    val root = parseXml(text).documentElement
    return root.children("entry").mapNotNull { e ->
        val dt = parseFeedDate(e.text("published"))
        if (cutoff != null && dt != null && dt.isBefore(cutoff)) return@mapNotNull null
        val authors = e.children("author").mapNotNull { it.text("name") }
        val authorStr = authors.take(6).joinToString(", ") + if (authors.size > 6) " et al." else ""
        val cat = e.children("primary_category").firstOrNull()?.attr("term").orEmpty()
        val abstract = htmlToText(e.text("summary"), 900)
        val link = e.children("link").firstOrNull { it.attr("rel") == "alternate" }?.attr("href") ?: e.text("id")
        Candidate(
            title = htmlToText(e.text("title")),
            url = link,
            summary = if (authorStr.isNotEmpty()) "$authorStr. $abstract" else abstract,
            published = dt?.toString(),
            publishedAt = dt,
            sourceName = "arXiv $cat".trim(),
        )
    }
}

suspend fun fetchArxiv(interest: Interest, ctx: FetchContext): SourceResult {
    val cfg = interest.sourceConfig
    val url = urlWithParams(
        ARXIV_API,
        mapOf(
            "search_query" to buildArxivQuery(cfg),
            "sortBy" to "submittedDate",
            "sortOrder" to "descending",
            "max_results" to (cfg.int("max_results") ?: 60),
        ),
    )
    val r = ctx.http.getPolitely(url, Gates.arxiv, "arXiv", timeoutMs = 40_000)
    // Papers appear 1-2 days after submission, so look a bit further back than the last run.
    return SourceResult(parseArxiv(r.body, ctx.since.minus(Duration.ofDays(2))))
}
