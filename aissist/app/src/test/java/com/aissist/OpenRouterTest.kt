package com.aissist

import com.aissist.engine.AppJson
import com.aissist.engine.CuratedList
import com.aissist.engine.LlmException
import com.aissist.engine.OpenRouter
import com.aissist.engine.Schemas
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

const val VALID = """{"items": [{"candidate_id": "c1", "title": "Gig", "summary": "Tonight.", "why_relevant": "jazz",
    "category": "music", "url": "https://x.example/gig", "source_name": "x", "image_url": null,
    "event_start": null, "event_end": null, "location": null, "relevance": 0.9, "urgency": "today",
    "details_title": null, "details": null, "enrich_query": null}]}"""

const val RESPONSES_OUTPUT = """{"output": [
    {"type": "web_search_call", "id": "ws_1", "status": "completed",
     "action": {"sources": [{"url": "https://venue.example/events/42", "title": "Quartet live"}]}},
    {"type": "message", "role": "assistant", "content": [{
        "type": "output_text", "text": "The quartet plays tonight at 21:00.",
        "annotations": [
            {"type": "url_citation", "url": "https://venue.example/events/42", "title": "Quartet live",
             "content": "Doors 20:30, show 21:00", "start_index": 0, "end_index": 10},
            {"type": "url_citation", "url": "https://paper.example/abs/1", "title": "Paper"}]}]}],
  "usage": {"input_tokens": 1000, "output_tokens": 200, "cost": 0.012}}"""

class OpenRouterTest {
    private fun body(http: FakeHttp, i: Int): JsonObject = AppJson.parseToJsonElement(http.posts[i].second).jsonObject

    private suspend fun curate(llm: OpenRouter) =
        llm.chatJson("s", "u", Schemas.curatedList, "curated_items", CuratedList.serializer(), model = "m")

    @Test fun chatJsonSendsStrictSchemaAndParses() = runBlocking {
        val http = FakeHttp(onPost = { _, _ -> chatReply(VALID) })
        val (out, usage) = curate(OpenRouter(http, { "test-key" }, retryDelayMs = 0))
        assertEquals("Gig", out.items[0].title)
        assertEquals(0.001, usage.costUsd, 1e-9)
        assertEquals(100, usage.promptTokens)
        val b = body(http, 0)
        val rf = b["response_format"]!!.jsonObject
        assertEquals("json_schema", rf["type"]!!.jsonPrimitive.content)
        assertTrue(rf["json_schema"]!!.jsonObject["strict"]!!.jsonPrimitive.boolean)
        assertFalse(rf["json_schema"]!!.jsonObject["schema"]!!.jsonObject["additionalProperties"]!!.jsonPrimitive.boolean)
        assertTrue(b["provider"]!!.jsonObject["require_parameters"]!!.jsonPrimitive.boolean)
        // Current Claude endpoints reject temperature; with require_parameters it would leave no endpoint.
        assertFalse(b.containsKey("temperature"))
        assertEquals("Bearer test-key", http.postHeaders[0]["Authorization"])
        assertTrue(http.posts[0].first.endsWith("/chat/completions"))
    }

    @Test fun temperatureIsSentOnlyWhenAskedFor() = runBlocking {
        val http = FakeHttp(onPost = { _, _ -> chatReply(VALID) })
        val llm = OpenRouter(http, { "k" }, retryDelayMs = 0)
        llm.chatJson("s", "u", Schemas.curatedList, "c", CuratedList.serializer(), model = "m", temperature = 0.2)
        assertEquals(0.2, body(http, 0)["temperature"]!!.jsonPrimitive.content.toDouble(), 1e-9)
    }

    @Test fun chatJsonRetriesOnceOnInvalidJson() = runBlocking {
        val replies = ArrayDeque(listOf(chatReply("not json at all"), chatReply("```json\n$VALID\n```")))
        val http = FakeHttp(onPost = { _, _ -> replies.removeFirst() })
        val (out, usage) = curate(OpenRouter(http, { "k" }, retryDelayMs = 0))
        assertEquals(2, http.posts.size)
        assertEquals(1, out.items.size)
        assertEquals(2, usage.calls)
        assertEquals(0.002, usage.costUsd, 1e-9)
        val last = body(http, 1)["messages"]!!.jsonArray.last().jsonObject
        assertEquals("user", last["role"]!!.jsonPrimitive.content)
        assertTrue(last["content"]!!.jsonPrimitive.content.contains("not valid JSON"))
    }

