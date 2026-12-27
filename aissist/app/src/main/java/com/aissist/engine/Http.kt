package com.aissist.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val USER_AGENT = "aissist/0.2 (personal daily digest; Android)"

class HttpResponse(val code: Int, val body: String, val contentType: String?, val finalUrl: String) {
    val ok: Boolean get() = code in 200..299
}

class HttpStatusException(val code: Int, message: String) : IOException(message)

/** The few HTTP operations the engine needs; tests swap in a fake. */
interface Http {
    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = 30_000,
        maxBytes: Int = 8_000_000,
        stopAtHeadEnd: Boolean = false,
    ): HttpResponse

    suspend fun postJson(url: String, body: String, headers: Map<String, String> = emptyMap(), timeoutMs: Long = 240_000): HttpResponse
}

/** GET that throws for non-2xx answers, like httpx's raise_for_status(). */
suspend fun Http.getOk(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Long = 30_000): HttpResponse {
    val r = get(url, mapOf("User-Agent" to USER_AGENT) + headers, timeoutMs)
    if (!r.ok) throw HttpStatusException(r.code, "HTTP ${r.code} for $url")
    return r
}

fun urlWithParams(base: String, params: Map<String, Any?>): String {
    val b = base.toHttpUrl().newBuilder()
    params.forEach { (k, v) -> if (v != null) b.addQueryParameter(k, v.toString()) }
    return b.build().toString()
}

class OkHttpEngine(private val client: OkHttpClient) : Http {
    private val jsonType = "application/json".toMediaType()

    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Long, maxBytes: Int, stopAtHeadEnd: Boolean): HttpResponse {
        val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        return execute(req, timeoutMs, maxBytes, stopAtHeadEnd)
    }

    override suspend fun postJson(url: String, body: String, headers: Map<String, String>, timeoutMs: Long): HttpResponse {
        val req = Request.Builder().url(url).post(body.toRequestBody(jsonType))
            .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        return execute(req, timeoutMs, 20_000_000, false)
    }

    private suspend fun execute(req: Request, timeoutMs: Long, maxBytes: Int, stopAtHeadEnd: Boolean): HttpResponse {
        val call = client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build().newCall(req)
        val response = call.await()
        return response.use { r ->
            withContext(Dispatchers.IO) {
                val text = readLimited(r, maxBytes, stopAtHeadEnd)
                HttpResponse(r.code, text, r.header("Content-Type"), r.request.url.toString())
            }
        }
    }

    private fun readLimited(r: Response, maxBytes: Int, stopAtHeadEnd: Boolean): String {
        val body = r.body
        val charset = body.contentType()?.charset() ?: Charsets.UTF_8
        val source = body.source()
        val buf = okio.Buffer()
        while (buf.size < maxBytes) {
            if (source.read(buf, 16_384) == -1L) break
            if (stopAtHeadEnd && buf.size > 0 && buf.snapshot().utf8().contains("</head>", ignoreCase = true)) break
        }
        return buf.readString(charset)
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response)
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}
