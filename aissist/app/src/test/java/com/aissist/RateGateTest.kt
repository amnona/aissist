package com.aissist

import com.aissist.data.Interest
import com.aissist.data.UserProfile
import com.aissist.engine.Http
import com.aissist.engine.HttpResponse
import com.aissist.engine.HttpStatusException
import com.aissist.engine.OpenRouter
import com.aissist.engine.RateGate
import com.aissist.engine.getPolitely
import com.aissist.engine.sources.EngineConfig
import com.aissist.engine.sources.FetchContext
import com.aissist.engine.sources.fetchPubmed
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** Answers each GET with the next scripted status for its URL prefix (the last one repeats), noting when it was asked. */
private class ScriptedHttp(private val scope: TestScope, private val script: Map<String, List<Pair<Int, String>>>) : Http {
    val calls = mutableListOf<Pair<Long, String>>()
    private val served = mutableMapOf<String, Int>()

    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Long, maxBytes: Int, stopAtHeadEnd: Boolean): HttpResponse {
        calls += scope.testScheduler.currentTime to url
        val key = script.keys.first { url.startsWith(it) }
        val n = served.merge(key, 1, Int::plus)!! - 1
        val (code, body) = script.getValue(key).let { it[minOf(n, it.lastIndex)] }
        return HttpResponse(code, body, null, url)
    }

    override suspend fun postJson(url: String, body: String, headers: Map<String, String>, timeoutMs: Long) = error("no posts")
}

class RateGateTest {
    @Test fun parallelRequestsTakeTurns() = runTest {
        val gate = RateGate(400) { testScheduler.currentTime }
        val http = ScriptedHttp(this, mapOf("https://x/" to listOf(200 to "ok")))
        (1..4).map { i -> async { http.getPolitely("https://x/$i", gate, "X") } }.awaitAll()
        assertEquals(listOf(0L, 400L, 800L, 1200L), http.calls.map { it.first })
    }

    @Test fun tooManyRequestsIsRetriedAndHoldsBackOthers() = runTest {
        val gate = RateGate(400) { testScheduler.currentTime }
        val http = ScriptedHttp(this, mapOf("https://x/a" to listOf(429 to "", 200 to "a"), "https://x/b" to listOf(200 to "b")))
        val a = async { http.getPolitely("https://x/a", gate, "X") }
        val b = async { http.getPolitely("https://x/b", gate, "X") }
        assertEquals("a", a.await().body)
        assertEquals("b", b.await().body)
        // a: 429 at 0, so nobody goes for 2 s (b waits too); then a retries and b follows 400 ms later.
        assertEquals(listOf(0L to "https://x/a", 2000L to "https://x/a", 2400L to "https://x/b"), http.calls)
    }

    @Test fun givesUpWithAClearMessage() = runTest {
        val gate = RateGate(400) { testScheduler.currentTime }
        val http = ScriptedHttp(this, mapOf("https://x/" to listOf(429 to "")))
        try {
            http.getPolitely("https://x/", gate, "PubMed")
            fail("expected a 429")
        } catch (e: HttpStatusException) {
            assertEquals(429, e.code)
            assertEquals("PubMed is limiting requests (HTTP 429) (tried 4 times)", e.message)
        }
        assertEquals(listOf(0L, 2000L, 6000L, 14000L), http.calls.map { it.first }) // pauses of 2, 4, 8 s
        // Other errors are not retried.
        val notFound = ScriptedHttp(this, mapOf("https://x/" to listOf(404 to "")))
        try {
            notFound.getPolitely("https://x/", gate, "arXiv")
            fail("expected a 404")
        } catch (e: HttpStatusException) {
            assertEquals("arXiv answered HTTP 404", e.message)
        }
        assertEquals(1, notFound.calls.size)
    }

    @Test fun twoPubmedInterestsSurviveARateLimit() = runTest {
        val search = """{"esearchresult": {"idlist": ["40000001", "40000002"]}}"""
        val http = ScriptedHttp(this, mapOf(
            "https://eutils.ncbi.nlm.nih.gov/entrez/eutils/esearch.fcgi" to listOf(200 to search),
            // The second efetch hits NCBI's limit once.
            "https://eutils.ncbi.nlm.nih.gov/entrez/eutils/efetch.fcgi" to listOf(200 to fixture("pubmed_efetch.xml"), 429 to "",
                200 to fixture("pubmed_efetch.xml")),
        ))
        val gate = RateGate(400) { testScheduler.currentTime }
        val now = Instant.parse("2026-12-27T10:00:00Z")
        val ctx = FetchContext(http, OpenRouter(http, { "k" }), EngineConfig(), UserProfile(), now.minusSeconds(86_400), LocalDate.of(2026, 12, 27))
        fun interest(id: String, q: String) = Interest(id = id, title = q, sourceType = "pubmed", sourceConfig = JsonObject(mapOf("query" to JsonPrimitive(q))))
        val results = listOf(interest("p1", "microbiome cancer"), interest("p2", "gut bile acids"))
            .map { async { fetchPubmed(it, ctx, now, gate) } }.awaitAll()
        assertTrue(results.all { it.candidates.isNotEmpty() })
        assertEquals(5, http.calls.size)
        // Never two calls to NCBI within 400 ms.
        assertTrue(http.calls.zipWithNext().all { (x, y) -> y.first - x.first >= 400 })
        assertTrue(http.calls.all { "tool=aissist" in it.second })
    }
}
