@file:OptIn(kotlin.time.ExperimentalTime::class)

package dev.mochiplay.applemusic.internal.platform

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.time.Clock
import kotlin.time.TimeSource

private val monotonicOrigin = TimeSource.Monotonic.markNow()

actual class ConcurrentMap<K : Any, V : Any> actual constructor() {
    private val lock = SynchronizedObject()
    private val map = HashMap<K, V>()

    actual operator fun get(key: K): V? = synchronized(lock) { map[key] }
    actual operator fun set(key: K, value: V) { synchronized(lock) { map[key] = value } }
    actual fun put(key: K, value: V): V? = synchronized(lock) { map.put(key, value) }
    actual fun putIfAbsent(key: K, value: V): V? = synchronized(lock) {
        val existing = map[key]
        if (existing != null) existing else {
            map[key] = value
            null
        }
    }
    actual fun remove(key: K): V? = synchronized(lock) { map.remove(key) }
    actual fun remove(key: K, value: V): Boolean = synchronized(lock) {
        if (map[key] == value) {
            map.remove(key)
            true
        } else {
            false
        }
    }
    actual fun containsKey(key: K): Boolean = synchronized(lock) { map.containsKey(key) }
    actual fun clear() = synchronized(lock) { map.clear() }
    actual fun isEmpty(): Boolean = synchronized(lock) { map.isEmpty() }
    actual val size: Int get() = synchronized(lock) { map.size }
    actual val keys: Set<K> get() = synchronized(lock) { map.keys.toSet() }
    actual val values: Collection<V> get() = synchronized(lock) { map.values.toList() }
    actual val entries: Set<Map.Entry<K, V>> get() = synchronized(lock) {
        map.entries.map { EntryCopy(it.key, it.value) }.toSet()
    }
    actual fun getOrPut(key: K, defaultValue: () -> V): V = synchronized(lock) {
        map[key] ?: defaultValue().also { map[key] = it }
    }
    actual fun computeIfAbsent(key: K, mappingFunction: (K) -> V): V = synchronized(lock) {
        map[key] ?: mappingFunction(key).also { map[key] = it }
    }

    private class EntryCopy<K, V>(override val key: K, override val value: V) : Map.Entry<K, V>
}

actual fun amNanoTime(): Long = monotonicOrigin.elapsedNow().inWholeNanoseconds

actual fun amCurrentTimeMillis(): Long = Clock.System.now().toEpochMilliseconds()

actual class AmLock actual constructor() {
    @PublishedApi internal val delegate = SynchronizedObject()
}

actual inline fun <T> amSynchronized(lock: AmLock, block: () -> T): T = synchronized(lock.delegate, block)

actual class AmLogger(private val name: String) {
    actual fun fine(message: String) {}
    actual fun info(message: String) {}
    actual fun warning(message: String) {}
    actual fun severe(message: String) {}
    actual fun severe(message: String, cause: Throwable?) {}
}

actual fun amLogger(name: String): AmLogger = AmLogger(name)

@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
actual fun amStderrPrintln(message: String) {
    platform.posix.fprintf(platform.posix.stderr, "%s\n", message)
}

actual fun amLocalTimezoneOffsetMs(epochMs: Long): Int = amPlatformLocalTimezoneOffsetMs(epochMs)

actual fun amUserHome(): String? = amPlatformUserHome()

actual fun amIsWindows(): Boolean = amPlatformIsWindows()

actual fun amIdentityHashCode(obj: Any): Int = obj.hashCode()

internal expect fun amPlatformLocalTimezoneOffsetMs(epochMs: Long): Int
internal expect fun amPlatformUserHome(): String?
internal expect fun amPlatformIsWindows(): Boolean
