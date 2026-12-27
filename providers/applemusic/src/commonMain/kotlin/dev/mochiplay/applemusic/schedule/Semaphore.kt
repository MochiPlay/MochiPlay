package dev.mochiplay.applemusic.schedule

import dev.mochiplay.applemusic.internal.http.RequestOptions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal fun CoroutineContext.options() = this[RequestOptions] ?: RequestOptions()
private val byRank = compareBy<RequestOptions>({ it.priority.rank }, { it.subpriority })

class PriorityPromoter(options: RequestOptions) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PriorityPromoter>
    private val current = MutableStateFlow(options)
    internal fun effective(base: RequestOptions): RequestOptions = minOf(base, current.value, byRank)
    fun promote(options: RequestOptions) = current.update { minOf(it, options, byRank) }
    fun promoteFromContext(context: CoroutineContext) = promote(context.rank())
}

internal fun CoroutineContext.rank() = this[PriorityPromoter]?.effective(options()) ?: options()

/** FIFO among equal ranks. A promoted flight's rank is consulted at admission, not enqueue time. */
class Semaphore(limit: Int) {
    private class Waiter(val context: CoroutineContext, val weight: Int) {
        val ready = CompletableDeferred<Unit>()
    }
    private class State(val limit: Int, val used: Int, val queue: List<Waiter>)
    private val state = MutableStateFlow(State(limit.coerceAtLeast(1), 0, emptyList()))
    val limit get() = state.value.limit
    val load get() = state.value.let { it.used + it.queue.size }

    fun setLimit(limit: Int) {
        state.update { State(limit.coerceAtLeast(1), it.used, it.queue) }
        drain()
    }

    private fun drain() {
        while (true) {
            val old = state.value
            if (old.used >= old.limit) return
            val next = old.queue.minWithOrNull { a, b -> byRank.compare(a.context.rank(), b.context.rank()) } ?: return
            if (next.weight > old.limit - old.used) return
            if (state.compareAndSet(old, State(old.limit, old.used + next.weight, old.queue - next))) {
                next.ready.complete(Unit)
            }
        }
    }

    private fun release(weight: Int): () -> Unit {
        val released = MutableStateFlow(false)
        return {
            if (released.compareAndSet(false, true)) {
                state.update { State(it.limit, it.used - weight, it.queue) }
                drain()
            }
        }
    }

    fun tryAcquire(weight: Int = 1): (() -> Unit)? {
        require(weight > 0)
        while (true) {
            val old = state.value
            if (old.queue.isNotEmpty() || weight > old.limit - old.used) return null
            if (state.compareAndSet(old, State(old.limit, old.used + weight, old.queue))) return release(weight)
        }
    }

    suspend fun acquire(weight: Int = 1): () -> Unit {
        val context = currentCoroutineContext()
        context.ensureActive()
        require(weight in 1..limit)
        tryAcquire(weight)?.let { return it }
        val waiter = Waiter(context, weight)
        state.update { State(it.limit, it.used, it.queue + waiter) }
        drain()
        try {
            waiter.ready.await()
            return release(weight)
        } catch (e: Throwable) {
            // A concurrent grant removes the waiter before waking it. Return that permit too.
            state.update { State(it.limit, if (waiter in it.queue) it.used else it.used - weight, it.queue - waiter) }
            drain()
            throw e
        }
    }
}
