@file:OptIn(kotlin.experimental.ExperimentalNativeApi::class)

package dev.mochiplay.nativeui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.contracts.contract
import kotlin.native.identityHashCode
import kotlin.native.ref.WeakReference
import kotlin.time.TimeSource
import kotlinx.atomicfu.locks.ReentrantLock
import ui.feice.mochi.effect.glass.GlassSource

internal val LocalDesktopWindowGlassSource = staticCompositionLocalOf<GlassSource?> { null }
internal val LocalDesktopModalWindowControls = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }

private val start = TimeSource.Monotonic.markNow()
internal fun monotonicNanos() = start.elapsedNow().inWholeNanoseconds
internal fun nativeIdentity(value: Any?) = value.identityHashCode()

private val parameter = Regex("""%([1-9][0-9]*)\$[ds]""")
internal fun formatArguments(pattern: String, args: Array<out Any>) =
    parameter.replace(pattern) { args[it.groupValues[1].toInt() - 1].toString() }

// Keep the original cache critical sections, without a JVM object monitor or a
// permanent reference to each cache. Shape generation can run off the UI thread.
private val locks = Array(32) { ReentrantLock() }
@OptIn(kotlin.contracts.ExperimentalContracts::class)
internal inline fun <R> withCacheLock(owner: Any, block: () -> R): R {
    contract { callsInPlace(block, kotlin.contracts.InvocationKind.EXACTLY_ONCE) }
    val lock = locks[owner.identityHashCode() and 31]
    lock.lock()
    try { return block() } finally { lock.unlock() }
}

internal abstract class AccessCache<K : Any, V : Any>(capacity: Int) {
    private val entries = LinkedHashMap<K, V>(capacity)
    val size get() = entries.size
    protected abstract fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean

    operator fun get(key: K): V? {
        val value = entries.remove(key) ?: return null
        entries[key] = value
        return value
    }
    operator fun set(key: K, value: V) {
        entries.remove(key)
        entries[key] = value
        if (removeEldestEntry(null)) entries.remove(entries.keys.first())
    }
    inline fun getOrPut(key: K, create: () -> V) = get(key) ?: create().also { set(key, it) }
}

// Mochi's shader and geometry scratch objects are specific to the rendering thread.
@kotlin.native.concurrent.ThreadLocal
private val slots = mutableMapOf<ThreadLocal<*>, Any?>()
internal open class ThreadLocal<T> {
    protected open fun initialValue(): T? = null
    @Suppress("UNCHECKED_CAST")
    fun get(): T? {
        if (this !in slots) slots[this] = initialValue()
        return slots[this] as T?
    }
    fun set(value: T) { slots[this] = value }
}

// Only Animatable and LayerBackdrop keys are used, both by identity. Purge dead
// animations on insertion, not on every draw of a liquid-glass surface.
internal class WeakHashMap<K : Any, V : Any> {
    private val entries = mutableMapOf<Int, MutableList<Pair<WeakReference<K>, V>>>()
    private var inserts = 0
    operator fun get(key: K): V? = entries[key.identityHashCode()]?.firstOrNull { it.first.get() === key }?.second
    operator fun set(key: K, value: V) {
        if (++inserts % 64 == 0) entries.values.removeAll { bucket ->
            bucket.removeAll { it.first.get() == null }
            bucket.isEmpty()
        }
        val bucket = entries.getOrPut(key.identityHashCode()) { mutableListOf() }
        bucket.removeAll { it.first.get() === key }
        bucket.add(WeakReference(key) to value)
    }
    fun remove(key: K) {
        val bucket = entries[key.identityHashCode()] ?: return
        bucket.removeAll { it.first.get() === key }
        if (bucket.isEmpty()) entries.remove(key.identityHashCode())
    }
    fun getOrPut(key: K, create: () -> V) = get(key) ?: create().also { set(key, it) }
}
