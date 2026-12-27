package com.aissist.engine.sources

import com.aissist.data.Interest
import com.aissist.engine.Http
import com.aissist.engine.attr
import com.aissist.engine.child
import com.aissist.engine.children
import com.aissist.engine.getOk
import com.aissist.engine.hostOf
import com.aissist.engine.htmlToText
import com.aissist.engine.localName
import com.aissist.engine.parseFeedDate
import com.aissist.engine.parseXml
import com.aissist.engine.strings
import com.aissist.engine.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.w3c.dom.Element
import java.time.Duration
import java.time.Instant

private val IMG = Regex("<img[^>]+src=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)

private fun Element.entryLink(): String? {
    // RSS: <link>url</link>. Atom: <link rel="alternate" href="..."/> (rel defaults to alternate).
    val links = children("link")
    links.firstOrNull { it.attr("href") == null }?.textContent?.trim()?.ifEmpty { null }?.let { return it }
    val alt = links.firstOrNull { (it.attr("rel") ?: "alternate") == "alternate" && it.attr("href") != null }
        ?: links.firstOrNull { it.attr("href") != null }
    return alt?.attr("href") ?: text("guid")?.takeIf { it.startsWith("http") }
}

private fun Element.entryImage(html: String): String? {
    for (m in children("content").filter { it.attr("url") != null }) { // media:content
        val medium = m.attr("medium")
        if (medium == null || medium == "image") return m.attr("url")
    }
    children("thumbnail").firstOrNull { it.attr("url") != null }?.let { return it.attr("url") }
    children("group").firstNotNullOfOrNull { g ->
        g.children("content").firstOrNull { it.attr("url") != null && (it.attr("medium") ?: "image") == "image" }?.attr("url")
            ?: g.child("thumbnail")?.attr("url")
    }?.let { return it }
    (children("link") + children("enclosure")).firstOrNull { (it.attr("type") ?: "").startsWith("image/") }
        ?.let { return it.attr("href") ?: it.attr("url") }
    return IMG.find(html)?.groupValues?.get(1)
}

/** RSS 2.0, RSS 1.0 (RDF) and Atom. */
fun parseFeed(content: String, feedUrl: String): List<Candidate> {
    val root = parseXml(content).documentElement
    val channel = root.child("channel")
    val feedTitle = htmlToText((channel ?: root).text("title")).ifEmpty { null } ?: hostOf(feedUrl)
    val entries = when {
        root.localName() == "feed" -> root.children("entry")
        channel != null && channel.children("item").isNotEmpty() -> channel.children("item")
        else -> root.children("item") // RDF
    }
    return entries.take(150).mapNotNull { e ->
        val title = htmlToText(e.text("title"))
        val link = e.entryLink()
        if (title.isEmpty() && link == null) return@mapNotNull null
        val summary = e.text("description") ?: e.child("summary")?.textContent
        val content = e.children("encoded").firstOrNull()?.textContent // content:encoded
            ?: e.children("content").firstOrNull { it.attr("url") == null }?.textContent // Atom <content>
        val body = summary?.takeIf { it.isNotBlank() } ?: content.orEmpty()
        val dt = parseFeedDate(e.text("pubDate") ?: e.text("published") ?: e.text("updated") ?: e.text("date"))
        Candidate(
            title = title.ifEmpty { link!! },
            url = link,
            summary = htmlToText(body, 700),
            published = dt?.toString(),
            publishedAt = dt,
            sourceName = feedTitle,
            imageUrl = e.entryImage(summary.orEmpty() + content.orEmpty()),
        )
    }
}

suspend fun fetchFeed(http: Http, url: String): List<Candidate> = parseFeed(http.getOk(url, timeoutMs = 25_000).body, url)

suspend fun fetchRss(interest: Interest, ctx: FetchContext): SourceResult {
    val urls = interest.sourceConfig.strings("urls").ifEmpty { interest.sourceConfig.strings("url") }
    if (urls.isEmpty()) throw SourceException("rss interest has no url")
    val results = coroutineScope {
        urls.map { u ->
            async {
                try {
                    Result.success(fetchFeed(ctx.http, u))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }.awaitAll()
    }
    val cands = mutableListOf<Candidate>()
    val errors = mutableListOf<String>()
    urls.zip(results).forEach { (u, r) ->
        r.onSuccess { cands += it }.onFailure { errors += "$u: ${it.message ?: it.javaClass.simpleName}" }
    }
    if (errors.isNotEmpty() && cands.isEmpty()) throw SourceException(errors.joinToString("; "))
    val cutoff = ctx.since.minus(Duration.ofHours(6))
    val fresh = cands.filter { it.publishedAt == null || !it.publishedAt.isBefore(cutoff) }
        .sortedByDescending { it.publishedAt ?: Instant.MIN }
    return SourceResult(fresh, notes = if (errors.isNotEmpty()) "Some feeds failed: " + errors.joinToString("; ") else "")
}
