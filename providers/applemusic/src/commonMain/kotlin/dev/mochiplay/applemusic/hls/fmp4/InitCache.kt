package dev.mochiplay.applemusic.hls.fmp4

import dev.mochiplay.applemusic.hls.ByteRange
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext

/** Per-session LRU, keyed by the full URL (including query) and the actual byte span. */
class InitCache(
    private val maxEntries: Int = 24,
    private val maxBytes: Int = 4 shl 20,
    private val maxItemBytes: Int = 1 shl 20,
) {
    init { require(maxEntries > 0 && maxBytes > 0 && maxItemBytes > 0) }

    private data class Key(val url: String, val offset: Long, val length: Long)
    private val entries = linkedMapOf<Key, ByteArray>()
    private val lock = Mutex()
    private var size = 0

    suspend fun read(url: String, range: ByteRange? = null, fetch: suspend () -> ByteArray): ByteArray {
        coroutineContext.ensureActive()
        val key = Key(url, range?.offset ?: 0L, range?.length ?: 0L)
        val hit = lock.withLock { entries.remove(key)?.also { entries[key] = it } }
        if (hit != null) return hit.copyOf()
        val bytes = fetch()
        coroutineContext.ensureActive()
        if (bytes.isEmpty() || bytes.size > minOf(maxItemBytes, maxBytes) ||
            range != null && range.length != bytes.size.toLong()
        ) return bytes
        lock.withLock {
            if (key !in entries) {
                while (entries.size >= maxEntries || size > maxBytes - bytes.size) {
                    size -= entries.remove(entries.keys.first())!!.size
                }
                entries[key] = bytes.copyOf()
                size += bytes.size
            }
        }
        return bytes
    }

    suspend fun clear() = lock.withLock {
        entries.clear()
        size = 0
    }
}
