package com.aissist

import com.aissist.data.Instruction
import com.aissist.data.Interest
import com.aissist.data.ItemEntity
import com.aissist.data.RunEntity
import com.aissist.data.TasteProfileVersion
import com.aissist.data.UserProfile
import com.aissist.engine.EngineStore
import com.aissist.engine.Http
import com.aissist.engine.HttpResponse
import java.util.Collections

fun fixture(name: String): String =
    requireNotNull(object {}.javaClass.classLoader!!.getResource(name)) { "missing fixture $name" }.readText()

/** Answers GETs from [pages] (by URL prefix) and chat/responses POSTs from [onPost]. */
class FakeHttp(
    private val pages: Map<String, String> = emptyMap(),
    private val onPost: (url: String, body: String) -> HttpResponse = { url, _ -> HttpResponse(404, "", null, url) },
) : Http {
    val gets: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val posts: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())
    val postHeaders: MutableList<Map<String, String>> = Collections.synchronizedList(mutableListOf())

    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Long, maxBytes: Int, stopAtHeadEnd: Boolean): HttpResponse {
        gets += url
        val hit = pages.entries.firstOrNull { url.startsWith(it.key) } ?: return HttpResponse(404, "not found", "text/plain", url)
        val start = hit.value.trimStart()
        val type = when {
            start.startsWith("{") -> "application/json"
            start.startsWith("<html", ignoreCase = true) -> "text/html"
            else -> "application/xml"
        }
        return HttpResponse(200, hit.value, type, url)
    }

    override suspend fun postJson(url: String, body: String, headers: Map<String, String>, timeoutMs: Long): HttpResponse {
        posts += url to body
        postHeaders += headers
        return onPost(url, body)
    }
}

fun json(body: String, code: Int = 200) = HttpResponse(code, body, "application/json", "https://openrouter.ai")

/** A chat completion whose message content is [content] (usually a JSON string). */
fun chatReply(content: String, cost: Double = 0.001): HttpResponse {
    val escaped = kotlinx.serialization.json.JsonPrimitive(content).toString()
    return json("""{"choices":[{"message":{"role":"assistant","content":$escaped}}],
        "usage":{"prompt_tokens":100,"completion_tokens":50,"cost":$cost}}""")
}

class FakeStore(
    var profile: UserProfile = UserProfile(timezone = "UTC"),
    val interests: MutableList<Interest> = mutableListOf(),
) : EngineStore {
    val runs = mutableListOf<RunEntity>()
    val items = mutableListOf<ItemEntity>()
    val instructions = mutableListOf<Instruction>()
    val tastes = mutableListOf<TasteProfileVersion>()

    override suspend fun profile() = profile
    override suspend fun tasteProfile() = tastes.maxByOrNull { it.createdAt }
    override suspend fun interests() = interests.toList()
    override suspend fun shownKeys() = items.map { it.dedupeKey }.toSet()
    override suspend fun itemsForInterestSince(interestId: String, since: Long) =
        items.filter { it.interestId == interestId && it.createdAt >= since }
    override suspend fun feedbackExamples(interestId: String, limit: Int) =
        items.filter { it.interestId == interestId && (it.rating != 0 || it.comment != null || it.calendarAt != null) }.take(limit)
    override suspend fun itemsWithFeedback(limit: Int) = items.filter { it.rating != 0 || it.comment != null }.take(limit)
    override suspend fun feedbackCountSince(since: Long) = items.count { it.updatedAt > since && it.rating != 0 }
    override suspend fun instructions() = instructions.toList()
    override suspend fun lastDoneRun() = runs.filter { it.status == "done" }.maxByOrNull { it.startedAt }
    override suspend fun runsOn(date: String) = runs.filter { it.digestDate == date }
    override suspend fun runningRuns() = runs.filter { it.status == "running" }

    /** Every saveRun, in order (to check progress is saved as interests finish). */
    val runSaves = mutableListOf<RunEntity>()

    override suspend fun saveRun(run: RunEntity) = synchronized(this) {
        runSaves += run
        runs.removeAll { it.id == run.id }
        runs += run
    }

    override suspend fun saveItems(items: List<ItemEntity>) = synchronized(this) {
        this.items += items
    }

    override suspend fun saveTasteProfile(v: TasteProfileVersion) {
        tastes += v
    }
}
