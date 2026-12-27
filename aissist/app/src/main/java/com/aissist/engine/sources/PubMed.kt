package com.aissist.engine.sources

import com.aissist.data.Interest
import com.aissist.engine.AppJson
import com.aissist.engine.arr
import com.aissist.engine.child
import com.aissist.engine.children
import com.aissist.engine.descendants
import com.aissist.engine.Gates
import com.aissist.engine.RateGate
import com.aissist.engine.getPolitely
import com.aissist.engine.htmlToText
import com.aissist.engine.int
import com.aissist.engine.obj
import com.aissist.engine.parseXml
import com.aissist.engine.str
import com.aissist.engine.string
import com.aissist.engine.text
import com.aissist.engine.urlWithParams
import kotlinx.serialization.json.jsonObject
import org.w3c.dom.Element
import java.time.Duration
import java.time.Instant
import kotlin.math.ceil

const val EUTILS = "https://eutils.ncbi.nlm.nih.gov/entrez/eutils"

private fun Element?.flat(): String = this?.textContent?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }?.joinToString(" ").orEmpty()

fun parseEfetch(xml: String): List<Candidate> {
    val root = parseXml(xml).documentElement
    return root.descendants("PubmedArticle").mapNotNull { art ->
        val pmid = art.descendants("MedlineCitation").firstOrNull()?.text("PMID").orEmpty()
        val title = art.descendants("ArticleTitle").firstOrNull().flat()
        if (pmid.isEmpty() || title.isEmpty()) return@mapNotNull null
        val abstract = art.descendants("Abstract").firstOrNull()?.children("AbstractText").orEmpty().joinToString(" ") { it.flat() }
        val journal = art.descendants("Journal").firstOrNull()?.text("Title")
            ?: art.descendants("MedlineJournalInfo").firstOrNull()?.text("MedlineTA")
        val authors = art.descendants("AuthorList").firstOrNull()?.children("Author").orEmpty().mapNotNull { a ->
            a.text("LastName")?.let { last -> "$last ${a.text("Initials").orEmpty()}".trim() }
        }
        val authorStr = authors.take(6).joinToString(", ") + if (authors.size > 6) " et al." else ""
        val pubDate = art.descendants("PubDate").firstOrNull()
        val articleDate = art.descendants("ArticleDate").firstOrNull()
        val y = pubDate?.text("Year") ?: articleDate?.text("Year")
        val m = pubDate?.text("Month") ?: articleDate?.text("Month")
        Candidate(
            title = title,
            url = "https://pubmed.ncbi.nlm.nih.gov/$pmid/",
            summary = htmlToText(if (authorStr.isNotEmpty()) "$authorStr. $abstract" else abstract, 900),
            published = listOfNotNull(m, y).joinToString(" ").ifEmpty { null },
            sourceName = journal ?: "PubMed",
        )
    }
}

/** Both calls go through [gate]: several PubMed interests run at once, and NCBI allows 3 requests a second. */
suspend fun fetchPubmed(interest: Interest, ctx: FetchContext, now: Instant = Instant.now(), gate: RateGate = Gates.ncbi): SourceResult {
    val cfg = interest.sourceConfig
    val query = cfg.string("query")?.takeIf { it.isNotBlank() } ?: throw SourceException("pubmed interests need a query")
    val days = (ceil(Duration.between(ctx.since, now).seconds / 86400.0).toInt() + 1).coerceIn(2, 14)
    val search = urlWithParams(
        "$EUTILS/esearch.fcgi",
        mapOf(
            "db" to "pubmed", "term" to query, "reldate" to days, "datetype" to "edat",
            "retmax" to (cfg.int("max_results") ?: 40), "retmode" to "json", "sort" to "pub_date", "tool" to "aissist",
        ),
    )
    val r = ctx.http.getPolitely(search, gate, "PubMed")
    val ids = AppJson.parseToJsonElement(r.body).jsonObject["esearchresult"].obj()?.get("idlist").arr()
        ?.mapNotNull { it.str() }.orEmpty()
    if (ids.isEmpty()) return SourceResult(emptyList())
    val fetch = urlWithParams("$EUTILS/efetch.fcgi", mapOf("db" to "pubmed", "id" to ids.joinToString(","), "retmode" to "xml", "tool" to "aissist"))
    return SourceResult(parseEfetch(ctx.http.getPolitely(fetch, gate, "PubMed", timeoutMs = 60_000).body))
}
