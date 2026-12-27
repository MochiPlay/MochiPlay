package dev.mochiplay.applemusic.schedule

import dev.mochiplay.applemusic.internal.http.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.random.Random

suspend fun effectiveMaxRetries(defaultMax: Int): Int =
    minOf(defaultMax, currentRequestOptions().maxRetries ?: defaultMax).coerceAtLeast(0)

suspend fun <T> withMaxRetries(maxRetries: Int, block: suspend () -> T): T =
    withContext(currentRequestOptions().copy(maxRetries = effectiveMaxRetries(maxRetries))) { block() }

suspend fun <T> withPriority(priority: RequestPriority, block: suspend () -> T): T =
    withContext(currentRequestOptions().copy(priority = priority)) { block() }

suspend fun <T> withSubpriority(subpriority: Int, block: suspend () -> T): T =
    withContext(currentRequestOptions().copy(subpriority = subpriority)) { block() }

fun prefetchReady(buffered: Double, total: Double) = total > 0 && buffered >= total * 0.5
suspend fun <T> withPrefetch(block: suspend () -> T): T =
    withContext(currentRequestOptions().copy(priority = RequestPriority.BACKGROUND, maxRetries = 0)) { block() }

suspend fun <T> retry(maxRetries: Int = 2, baseDelayMs: Long = 250, block: suspend () -> T): T {
    val budget = effectiveMaxRetries(maxRetries)
    var attempt = 0
    while (true) {
        try {
            return block()
        } catch (e: AmHttpException) {
            if (attempt >= budget || e.nonRetryable || (e.statusCode !in setOf(0, 408, 429) && e.statusCode !in 500..599)) throw e
            val cap = (baseDelayMs.coerceIn(1, 60_000) shl attempt.coerceAtMost(16)).coerceAtMost(60_000)
            val floor = (e.retryAfterSeconds ?: 0).coerceIn(0, Long.MAX_VALUE / 1000) * 1000
            delay(maxOf(floor, Random.nextLong(cap / 2, cap + 1)))
            attempt++
        }
    }
}
