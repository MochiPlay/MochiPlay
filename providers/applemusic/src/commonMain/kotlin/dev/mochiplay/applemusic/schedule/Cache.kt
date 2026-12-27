package dev.mochiplay.applemusic.schedule

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

/** A loader may throw this after a partial success. Only resolved values are published. */
class BatchException(val partial: Map<*, *>, cause: Throwable) : RuntimeException("Batch lookup failed", cause)

class Cache<K, V>(maxBytes: Long = 16L shl 20, private val clock: TimeSource = TimeSource.Monotonic) {
    private val budget = maxBytes.takeIf { it > 0 } ?: (16L shl 20)
    private val start = clock.markNow()
    private fun now() = start.elapsedNow().inWholeMilliseconds
    private class Entry<V>(val value: V, val cost: Long, val expires: Long)
    private val entries = linkedMapOf<K, Entry<V>>()
    private var bytes = 0L
    private val lock = Mutex()

    private class Flight<K, V>(val promoter: PriorityPromoter) {
        var waiters = 0
        lateinit var job: Job
        val done = CompletableDeferred<Outcome<K, V>>()
    }
    private class Outcome<K, V>(val values: Map<K, V>, val error: Throwable?)
    private val flights = mutableMapOf<K, Flight<K, V>>()
    private val active = MutableStateFlow<Set<Job>>(emptySet())

    private fun remove(key: K) { bytes -= entries.remove(key)?.cost ?: 0 }
    private fun lookup(key: K): Entry<V>? {
        val item = entries.remove(key) ?: return null
        if (item.expires <= now()) {
            bytes -= item.cost
            return null
        }
        entries[key] = item
        return item
    }

    private fun store(key: K, value: V, costBytes: Long, ttlMs: Long) {
        val cost = costBytes.takeIf { it > 0 } ?: 256L
        if (ttlMs <= 0 || cost > budget) return
        remove(key)
        val time = now()
        if (bytes > budget - cost) expire(time)
        while (bytes > budget - cost) remove(entries.keys.first())
        entries[key] = Entry(value, cost, time + ttlMs.coerceAtMost(Long.MAX_VALUE - time))
        bytes += cost
    }

    private fun expire(time: Long) {
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.expires <= time) {
                bytes -= entry.cost
                iterator.remove()
            }
        }
    }

    suspend fun get(key: K): V? = lock.withLock { lookup(key)?.value }
    suspend fun put(key: K, value: V, costBytes: Long, ttlMs: Long) = lock.withLock { store(key, value, costBytes, ttlMs) }
    suspend fun delete(key: K) = lock.withLock { remove(key); flights.remove(key); Unit }
    suspend fun deleteFunc(pred: (K) -> Boolean) = lock.withLock {
        entries.keys.filter(pred).forEach(::remove)
        flights.keys.removeAll(pred)
        Unit
    }
    suspend fun clear() = lock.withLock { entries.clear(); flights.clear(); bytes = 0 }
    suspend fun countFunc(pred: (K) -> Boolean): Int = lock.withLock { expire(now()); entries.keys.count(pred) }
    suspend fun len() = countFunc { true }
    suspend fun totalBytes(): Long = lock.withLock { expire(now()); bytes }
    suspend fun awaitIdle() { active.value.joinAll() }

    suspend fun `do`(key: K, ttlMs: Long, costFn: (V) -> Long = { 256L }, fetch: suspend () -> V): V =
        getOrLoad(key, ttlMs, costFn, fetch)

    suspend fun getOrLoad(key: K, ttlMs: Long, costFn: (V) -> Long = { 256L }, fetch: suspend () -> V): V {
        while (true) {
            val answer = doBatch(listOf(key), ttlMs, costFn) { mapOf(key to fetch()) }
            if (key in answer) return answer.getValue(key)
            // A concurrent batch omitted this key. Retry as a single lookup.
        }
    }

    suspend fun doBatch(keys: Collection<K>, ttlMs: Long, costFn: (V) -> Long = { 256L },
                        fetch: suspend (List<K>) -> Map<K, V>): Map<K, V> {
        val context = currentCoroutineContext()
        context.ensureActive()
        val values = linkedMapOf<K, V>()
        val waiting = linkedMapOf<Flight<K, V>, MutableList<K>>()
        val missing = mutableListOf<K>()
        val owner = Flight<K, V>(PriorityPromoter(context.rank()))
        lock.withLock {
            for (key in keys.distinct()) {
                val entry = lookup(key)
                if (entry != null) {
                    values[key] = entry.value
                    continue
                }
                val flight = flights.getOrPut(key) { missing.add(key); owner }
                waiting.getOrPut(flight) {
                    flight.waiters++
                    flight.promoter.promoteFromContext(context)
                    mutableListOf()
                }.add(key)
            }
            if (missing.isNotEmpty()) {
                // No caller owns the job. The last departing waiter cancels it.
                val scope = CoroutineScope(context.minusKey(Job) + owner.promoter)
                owner.job = scope.launch(start = CoroutineStart.LAZY) {
                    var result: Map<K, V> = emptyMap()
                    var failure: Throwable? = null
                    var costs: Map<K, Long> = emptyMap()
                    try {
                        val loaded = try {
                            fetch(missing.toList())
                        } catch (e: BatchException) {
                            failure = e.cause ?: e
                            @Suppress("UNCHECKED_CAST")
                            (e.partial as Map<K, V>)
                        }
                        result = missing.filter { it in loaded }.associateWith { loaded.getValue(it) }
                        if (ttlMs > 0) costs = result.mapValues { costFn(it.value) }
                    } catch (e: Throwable) {
                        failure = e
                        result = emptyMap()
                    }
                    withContext(NonCancellable) {
                        lock.withLock {
                            for (key in missing) {
                                if (flights[key] !== owner) continue
                                flights.remove(key)
                                costs[key]?.let { store(key, result.getValue(key), it, ttlMs) }
                            }
                        }
                        owner.done.complete(Outcome(result, failure))
                    }
                }
                active.update { it + owner.job }
                owner.job.invokeOnCompletion { active.update { it - owner.job } }
            }
        }
        try {
            if (missing.isNotEmpty()) owner.job.start()
            var error: Throwable? = null
            for ((flight, requested) in waiting) {
                val outcome = flight.done.await()
                for (key in requested) if (key in outcome.values) values[key] = outcome.values.getValue(key)
                if (flight === owner || requested.any { it !in outcome.values }) error = error ?: outcome.error
            }
            if (error != null) {
                if (error is CancellationException || values.isEmpty()) throw error
                throw BatchException(values, error)
            }
            return values
        } finally {
            withContext(NonCancellable) {
                val cancel = lock.withLock {
                    waiting.keys.filter { --it.waiters == 0 && !it.done.isCompleted }.onEach { orphan ->
                        flights.entries.removeAll { it.value === orphan }
                    }
                }
                cancel.forEach { it.job.cancel() }
            }
        }
    }
}

/** A zero-TTL cache shares only concurrent calls, including their priority promotions. */
class FlightGroup<K, V> {
    private val cache = Cache<K, V>()
    suspend fun `do`(key: K, fetch: suspend () -> V): V = cache.getOrLoad(key, 0, fetch = fetch)
    suspend fun run(key: K, fetch: suspend () -> V): V = `do`(key, fetch)
    suspend fun awaitIdle() = cache.awaitIdle()
}