    @Test fun chatJsonGivesUpAfterTwoInvalidOutputs() = runBlocking {
        val http = FakeHttp(onPost = { _, _ -> chatReply("""{"items": [{"summary": 1}]}""") })
        try {
            curate(OpenRouter(http, { "k" }, retryDelayMs = 0))
            fail("expected LlmException")
        } catch (e: LlmException) {
            assertEquals(2, e.usage.calls)
        }
    }

    @Test fun transientHttpErrorsAreRetried() = runBlocking {
        val replies = ArrayDeque(listOf(json("busy", 503), chatReply(VALID)))
        val http = FakeHttp(onPost = { _, _ -> replies.removeFirst() })
        val (out, _) = curate(OpenRouter(http, { "k" }, retryDelayMs = 0))
        assertEquals(2, http.posts.size)
        assertEquals(1, out.items.size)
    }

    @Test fun missingKeyIsAClearError() = runBlocking {
        val http = FakeHttp()
        try {
            OpenRouter(http, { null }).chatText("s", "u", model = "m")
            fail("expected LlmException")
        } catch (e: LlmException) {
            assertEquals(401, e.status)
            assertTrue(e.message!!.contains("API key"))
        }
        assertTrue(http.posts.isEmpty())
    }

    @Test fun parseResponsesOutputCollectsTextAndUniqueCitations() {
        val (text, cites) = OpenRouter.parseResponsesOutput(AppJson.parseToJsonElement(RESPONSES_OUTPUT).jsonObject)
        assertEquals("The quartet plays tonight at 21:00.", text)
        assertEquals(listOf("https://venue.example/events/42", "https://paper.example/abs/1"), cites.map { it.url })
        assertEquals("Doors 20:30, show 21:00", cites[0].content)
    }

    @Test fun webSearchUsesServerToolWithDomains() = runBlocking {
        val http = FakeHttp(onPost = { _, _ -> json(RESPONSES_OUTPUT) })
        val res = OpenRouter(http, { "k" }, retryDelayMs = 0).webSearch("find gigs", model = "m", allowedDomains = listOf("venue.example"))
        assertEquals(2, res.citations.size)
        assertEquals(0.012, res.usage.costUsd, 1e-9)
        assertTrue(http.posts[0].first.endsWith("/responses"))
        val tool = body(http, 0)["tools"]!!.jsonArray[0].jsonObject
        assertEquals("openrouter:web_search", tool["type"]!!.jsonPrimitive.content)
        assertEquals("venue.example", tool["parameters"]!!.jsonObject["allowed_domains"]!!.jsonArray[0].jsonPrimitive.content)
    }

    @Test fun webSearchFallsBackToThePlugin() = runBlocking {
        val plugin = """{"choices":[{"message":{"role":"assistant","content":"Found it.",
            "annotations":[{"type":"url_citation","url_citation":{"url":"https://venue.example/e/9","title":"Gig"}}]}}],
            "usage":{"prompt_tokens":10,"completion_tokens":5,"cost":0.02}}"""
        val http = FakeHttp(onPost = { url, _ -> if (url.endsWith("/responses")) json("""{"error":"no"}""", 400) else json(plugin) })
        val res = OpenRouter(http, { "k" }, retryDelayMs = 0).webSearch("find gigs", model = "m")
        assertEquals(listOf("https://venue.example/e/9"), res.citations.map { it.url })
        assertEquals("web", body(http, 1)["plugins"]!!.jsonArray[0].jsonObject["id"]!!.jsonPrimitive.content)
    }

    @Test fun authErrorsDoNotFallBack() = runBlocking {
        val http = FakeHttp(onPost = { _, _ -> json("""{"error":{"message":"no credits"}}""", 402) })
        try {
            OpenRouter(http, { "k" }, retryDelayMs = 0).webSearch("q", model = "m")
            fail("expected LlmException")
        } catch (e: LlmException) {
            assertEquals(402, e.status)
        }
        assertEquals(1, http.posts.size)
    }
}
