package dev.mochiplay.applemusic.cdnhttp.stream

import dev.mochiplay.applemusic.cdnhttp.SegmentedDownloader
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ByteWindow(val offset: Long, val data: ByteArray)

/**
 * Range-indexed stream reader with single-ahead prefetch window (`cdnhttp/stream/{indexed,prefetch,range,resume}.go`).
 */
class IndexedPrefetchStream(
    private val downloader: SegmentedDownloader,
    private val url: String,
    val totalBytes: Long,
    private val chunkSize: Long = 512L * 1024L,
    private val maxCachedChunks: Int = 8,
    private val headers: Map<String, String> = emptyMap(),
) {
    private val lock = Mutex()
    private val cache = LinkedHashMap<Long, ByteArray>()

    suspend fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0L || length <= 0 || (totalBytes > 0L && offset >= totalBytes)) return ByteArray(0)
        val effectiveLen = if (totalBytes > 0L) minOf(length.toLong(), totalBytes - offset).toInt() else length
        val out = ByteArray(effectiveLen)
        var written = 0
        var pos = offset
        while (written < effectiveLen) {
            val chunkIndex = pos / chunkSize
            val chunkStart = chunkIndex * chunkSize
            val chunk = loadChunk(chunkIndex, chunkStart)
            val inChunk = (pos - chunkStart).toInt()
            if (inChunk >= chunk.size) break
            val copyLen = minOf(effectiveLen - written, chunk.size - inChunk)
            chunk.copyInto(out, written, inChunk, inChunk + copyLen)
            written += copyLen
            pos += copyLen
        }
        return if (written == effectiveLen) out else out.copyOf(written)
    }

    suspend fun prefetchChunkAt(offset: Long) {
        if (totalBytes > 0L && offset >= totalBytes) return
        val idx = offset / chunkSize
        loadChunk(idx, idx * chunkSize)
    }

    private suspend fun loadChunk(index: Long, start: Long): ByteArray {
        lock.withLock {
            cache.remove(index)?.let {
                cache[index] = it
                return it
            }
        }
        val end = if (totalBytes > 0L) minOf(start + chunkSize - 1L, totalBytes - 1L) else start + chunkSize - 1L
        val data = downloader.fetchRange(url, start, end, headers)
        lock.withLock {
            cache[index] = data
            while (cache.size > maxCachedChunks) {
                val eldest = cache.keys.firstOrNull() ?: break
                cache.remove(eldest)
            }
        }
        return data
    }

    suspend fun clear() = lock.withLock { cache.clear() }
}
