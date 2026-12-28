package dev.mochiplay.applemusic.schedule

import dev.mochiplay.applemusic.internal.http.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil
import kotlin.random.Random
import kotlin.time.TimeSource

class RequestGate(maxParallel: Int, requestsPerSecond: Int, burst: Int) {
    private val slots = Semaphore(maxParallel)
    private val paced = Semaphore(1)
    private val capacity = burst.coerceAtLeast(1).toDouble()
    private val start = TimeSource.Monotonic.markNow()
    private fun now() = start.elapsedNow().inWholeMilliseconds
    private data class State(
        val rate: Double, val tokens: Double, val last: Long = 0,
        val min: Double = 0.0, val max: Double = 0.0,
        val baseline: Double = 0.0, val slow: Int = 0, val healthy: Int = 0,
        val deadlines: Map<String, Long> = emptyMap(),
    )
    private val state = MutableStateFlow(State(requestsPerSecond.coerceAtLeast(1).toDouble(), capacity))
    val currentRate get() = state.value.rate
    private val active = MutableStateFlow(0)
    val inFlight get() = active.value
    val maxParallel get() = slots.limit
    val saturated get() = inFlight >= maxParallel

    fun enableAdaptiveRate(minRPS: Double, maxRPS: Double) {
        require(minRPS.isFinite() && maxRPS.isFinite())
        val min = minRPS.coerceAtLeast(1.0)
        val max = maxRPS.coerceAtLeast(min)
        state.update { it.copy(min = min, max = max, rate = it.rate.coerceIn(min, max)) }
    }

    fun resetAdaptiveBaseline() = state.update { it.copy(baseline = 0.0, slow = 0, healthy = 0) }

    fun observeSuccess(rttMs: Long) = state.update { s ->
        if (s.min == 0.0 || rttMs <= 0) return@update s
        val previous = s.baseline.takeIf { it > 0 } ?: rttMs.toDouble()
        val slow = rttMs > maxOf(1500.0, previous * 2.5)
        val sample = if (slow) minOf(rttMs.toDouble(), previous * 2) else rttMs.toDouble()
        val backoff = slow && s.slow >= 2
        val increase = !slow && s.healthy >= 7
        s.copy(
            baseline = (previous * 4 + sample) / 5,
            slow = if (!slow || backoff) 0 else s.slow + 1,
            healthy = if (slow || increase) 0 else s.healthy + 1,
            rate = when {
                backoff -> maxOf(s.min, s.rate * 0.75)
                increase -> minOf(s.max, s.rate + 0.5)
                else -> s.rate
            },
        )
    }

    fun penalize(delayMs: Long) = penalizeHost("", delayMs)
    fun penalizeHost(host: String, delayMs: Long, rateLimited: Boolean = true) {
        if (delayMs <= 0) return
        val time = now()
        val key = host.lowercase()
        state.update { s ->
            val end = maxOf(s.deadlines[key] ?: 0, time + delayMs.coerceAtMost(60_000))
            val next = s.copy(deadlines = s.deadlines.filterValues { it > time } + (key to end))
            if (rateLimited && s.min > 0) next.copy(rate = maxOf(s.min, s.rate / 2), healthy = 0, slow = 0) else next
        }
    }

    fun cooldownRemaining(host: String = ""): Long = state.value.deadlines.let {
        (maxOf(it[""] ?: 0, it[host.lowercase()] ?: 0) - now()).coerceAtLeast(0)
    }

    private fun available(s: State, time: Long) = minOf(capacity, s.tokens + (time - s.last) * s.rate / 1000)

    suspend fun acquire(rateLimited: Boolean = true, host: String = ""): () -> Unit {
        active.update { it + 1 }
        val release = try {
            admit(rateLimited, host)
        } catch (e: Throwable) {
            active.update { it - 1 }
            throw e
        }
        val closed = MutableStateFlow(false)
        return {
            if (closed.compareAndSet(false, true)) {
                active.update { it - 1 }
                release()
            }
        }
    }

    private suspend fun admit(rateLimited: Boolean, host: String): () -> Unit {
        while (true) {
            val cooldown = cooldownRemaining(host)
            if (cooldown > 0) { delay(cooldown); continue }
            val leave = if (rateLimited) paced.acquire() else null
            try {
                if (cooldownRemaining(host) > 0) continue
                if (rateLimited) {
                    val s = state.value
                    val wait = ceil((1 - available(s, now())) * 1000 / s.rate).toLong()
                    if (wait > 0) delay(wait)
                }
                // Consume a token only when concurrency and cooldown allow the request to start.
                val release = slots.acquire()
                val s = state.value
                val time = now()
                val tokens = available(s, time)
                if (cooldownRemaining(host) == 0L && (!rateLimited ||
                    (tokens >= 1.0 && state.compareAndSet(s, s.copy(tokens = tokens - 1, last = time))))) return release
                release()
            } finally { leave?.invoke() }
        }
    }

    suspend fun execute(client: AmHttpClient, request: AmRequest, rateLimited: Boolean = true,
                        retry429: Boolean = false): AmResponse {
        val options = coroutineContext[RequestOptions] ?: request.options
        val host = UrlValidator.host(request.url)
        val retry = retry429 && (options.maxRetries ?: 1) > 0 && (request.options.maxRetries ?: 1) > 0
        var retried = false
        while (true) {
            val release = if (coroutineContext[RequestOptions] == null) {
                withContext(options) { acquire(rateLimited, host) }
            } else acquire(rateLimited, host)
            val begin = now()
            val response = try { client.executeStream(request) } catch (e: Throwable) { release(); throw e }
            if (response.statusCode == 429) {
                val delay = retryAfterMs(response.header("Retry-After")) ?: Random.nextLong(1000, 1250)
                penalizeHost(host, delay, rateLimited)
                if (retry && !retried) {
                    try { response.close() } finally { release() }
                    retried = true
                    continue
                }
            } else if (rateLimited && response.statusCode < 500) observeSuccess((now() - begin).coerceAtLeast(1))
            if (response.readChunk == null) { release(); return response }
            return AmResponse(response.statusCode, response.statusMessage, response.headers, response.url, response.body,
                closeableStream = { try { response.close() } finally { release() } },
                readChunk = response.readChunk, readChunkSuspending = response.readChunkSuspending)
        }
    }
}
