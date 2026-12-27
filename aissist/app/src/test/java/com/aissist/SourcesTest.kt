package com.aissist

import com.aissist.data.Interest
import com.aissist.data.UserProfile
import com.aissist.engine.AppJson
import com.aissist.engine.OpenRouter
import com.aissist.engine.makeDedupeKey
import com.aissist.engine.normalizeUrl
import com.aissist.engine.sources.EngineConfig
import com.aissist.engine.sources.FetchContext
import com.aissist.engine.sources.buildArxivQuery
import com.aissist.engine.sources.fetchRss
import com.aissist.engine.sources.fetchWeatherAlerts
import com.aissist.engine.sources.parseArxiv
import com.aissist.engine.sources.parseEfetch
import com.aissist.engine.sources.parseFeed
import com.aissist.engine.sources.parseForecast
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class SourcesTest {
    private fun strings(vararg v: String) = JsonArray(v.map { JsonPrimitive(it) })

    private fun ctx(http: FakeHttp, since: Instant, weather: com.aissist.engine.sources.WeatherInfo? = null) = FetchContext(
        http = http, llm = OpenRouter(http, { "k" }), config = EngineConfig(), profile = UserProfile(timezone = "UTC"),
        since = since, today = LocalDate.of(2026, 12, 25), weather = weather,
    )

    @Test fun normalizeUrlStripsTrackingWwwAndSlash() {
        assertEquals(normalizeUrl("https://example.com/a/b?id=3"), normalizeUrl("http://www.Example.com/a/b/?utm_source=rss&id=3#frag"))
        assertEquals(makeDedupeKey("https://example.com/x", "t2"), makeDedupeKey("https://example.com/x?utm_medium=x", "t1"))
        assertEquals(makeDedupeKey(null, "hello world"), makeDedupeKey(null, "Hello,  World!"))
    }

    @Test fun parseFeedExtractsImagesTextAndDates() {
        val cands = parseFeed(fixture("feed.xml"), "https://news.example.com/rss")
        assertEquals(3, cands.size)
        val first = cands[0]
        assertEquals("Gut microbes & lipid nanoparticles: a new delivery route", first.title)
        assertEquals("Researchers show that gut bacteria change how LNPs are absorbed.", first.summary)
        assertEquals("https://news.example.com/img/lnp.jpg", first.imageUrl)
        assertEquals("Example Science News", first.sourceName)
        assertEquals(Instant.parse("2026-12-24T08:00:00Z"), first.publishedAt)
        assertEquals("https://news.example.com/img/jazz.png", cands[1].imageUrl) // from <img> in the description
    }

    @Test fun fetchRssFiltersBySince() = runBlocking {
        val http = FakeHttp(mapOf("https://news.example.com/rss" to fixture("feed.xml")))
        val interest = Interest(id = "i1", title = "x", sourceType = "rss",
            sourceConfig = JsonObject(mapOf("urls" to strings("https://news.example.com/rss"))))
        val res = fetchRss(interest, ctx(http, Instant.parse("2026-12-23T00:00:00Z")))
        val titles = res.candidates.map { it.title }
        assertFalse(titles.contains("An old story from last month"))
        assertTrue(titles.first(), titles.first().startsWith("Jazz quartet")) // newest first
    }

    @Test fun arxivQueryAndParse() {
        val cfg = JsonObject(mapOf("categories" to strings("q-bio.GN"), "keywords" to strings("gut microbiome", "LNP")))
        assertEquals("(cat:q-bio.GN) AND (all:\"gut microbiome\" OR all:LNP)", buildArxivQuery(cfg))
        val cands = parseArxiv(fixture("arxiv.xml"), cutoff = Instant.parse("2026-12-20T00:00:00Z"))
        assertEquals(1, cands.size)
        val c = cands[0]
        assertEquals("Strain-level dynamics of the human gut microbiome", c.title)
        assertEquals("http://arxiv.org/abs/2612.01234v1", c.url)
        assertEquals("arXiv q-bio.GN", c.sourceName)
        assertTrue(c.summary, c.summary.startsWith("A. Researcher, B. Scientist."))
    }

    @Test fun pubmedParse() {
        val cands = parseEfetch(fixture("pubmed_efetch.xml"))
        assertEquals(1, cands.size)
        val c = cands[0]
        assertEquals("Microbiome-derived lipids shape tumour immunity", c.title)
        assertEquals("https://pubmed.ncbi.nlm.nih.gov/40000001/", c.url)
        assertEquals("Nature Microbiology", c.sourceName)
        assertTrue(c.summary.contains("They modulate T cells.") && c.summary.startsWith("Levi D, Cohen R."))
    }

    @Test fun weatherFlagsAndAlertCandidates() {
        val w = parseForecast(AppJson.parseToJsonElement(fixture("openmeteo.json")).jsonObject, "Tel Aviv")
        assertEquals(listOf("cloudy", "storm", "clear"), w.days.map { it.icon })
        assertTrue(w.days[0].flags.any { "frost" in it })
        assertTrue("thunderstorms" in w.days[1].flags)
        assertTrue(w.days[1].flags.any { "heavy rain" in it } && w.days[1].flags.any { "gusts" in it })
        assertEquals(emptyList<String>(), w.days[2].flags)
        assertEquals("Tel Aviv", w.today()?.location)
        val res = fetchWeatherAlerts(ctx(FakeHttp(), Instant.parse("2026-12-23T00:00:00Z"), w))
        assertEquals(3, res.candidates.size)
        assertNull(res.candidates[1].url)
        assertTrue(res.candidates[1].summary.contains("⚠"))
    }
}
