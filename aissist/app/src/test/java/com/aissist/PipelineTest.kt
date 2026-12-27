package com.aissist

import com.aissist.data.Instruction
import com.aissist.data.Interest
import com.aissist.data.InterestResult
import com.aissist.engine.CuratedItem
import com.aissist.engine.Draft
import com.aissist.engine.Enrichment
import com.aissist.engine.LinkOut
import com.aissist.engine.Citation
import com.aissist.engine.OpenRouter
import com.aissist.engine.Pipeline
import com.aissist.engine.SearchResult
import com.aissist.engine.applyEnrichment
import com.aissist.engine.guardItems
import com.aissist.engine.sources.Candidate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private const val FEED_URL = "https://news.example.com/rss"

class PipelineTest {
    private val today = LocalDate.of(2026, 12, 25)
    private val now = Instant.parse("2026-12-25T10:00:00Z")

    private fun curated(candidateId: String? = "c1", title: String = "T", url: String? = null, relevance: Double = 0.8,
                        eventStart: String? = null, eventEnd: String? = null, category: String = "news", urgency: String = "fyi",
                        details: String? = null, detailsTitle: String? = null, enrichQuery: String? = null) =
        CuratedItem(candidateId = candidateId, title = title, url = url, relevance = relevance, eventStart = eventStart,
            eventEnd = eventEnd, category = category, urgency = urgency, details = details, detailsTitle = detailsTitle,
            enrichQuery = enrichQuery)

    private fun curatedJson(vararg items: String) = """{"items": [${items.joinToString(",")}]}"""
    private fun item(candidateId: String?, title: String, url: String?, category: String = "news", urgency: String = "fyi") =
        """{"candidate_id": ${candidateId?.let { "\"$it\"" } ?: "null"}, "title": "$title", "summary": "About $title.",
            "why_relevant": "you like it", "category": "$category", "url": ${url?.let { "\"$it\"" } ?: "null"},
            "source_name": null, "image_url": null, "event_start": null, "event_end": null, "location": null,
            "relevance": 0.8, "urgency": "$urgency", "details_title": null, "details": null, "enrich_query": null}"""

    @Test fun guardItemsEnforcesCandidatesUrlsAndDates() {
        val interest = Interest(id = "1", title = "i", sourceType = "rss", maxItems = 5)
        val cands = listOf(
            Candidate(title = "A", url = "https://a.example/1", imageUrl = "https://a.example/1.jpg", id = "c1"),
            Candidate(title = "B", url = "https://b.example/2", id = "c2"),
        )
        val out = guardItems(listOf(
            curated("c1", "Real", "https://a.example/1", relevance = 0.9),
            curated(null, "Hallucinated", "https://fake.example/x"),
            curated("c2", "Wrong URL", "https://evil.example/", relevance = 0.7),
            curated("c1", "Duplicate of c1"),
            curated("c2", "Weak", relevance = 0.1),
        ), cands, interest, today)
        assertEquals(listOf("Real", "Wrong URL"), out.map { it.title })
        assertEquals("https://a.example/1.jpg", out[0].imageUrl)
        assertEquals("https://b.example/2", out[1].url) // replaced with the candidate's real URL

        assertTrue(guardItems(listOf(curated(eventStart = "2026-12-20T20:00:00+02:00")), cands, interest, today).isEmpty())
        val multiDay = guardItems(listOf(curated(eventStart = "2026-12-20T10:00:00+02:00", eventEnd = "2026-12-28T18:00:00+02:00")),
            cands, interest, today)
        assertEquals(1, multiDay.size)
    }

    @Test fun knowledgeItemsHaveNoUrls() {
        val interest = Interest(id = "3", title = "garden", sourceType = "knowledge", maxItems = 2)
        val out = guardItems(listOf(curated(null, "Cover the peppers", "https://made.up/", category = "garden", urgency = "today")),
            emptyList(), interest, today)
        assertEquals(1, out.size)
        assertNull(out[0].url)
    }

    @Test fun extrasAreDroppedWithoutRequests() {
        val interest = Interest(id = "1", title = "Papers", sourceType = "rss")
        val cands = listOf(Candidate(title = "A", url = "https://a.example/1", id = "c1"))
        val c = curated("c1", url = "https://a.example/1", details = "filler", detailsTitle = "More", enrichQuery = "something")
        val plain = guardItems(listOf(c), cands, interest, today).single()
        assertNull(plain.details); assertNull(plain.enrichQuery); assertNull(plain.detailsTitle)
        val asked = guardItems(listOf(c), cands, interest, today, allowExtras = true).single()
        assertEquals("filler", asked.details); assertEquals("More", asked.detailsTitle); assertEquals("something", asked.enrichQuery)
    }

