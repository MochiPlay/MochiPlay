package dev.mochiplay.applemusic.internal.platform

import kotlin.time.TimeSource

expect class ConcurrentMap<K : Any, V : Any>() {
    operator fun get(key: K): V?
    operator fun set(key: K, value: V)
    fun put(key: K, value: V): V?
    fun putIfAbsent(key: K, value: V): V?
    fun remove(key: K): V?
    fun remove(key: K, value: V): Boolean
    fun containsKey(key: K): Boolean
    fun clear()
    fun isEmpty(): Boolean
    val size: Int
    val keys: Set<K>
    val values: Collection<V>
    val entries: Set<Map.Entry<K, V>>
    fun getOrPut(key: K, defaultValue: () -> V): V
    fun computeIfAbsent(key: K, mappingFunction: (K) -> V): V
}

expect fun amNanoTime(): Long

expect fun amCurrentTimeMillis(): Long

expect class AmLock()

expect inline fun <T> amSynchronized(lock: AmLock, block: () -> T): T

expect class AmLogger {
    fun fine(message: String)
    fun info(message: String)
    fun warning(message: String)
    fun severe(message: String)
    fun severe(message: String, cause: Throwable?)
}

expect fun amLogger(name: String): AmLogger

expect fun amStderrPrintln(message: String)

expect fun amLocalTimezoneOffsetMs(epochMs: Long): Int

expect fun amUserHome(): String?

expect fun amIsWindows(): Boolean

expect fun amIdentityHashCode(obj: Any): Int
