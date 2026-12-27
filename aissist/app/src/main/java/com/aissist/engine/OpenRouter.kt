package com.aissist.engine

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException

private const val TAG = "aissist-llm"

class LlmException(message: String, val status: Int? = null, val usage: Usage = Usage()) : Exception(message)

class Usage(var promptTokens: Int = 0, var completionTokens: Int = 0, var costUsd: Double = 0.0, var calls: Int = 0) {
    @Synchronized
    fun add(o: Usage): Usage {
        promptTokens += o.promptTokens
        completionTokens += o.completionTokens
        costUsd += o.costUsd
        calls += o.calls
        return this
    }

    companion object {
        fun from(data: JsonObject): Usage {
            val u = data["usage"].obj() ?: return Usage(calls = 1)
            fun n(vararg keys: String) = keys.firstNotNullOfOrNull { (u[it] as? JsonPrimitive)?.intOrNull } ?: 0
            return Usage(
                promptTokens = n("prompt_tokens", "input_tokens"),
                completionTokens = n("completion_tokens", "output_tokens"),
                costUsd = (u["cost"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                calls = 1,
            )
        }
    }
}

class Citation(val url: String, var title: String = "", var content: String = "")

class SearchResult(val text: String, val citations: List<Citation>, val usage: Usage = Usage())

/** What OpenRouter says about an API key (used to check it when it is entered). */
data class KeyInfo(val label: String?, val usageUsd: Double?, val limitUsd: Double?)

/**
 * Thin OpenRouter client over plain HTTP, so every OpenRouter-specific field is available.
 * - chatJson(): Chat Completions with strict json_schema output, decoded with kotlinx.serialization.
 * - chatText(): plain completion (the taste profile).
 * - webSearch(): Responses API with the openrouter:web_search server tool: the model's research
 *   notes plus the URL citations. Falls back to the older web plugin.
 */
class OpenRouter(
    private val http: Http,
    private val apiKey: suspend () -> String?,
    private val baseUrl: String = "https://openrouter.ai/api/v1",
    private val retryDelayMs: Long = 2_000,
) {
    private suspend fun headers(): Map<String, String> {
        val key = apiKey()?.trim().orEmpty()
        if (key.isEmpty()) throw LlmException("No OpenRouter API key yet. Add it in Settings.", status = 401)
        return mapOf(
            "Authorization" to "Bearer $key",
            "X-Title" to "aissist",
            "HTTP-Referer" to "https://github.com/aissist",
        )
    }

    suspend fun post(path: String, payload: JsonObject): JsonObject {
        val url = baseUrl.trimEnd('/') + path
        val headers = headers()
        var last = ""
        repeat(3) { attempt ->
            val r = try {
                http.postJson(url, payload.toString(), headers)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                last = "network error: ${e.message ?: e.javaClass.simpleName}"
                delay(retryDelayMs * (attempt + 1))
                return@repeat
            }
            if (r.code in RETRY_CODES) {
                last = "HTTP ${r.code}: ${r.body.take(300)}"
                delay(retryDelayMs * (attempt + 1) * 2)
                return@repeat
            }
            if (r.code >= 400) throw LlmException("OpenRouter HTTP ${r.code}: ${r.body.take(500)}", status = r.code)
            val data = runCatching { AppJson.parseToJsonElement(r.body).jsonObject }
                .getOrElse { throw LlmException("OpenRouter returned non-JSON: ${r.body.take(300)}") }
            val err = data["error"]
            if (err != null && data["choices"] == null && data["output"] == null) {
                val msg = err.obj()?.string("message") ?: err.toString()
                val code = err.obj()?.int("code")
                throw LlmException("OpenRouter error: $msg", status = code)
            }
            return data
        }
        throw LlmException("OpenRouter request failed after retries ($last)")
    }

    suspend fun <T> chatJson(
        system: String,
        user: String,
        schema: JsonObject,
        name: String,
        serializer: KSerializer<T>,
        model: String,
        maxTokens: Int = 6000,
        temperature: Double? = null,
    ): Pair<T, Usage> {
        val messages = mutableListOf(msg("system", system), msg("user", user))
        val usage = Usage()
        var lastErr: Exception? = null
        repeat(2) {
            val payload = buildJsonObject {
                put("model", model)
                put("messages", buildJsonArray { messages.forEach { add(it) } })
                put("max_tokens", maxTokens)
                putJsonObject("response_format") {
                    put("type", "json_schema")
                    putJsonObject("json_schema") {
                        put("name", name)
                        put("strict", true)
                        put("schema", schema)
                    }
                }
                putJsonObject("provider") { put("require_parameters", true) }
                putJsonObject("usage") { put("include", true) }
                // Only when asked for: current Claude endpoints reject it, and with
                // require_parameters an unsupported parameter leaves no endpoint at all.
                if (temperature != null) put("temperature", temperature)
            }
            val data = try {
                post("/chat/completions", payload)
            } catch (e: LlmException) {
                throw LlmException(e.message ?: "", e.status, Usage().add(e.usage).add(usage))
            }
            usage.add(Usage.from(data))
            val content = messageText(data)
            try {
                return AppJson.decodeFromJsonElement(serializer, parseJsonText(content)) to usage
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (e !is SerializationException && e !is IllegalArgumentException) throw e
                lastErr = e
                Log.w(TAG, "invalid structured output from $model: ${e.message?.take(200)}")
                messages += msg("assistant", content.ifEmpty { "(empty)" })
                messages += msg(
                    "user",
                    "That was not valid JSON for the required schema (${e.message?.take(300)}). Reply again with only the JSON object.",
                )
            }
        }
        throw LlmException("invalid structured output after retry: ${lastErr?.message}", usage = usage)
    }

    suspend fun chatText(system: String, user: String, model: String, maxTokens: Int = 3000): Pair<String, Usage> {
        val payload = buildJsonObject {
            put("model", model)
            put("messages", buildJsonArray { add(msg("system", system)); add(msg("user", user)) })
            put("max_tokens", maxTokens)
            putJsonObject("usage") { put("include", true) }
        }
        val data = post("/chat/completions", payload)
        return messageText(data).trim() to Usage.from(data)
    }

    suspend fun webSearch(
        prompt: String,
        model: String,
        instructions: String? = null,
        maxResults: Int = 8,
        engine: String = "exa",
        allowedDomains: List<String> = emptyList(),
        maxOutputTokens: Int = 4000,
    ): SearchResult {
        val payload = buildJsonObject {
            put("model", model)
            put("input", prompt)
            putJsonArray("tools") {
                add(buildJsonObject {
                    put("type", "openrouter:web_search")
                    putJsonObject("parameters") {
                        put("engine", engine)
                        put("max_results", maxResults)
                        if (allowedDomains.isNotEmpty()) putJsonArray("allowed_domains") { allowedDomains.forEach { add(JsonPrimitive(it)) } }
                    }
                })
            }
            put("max_output_tokens", maxOutputTokens)
            if (instructions != null) put("instructions", instructions)
        }
        try {
            val data = post("/responses", payload)
            val (text, cites) = parseResponsesOutput(data)
            return SearchResult(text, cites, Usage.from(data))
        } catch (e: LlmException) {
            // 401/402 (auth, credits) won't be fixed by the fallback.
            if (e.status == 401 || e.status == 402) throw e
            Log.w(TAG, "web_search server tool failed (${e.message}); falling back to the web plugin")
        }
        val fallback = buildJsonObject {
            put("model", model)
            put("messages", buildJsonArray {
                if (instructions != null) add(msg("system", instructions))
                add(msg("user", prompt))
            })
            put("max_tokens", maxOutputTokens)
            putJsonArray("plugins") {
                add(buildJsonObject {
                    put("id", "web")
                    put("engine", engine)
                    put("max_results", maxResults)
                    if (allowedDomains.isNotEmpty()) putJsonArray("include_domains") { allowedDomains.forEach { add(JsonPrimitive(it)) } }
                })
            }
            putJsonObject("usage") { put("include", true) }
        }
        val data = post("/chat/completions", fallback)
        val (text, cites) = parseChatCitations(data)
        return SearchResult(text, cites, Usage.from(data))
    }

    /** Checks the key without spending anything. */
    suspend fun keyInfo(): KeyInfo {
        val r = http.get(baseUrl.trimEnd('/') + "/key", headers(), timeoutMs = 20_000)
        if (r.code == 401) throw LlmException("OpenRouter does not accept this key", status = 401)
        if (!r.ok) throw LlmException("OpenRouter HTTP ${r.code}: ${r.body.take(200)}", status = r.code)
        val d = runCatching { AppJson.parseToJsonElement(r.body).jsonObject["data"].obj() }.getOrNull()
        return KeyInfo(
            label = d?.string("label"),
            usageUsd = d?.string("usage")?.toDoubleOrNull(),
            limitUsd = d?.string("limit")?.toDoubleOrNull(),
        )
    }

    companion object {
        private val RETRY_CODES = setOf(408, 429, 500, 502, 503, 504)

        private fun msg(role: String, content: String) = buildJsonObject {
            put("role", role)
            put("content", content)
        }

        fun messageText(data: JsonObject): String {
            val message = data["choices"].arr()?.firstOrNull().obj()?.get("message").obj() ?: return ""
            return when (val content = message["content"]) {
                is JsonPrimitive -> content.str().orEmpty()
                else -> content.arr()?.joinToString("") { it.obj()?.string("text").orEmpty() }.orEmpty()
            }
        }

        private val FENCE = Regex("^```(?:json)?\\s*|\\s*```$", RegexOption.MULTILINE)

        fun parseJsonText(raw: String): JsonElement {
            var text = raw.trim()
            if (text.startsWith("```")) text = FENCE.replace(text, "").trim()
            if (!text.startsWith("{") && !text.startsWith("[")) {
                val start = text.indexOf('{')
                val end = text.lastIndexOf('}')
                if (start == -1 || end <= start) throw SerializationException("no JSON object in model output")
                text = text.substring(start, end + 1)
            }
            return try {
                AppJson.parseToJsonElement(text)
            } catch (e: Exception) {
                throw SerializationException("not JSON: ${e.message}")
            }
        }

        private fun addCitation(out: LinkedHashMap<String, Citation>, url: String?, title: String?, content: String?) {
            if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return
            val c = out[url]
            if (c == null) {
                out[url] = Citation(url, title.orEmpty(), content.orEmpty().take(800))
            } else { // keep the richest version
                if (c.title.isEmpty()) c.title = title.orEmpty()
                if ((content?.length ?: 0) > c.content.length) c.content = content!!.take(800)
            }
        }

        /** Finds any {url, title, ...} objects (e.g. inside web_search_call results). */
        private fun collectUrls(node: JsonElement?, out: LinkedHashMap<String, Citation>) {
            when (node) {
                is JsonObject -> {
                    node.string("url")?.let { url ->
                        addCitation(out, url, node.string("title"), node.string("content") ?: node.string("snippet") ?: node.string("text"))
                    }
                    node.values.forEach { collectUrls(it, out) }
                }
                is kotlinx.serialization.json.JsonArray -> node.forEach { collectUrls(it, out) }
                else -> Unit
            }
        }

        private fun annotationCitation(a: JsonElement, out: LinkedHashMap<String, Citation>) {
            val o = a.obj() ?: return
            if (o.string("type") != "url_citation") return
            val inner = o["url_citation"].obj() ?: o
            addCitation(out, inner.string("url"), inner.string("title"), inner.string("content"))
        }

        fun parseResponsesOutput(data: JsonObject): Pair<String, List<Citation>> {
            val cites = LinkedHashMap<String, Citation>()
            val texts = mutableListOf<String>()
            for (item in data["output"].arr().orEmpty()) {
                val o = item.obj() ?: continue
                val type = o.string("type").orEmpty()
                if (type == "message") {
                    for (part in o["content"].arr().orEmpty()) {
                        val p = part.obj() ?: continue
                        if (p.string("type") in setOf("output_text", "text")) p.string("text")?.takeIf { it.isNotEmpty() }?.let(texts::add)
                        p["annotations"].arr().orEmpty().forEach { annotationCitation(it, cites) }
                    }
                } else if ("search" in type) {
                    collectUrls(o, cites)
                }
            }
            val text = texts.joinToString("\n").ifEmpty { data.string("output_text").orEmpty() }
            return text to cites.values.toList()
        }

        fun parseChatCitations(data: JsonObject): Pair<String, List<Citation>> {
            val cites = LinkedHashMap<String, Citation>()
            val message = data["choices"].arr()?.firstOrNull().obj()?.get("message").obj() ?: return "" to emptyList()
            message["annotations"].arr().orEmpty().forEach { annotationCitation(it, cites) }
            return messageText(data) to cites.values.toList()
        }
    }
}