    @Test fun applyEnrichmentKeepsOnlySearchedUrls() {
        val yt = "https://www.youtube.com/watch?v=abc123XYZ"
        val d = Draft(interestId = "1", title = "Quartet", summary = "", whyRelevant = "", category = "music",
            url = "https://venue.example/e/1", sourceName = null, imageUrl = null, eventStart = null, eventEnd = null,
            location = null, relevance = 0.8, urgency = "today", dedupeKey = "k")
        val res = SearchResult("notes", listOf(Citation(yt, "Quartet live"), Citation("https://venue.example/e/1")))
        val enr = Enrichment(detailsTitle = "Abstract", details = "  The talk covers LNPs.  ", links = listOf(
            LinkOut("Quartet live (YouTube)", "https://youtube.com/watch?v=abc123XYZ&utm_source=x", "video"),
            LinkOut("Invented", "https://www.youtube.com/watch?v=fake", "video"),
            LinkOut("Same as the item", "https://venue.example/e/1", "article"),
        ))
        applyEnrichment(d, enr, res)
        assertEquals(listOf(Triple("Quartet live (YouTube)", yt, "video")), d.links.map { Triple(it.label, it.url, it.kind) })
        assertEquals("The talk covers LNPs.", d.details)
        assertEquals("Abstract", d.detailsTitle)
    }

    private fun rfc1123(i: Instant) = DateTimeFormatter.RFC_1123_DATE_TIME.format(i.atOffset(ZoneOffset.UTC))

    private fun freshFeed(): String {
        val items = listOf(
            Triple("Microbes and LNPs", "https://news.example.com/a1?utm_source=rss", now.minusSeconds(3 * 3600)),
            Triple("Jazz quartet tonight", "https://news.example.com/a2", now.minusSeconds(3600)),
            Triple("Garden robots", "https://news.example.com/a3", now.minusSeconds(2 * 3600)),
        )
        val body = items.joinToString("") { (t, u, d) ->
            "<item><title>$t</title><link>${u.replace("&", "&amp;")}</link><description>About $t.</description><pubDate>${rfc1123(d)}</pubDate></item>"
        }
        return """<?xml version="1.0"?><rss version="2.0"><channel><title>Example News</title>$body</channel></rss>"""
    }

    private fun rssInterest() = Interest(id = "rss", title = "Science news", sourceType = "rss", maxItems = 3, position = 0,
        sourceConfig = JsonObject(mapOf("urls" to JsonArray(listOf(JsonPrimitive(FEED_URL))))))

    private fun webInterest() = Interest(id = "web", title = "Live jazz", sourceType = "web_search", position = 1,
        sourceConfig = JsonObject(mapOf("query" to JsonPrimitive("jazz TLV"))))

    private val pages = mapOf(
        FEED_URL to freshFeed(),
        "https://news.example.com/" to """<html><head><meta property="og:image" content="/og/pic.jpg"></head></html>""",
        "https://venue.example/" to "<html></html>",
    )

    private val search = """{"output": [{"type": "message", "role": "assistant", "content": [{"type": "output_text",
        "text": "The quartet plays tonight.", "annotations": [{"type": "url_citation", "url": "https://venue.example/e/1",
        "title": "Quartet live"}]}]}], "usage": {"input_tokens": 10, "output_tokens": 5, "cost": 0.01}}"""

