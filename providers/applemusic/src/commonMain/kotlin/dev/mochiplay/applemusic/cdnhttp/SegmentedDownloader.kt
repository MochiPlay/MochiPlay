package dev.mochiplay.applemusic.cdnhttp

import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmHttpException
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.UrlValidator
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import dev.mochiplay.applemusic.schedule.RequestGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

data class TransferCheckpoint(
    val url: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val etag: String = "",
    val lastModified: String = "",
)

data class SegmentedOptions(
    val chunkSizeBytes: Long = 1024L * 1024L,
    val maxConcurrency: Int = 4,
    val chunkRetries: Int = 3,
    val retryBaseDelayMs: Long = 250L,
)

/** Per-host cooldown tracker for unpaced CDN 429 isolation (`cdnhttp/transport.go`). */
class HostCooldownTracker {
    private val lock = Mutex()
    private val start = TimeSource.Monotonic.markNow()
    private val untilMs = mutableMapOf<String, Long>()

    suspend fun cooldown(host: String, durationMs: Long) = lock.withLock {
        val now = start.elapsedNow().inWholeMilliseconds
        val key = host.lowercase()
        untilMs[key] = maxOf(untilMs[key] ?: 0L, now + durationMs.coerceIn(0L, 60_000L))
    }

    suspend fun awaitReady(host: String) {
        val wait = lock.withLock {
            val now = start.elapsedNow().inWholeMilliseconds
            val target = untilMs[host.lowercase()] ?: return@withLock 0L
            (target - now).coerceAtLeast(0L)
        }
        if (wait > 0L) delay(wait)
    }
}

/** Cover artwork policy & URL resizing helper (`cdnhttp/{cover,cover_policy,cover_pool}.go`). */
data class CoverPolicy(
    val maxSizePx: Int = 1200,
    val format: String = "jpg",
    val allowWebp: Boolean = true,
) {
    fun resolveUrl(template: String, requestedSize: Int = maxSizePx): String {
        val clean = template.trim()
        if (clean.isEmpty()) return ""
        val size = requestedSize.coerceIn(64, maxSizePx)
        val ext = if (format.lowercase() == "webp" && allowWebp) "webp" else "jpg"
        return clean
            .replace("{w}", size.toString())
            .replace("{h}", size.toString())
            .replace("{c}", "bb")
            .replace("{f}", ext)
    }
}

/**
 * Resumable segmented HTTP downloader with range requests, retries, and host cooldown isolation.
 * Mirrors `cdnhttp/{segmented,resume,checkpoint,transport}.go`.
 */
class SegmentedDownloader(
    private val http: AmHttpClient,
    private val gate: RequestGate? = null,
    private val cooldowns: HostCooldownTracker = HostCooldownTracker(),
) {
    suspend fun fetchRange(
        url: String,
        start: Long,
        endInclusive: Long,
        headers: Map<String, String> = emptyMap(),
        maxRetries: Int = 3,
    ): ByteArray {
        val safeUrl = UrlValidator.validate(url, allowLoopback = true)
        val host = UrlValidator.host(safeUrl)
        var attempt = 0
        while (true) {
            cooldowns.awaitReady(host)
            val req = AmRequest(
                method = "GET",
                url = safeUrl,
                headers = headers + ("Range" to "bytes=$start-$endInclusive"),
                options = currentRequestOptions().copy(followRedirects = true, includeCookies = false, sign = false),
            )
            try {
                val resp = if (gate != null) gate.execute(http, req) else http.executeStream(req)
                try {
                    if (resp.statusCode == 429) {
                        val waitMs = (resp.header("Retry-After")?.toLongOrNull() ?: 2L).coerceIn(1L, 30L) * 1000L
                        cooldowns.cooldown(host, waitMs)
                        throw AmHttpException(429, safeUrl, "CDN rate limited")
                    }
                    if (!resp.isSuccessful) {
                        throw AmHttpException(resp.statusCode, safeUrl, "CDN range fetch HTTP ${resp.statusCode}")
                    }
                    val limit = (endInclusive - start + 1).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
                    return withContext(Dispatchers.Default) { resp.readBounded(limit) }
                } finally {
                    resp.close()
                }
            } catch (e: AmHttpException) {
                if (attempt >= maxRetries || e.nonRetryable || (e.statusCode != 429 && e.statusCode < 500 && e.statusCode != 0)) {
                    throw e
                }
                delay((250L shl attempt.coerceAtMost(5)).coerceAtMost(8000L))
                attempt++
            }
        }
    }

    suspend fun downloadAll(
        url: String,
        options: SegmentedOptions = SegmentedOptions(),
        headers: Map<String, String> = emptyMap(),
        checkpoint: TransferCheckpoint? = null,
        onChunk: suspend (offset: Long, bytes: ByteArray) -> Unit,
    ): TransferCheckpoint {
        val safeUrl = UrlValidator.validate(url, allowLoopback = true)
        val headReq = AmRequest(
            method = "HEAD",
            url = safeUrl,
            headers = headers,
            options = currentRequestOptions().copy(followRedirects = true, includeCookies = false, sign = false),
        )
        val headResp = http.execute(headReq)
        val (total, etag, lastMod) = try {
            val len = headResp.header("Content-Length")?.toLongOrNull() ?: -1L
            Triple(len, headResp.header("ETag").orEmpty(), headResp.header("Last-Modified").orEmpty())
        } finally {
            headResp.close()
        }
        val canResume = checkpoint != null && checkpoint.etag == etag && checkpoint.totalBytes == total && total > 0L
        var offset = if (canResume) checkpoint.downloadedBytes else 0L
        if (total <= 0L) {
            val getResp = http.executeStream(
                AmRequest("GET", safeUrl, headers, options = currentRequestOptions().copy(followRedirects = true)),
            )
            try {
                if (!getResp.isSuccessful) throw AmHttpException(getResp.statusCode, safeUrl, "CDN GET HTTP ${getResp.statusCode}")
                val reader = getResp.readChunk
                if (reader == null) {
                    onChunk(0L, getResp.body)
                    offset = getResp.body.size.toLong()
                } else {
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = withContext(Dispatchers.Default) { reader(buffer, 0, buffer.size) }
                        if (count <= 0) break
                        onChunk(offset, buffer.copyOf(count))
                        offset += count
                    }
                }
            } finally {
                getResp.close()
            }
            return TransferCheckpoint(safeUrl, offset, offset, etag, lastMod)
        }
        val step = options.chunkSizeBytes.coerceAtLeast(64L * 1024L)
        while (offset < total) {
            val end = minOf(offset + step - 1L, total - 1L)
            val chunk = fetchRange(safeUrl, offset, end, headers, options.chunkRetries)
            onChunk(offset, chunk)
            offset += chunk.size.toLong()
            if (chunk.isEmpty()) break
        }
        return TransferCheckpoint(safeUrl, total, offset, etag, lastMod)
    }
}
