package dev.mochiplay.applemusic.internal.platform

import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import java.util.logging.Logger

actual class ConcurrentMap<K : Any, V : Any> actual constructor() {
    private val map = ConcurrentHashMap<K, V>()
    actual operator fun get(key: K): V? = map[key]
    actual operator fun set(key: K, value: V) { map[key] = value }
    actual fun put(key: K, value: V): V? = map.put(key, value)
    actual fun putIfAbsent(key: K, value: V): V? = map.putIfAbsent(key, value)
    actual fun remove(key: K): V? = map.remove(key)
    actual fun remove(key: K, value: V): Boolean = map.remove(key, value)
    actual fun containsKey(key: K): Boolean = map.containsKey(key)
    actual fun clear() = map.clear()
    actual fun isEmpty(): Boolean = map.isEmpty()
    actual val size: Int get() = map.size
    actual val keys: Set<K> get() = map.keys
    actual val values: Collection<V> get() = map.values
    actual val entries: Set<Map.Entry<K, V>> get() = map.entries
    actual fun getOrPut(key: K, defaultValue: () -> V): V = map.getOrPut(key, defaultValue)
    actual fun computeIfAbsent(key: K, mappingFunction: (K) -> V): V = map.computeIfAbsent(key, mappingFunction)
}

actual fun amNanoTime(): Long = System.nanoTime()

actual fun amCurrentTimeMillis(): Long = System.currentTimeMillis()

actual class AmLock actual constructor()

actual inline fun <T> amSynchronized(lock: AmLock, block: () -> T): T = synchronized(lock, block)

actual class AmLogger(private val logger: Logger) {
    actual fun fine(message: String) = logger.fine(message)
    actual fun info(message: String) = logger.info(message)
    actual fun warning(message: String) = logger.warning(message)
    actual fun severe(message: String) = logger.severe(message)
    actual fun severe(message: String, cause: Throwable?) = logger.log(Level.SEVERE, message, cause)
}

actual fun amLogger(name: String): AmLogger = AmLogger(Logger.getLogger(name))

actual fun amStderrPrintln(message: String) {
    System.err.println(message)
}

actual fun amLocalTimezoneOffsetMs(epochMs: Long): Int =
    java.util.TimeZone.getDefault().getOffset(epochMs)

actual fun amUserHome(): String? = System.getProperty("user.home")

actual fun amIsWindows(): Boolean = System.getProperty("os.name").lowercase().contains("windows")

actual fun amIdentityHashCode(obj: Any): Int = System.identityHashCode(obj)