    @Test fun runDigestEndToEndWithDedupe() = runBlocking {
        val store = FakeStore(interests = mutableListOf(rssInterest(), webInterest()))
        val prompts = mutableListOf<String>()
        val http = FakeHttp(pages) { url, body ->
            when {
                url.endsWith("/responses") -> json(search)
                "digest_order" in body -> chatReply("""{"headline": "Test headline", "order": ["k2", "k1"]}""")
                "# Interest: Live jazz" in body -> {
                    prompts += body
                    chatReply(curatedJson(item("c1", "Quartet at the club", "https://venue.example/e/1", "music", "today")))
                }
                // candidate_id is wrong on purpose (c1 is the jazz story); the exact URL must win.
                else -> {
                    prompts += body
                    chatReply(curatedJson(item("c1", "Microbes and LNPs", "https://news.example.com/a1"),
                        item(null, "Invented paper", "https://nowhere.example/p")))
                }
            }
        }
        val run = Pipeline(store, http, OpenRouter(http, { "k" }, retryDelayMs = 0)) { now }.runDigest("manual")!!
        assertEquals(run.error, "done", run.status)
        assertEquals("Test headline", run.headline)
        assertEquals(2, run.nItems)
        assertTrue(run.costUsd > 0)
        val items = store.items.sortedBy { it.rank }
        assertEquals(listOf("Quartet at the club", "Microbes and LNPs"), items.map { it.title })
        val lnp = items.first { it.interestId == "rss" }
        assertEquals("https://news.example.com/a1?utm_source=rss", lnp.url) // the candidate's URL, verbatim
        assertEquals("https://news.example.com/og/pic.jpg", lnp.imageUrl) // og:image, made absolute
        assertEquals("Science news", lnp.interestTitle)
        assertEquals("https://venue.example/e/1", items.first { it.interestId == "web" }.url)
        assertEquals("2026-12-25", lnp.digestDate)

        // Each interest's result, in the user's order; progress was saved as interests finished.
        assertEquals(listOf("rss" to InterestResult.OK, "web" to InterestResult.OK), run.results.map { it.interestId to it.status })
        assertEquals(listOf(1, 1), run.results.map { it.nItems })
        assertEquals(listOf("Science news", "Live jazz"), run.results.map { it.title })
        val first = store.runSaves.first { it.id == run.id }
        assertEquals("running", first.status)
        assertTrue(first.results.all { it.status == InterestResult.PENDING })
        assertTrue(store.runSaves.any { r -> r.id == run.id && r.status == "running" && r.results.any { it.status == InterestResult.OK } })

        // Second run: the picked story was shown, so it must not reach the model again.
        prompts.clear()
        val http2 = FakeHttp(pages) { url, body ->
            when {
                url.endsWith("/responses") -> json(search)
                else -> { prompts += body; chatReply(curatedJson()) }
            }
        }
        val later = now.plusSeconds(3600)
        val run2 = Pipeline(store, http2, OpenRouter(http2, { "k" }, retryDelayMs = 0)) { later }.runDigest("manual")!!
        assertEquals(0, run2.nItems)
        assertEquals("done", run2.status)
        val (rss2, web2) = run2.results
        assertEquals(InterestResult.EMPTY, rss2.status)
        assertTrue(rss2.message.orEmpty(), rss2.message.orEmpty().startsWith("none of"))
        assertEquals(InterestResult.EMPTY, web2.status)
        assertEquals("nothing new since the last run", web2.message) // its one find was already shown
        val rssPrompt = prompts.first { "# Interest: Science news" in it }
        val candidatesPart = rssPrompt.substringAfter("# Candidates")
        assertFalse(candidatesPart.contains("news.example.com/a1"))
        assertTrue(rssPrompt.contains("Jazz quartet tonight")) // unseen candidates are still offered
        assertTrue(rssPrompt.substringAfter("# Already shown").contains("Microbes and LNPs"))
    }

    @Test fun failingSourceDoesNotKillTheRun() = runBlocking {
        val garden = Interest(id = "g", title = "Garden", sourceType = "knowledge")
        val store = FakeStore(interests = mutableListOf(rssInterest(), garden))
        val http = FakeHttp(emptyMap()) { _, _ ->
            chatReply(curatedJson(item(null, "Prune the roses", null, "garden")))
        }
        val run = Pipeline(store, http, OpenRouter(http, { "k" }, retryDelayMs = 0)) { now }.runDigest("scheduled")!!
        assertEquals("done", run.status)
        assertEquals(1, run.nItems)
        assertTrue(run.error.orEmpty(), run.error.orEmpty().startsWith("Science news: fetch failed"))
        val (rss, gardenResult) = run.results
        assertEquals(InterestResult.FAILED, rss.status)
        assertTrue(rss.message.orEmpty(), rss.message.orEmpty().startsWith("fetch failed")) // no title prefix
        assertEquals(InterestResult.OK, gardenResult.status)
        assertEquals(1, gardenResult.nItems)
    }

    @Test fun standingRequestsReachOnlyTheirInterest() = runBlocking {
        val store = FakeStore(interests = mutableListOf(rssInterest(), Interest(id = "g", title = "Garden", sourceType = "knowledge")))
        store.instructions += Instruction("r1", "for seminars, include the abstract", interestId = "rss")
        val prompts = mutableListOf<String>()
        val http = FakeHttp(pages) { _, body -> prompts += body; chatReply(curatedJson()) }
        Pipeline(store, http, OpenRouter(http, { "k" }, retryDelayMs = 0)) { now }.runDigest("manual")
        assertTrue(prompts.first { "# Interest: Science news" in it }.contains("include the abstract"))
        assertFalse(prompts.first { "# Interest: Garden" in it }.contains("include the abstract"))
    }

    @Test fun interruptedRunsAreMarkedFailed() = runBlocking {
        val store = FakeStore()
        store.runs += com.aissist.data.RunEntity(id = "old", digestDate = "2026-12-24", status = "running", startedAt = 1)
        Pipeline(store, FakeHttp(), OpenRouter(FakeHttp(), { "k" })) { now }.runDigest("manual")
        val old = store.runs.first { it.id == "old" }
        assertEquals("failed", old.status)
        assertEquals("interrupted", old.error)
    }
}
