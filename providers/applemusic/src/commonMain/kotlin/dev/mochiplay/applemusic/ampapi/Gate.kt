package dev.mochiplay.applemusic.ampapi

import dev.mochiplay.applemusic.internal.http.RequestPriority
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import dev.mochiplay.applemusic.internal.http.retryAfterMs as httpRetryAfterMs
import dev.mochiplay.applemusic.schedule.PriorityPromoter as SchedulePriorityPromoter
import dev.mochiplay.applemusic.schedule.RequestGate as ScheduleRequestGate
import dev.mochiplay.applemusic.schedule.Semaphore as ScheduleSemaphore
import dev.mochiplay.applemusic.schedule.withPriority as scheduleWithPriority
import dev.mochiplay.applemusic.schedule.withSubpriority as scheduleWithSubpriority
import kotlinx.coroutines.withContext

// Shared aliases keep AMP API, wrapper, and CDN callers on one priority & pacing budget.
typealias PriorityPromoter = SchedulePriorityPromoter
typealias Semaphore = ScheduleSemaphore
typealias RequestGate = ScheduleRequestGate

const val MAX_COOLDOWN_MS: Long = 60_000L
val BACKGROUND_PRIORITY: RequestPriority = RequestPriority.BACKGROUND

suspend fun <T> withPriority(priority: RequestPriority, block: suspend () -> T): T =
    scheduleWithPriority(priority, block)

suspend fun <T> withSubpriority(subpriority: Int, block: suspend () -> T): T =
    scheduleWithSubpriority(subpriority, block)

suspend fun priorityFromContext(): RequestPriority = currentRequestOptions().priority

suspend fun subpriorityFromContext(): Int = currentRequestOptions().subpriority

suspend fun <T> withPriorityPromoter(block: suspend (PriorityPromoter) -> T): T {
    val opts = currentRequestOptions()
    val promoter = PriorityPromoter(opts)
    return withContext(promoter) { block(promoter) }
}

fun newSemaphore(limit: Int): Semaphore = Semaphore(limit)

fun newRequestGate(maxParallel: Int, requestsPerSecond: Int, burst: Int): RequestGate =
    RequestGate(maxParallel, requestsPerSecond, burst)

fun defaultRetryDelayMs(retryAfterHeader: String?): Long =
    httpRetryAfterMs(retryAfterHeader) ?: 1000L
