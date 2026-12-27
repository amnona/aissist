package com.aissist.engine

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Spaces out requests to one service, so interests running in parallel stay under its rate limit.
 * After the service says "too many requests", everyone waits, not just the request that got it.
 */
class RateGate(private val minIntervalMs: Long, private val now: () -> Long = System::currentTimeMillis) {
    private val mutex = Mutex()
    private var nextAt = 0L

    /** Waits for this request's turn. */
    suspend fun await() = mutex.withLock {
        val wait = nextAt - now()
        if (wait > 0) delay(wait)
        nextAt = now() + minIntervalMs
    }

    /** No request goes out for the next [ms]. */
    suspend fun coolDown(ms: Long) = mutex.withLock { nextAt = maxOf(nextAt, now() + ms) }
}

/** One gate per service and process, shared by every interest that uses it. */
object Gates {
    /** NCBI E-utilities allow 3 requests a second without an API key. */
    val ncbi = RateGate(400)

    /** arXiv asks for 3 seconds between API calls. */
    val arxiv = RateGate(3_000)
}

/**
 * GET through [gate]. When the service is rate-limiting (429) or briefly down (502-504) it tries
 * again after 2, 4 and 8 s ([backoffMs] doubling), and holds back the other interests meanwhile.
 */
suspend fun Http.getPolitely(
    url: String,
    gate: RateGate,
    service: String,
    timeoutMs: Long = 30_000,
    retries: Int = 3,
    backoffMs: Long = 2_000,
): HttpResponse {
    var attempt = 0
    while (true) {
        gate.await()
        val r = get(url, mapOf("User-Agent" to USER_AGENT), timeoutMs)
        if (r.ok) return r
        val retryable = r.code == 429 || r.code in 502..504
        if (!retryable || attempt >= retries) {
            val tries = if (retryable) " (tried ${attempt + 1} times)" else ""
            val what = if (r.code == 429) "$service is limiting requests (HTTP 429)" else "$service answered HTTP ${r.code}"
            throw HttpStatusException(r.code, what + tries)
        }
        gate.coolDown(backoffMs shl attempt)
        attempt++
    }
}
