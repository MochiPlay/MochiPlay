package dev.mochiplay.provider.applemusic

import dev.mochiplay.applemusic.amcore.AmCoreClient
import dev.mochiplay.applemusic.amhelper.HelperPrefixEntry
import dev.mochiplay.applemusic.amhelper.HelperStreamBody
import dev.mochiplay.applemusic.amhelper.LoopbackStreamServer
import dev.mochiplay.applemusic.classic.ClassicAsset
import dev.mochiplay.applemusic.classic.ClassicException
import dev.mochiplay.applemusic.classic.NoClassicAssetsException
import dev.mochiplay.applemusic.classic.PortedClassicAssetPort
import dev.mochiplay.applemusic.classic.RandomAccessOptions
import dev.mochiplay.applemusic.classic.RandomAccessReader
import dev.mochiplay.applemusic.classic.RangeSource
import dev.mochiplay.applemusic.classic.TrackKey
import dev.mochiplay.applemusic.classic.openRandomAccess
import dev.mochiplay.applemusic.fairplay.FairPlayErrorCode
import dev.mochiplay.applemusic.fairplay.FairPlayException
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.RequestOptions
import dev.mochiplay.applemusic.internal.platform.AmByteArrayInputStream
import dev.mochiplay.applemusic.internal.platform.AmByteArrayOutputStream
import dev.mochiplay.applemusic.internal.platform.AmEOFException
import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.AmInputStream
import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amLogError
import dev.mochiplay.applemusic.internal.platform.amNanoTime
import dev.mochiplay.applemusic.internal.platform.amSynchronized
import dev.mochiplay.applemusic.mp4.AlacFragmentWavDecoder
import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.Quality
import dev.mochiplay.provider.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.math.roundToLong

/**
 * Serves Apple Music protected streams over [LoopbackStreamServer] without downloading the full
 * song into memory or blocking playback startup until completion.
 *
 * - Enhanced HLS (ALAC Lossless / Hi-Res / Dolby Atmos / Dolby Audio) is exposed as a clear local
 *   VOD HLS v7 playlist (`/index.m3u8`) whose segments are fetched and FairPlay-decrypted lazily
 *   on demand with a tiny LRU segment cache (default max 2 segments / 8 MiB).
 * - On Android devices lacking a native `audio/alac` decoder, ALAC is streamed incrementally as
 *   RIFF/WAVE (`/audio.wav`), decoding one segment at a time.
 * - Classic FairPlay `.m4p` assets (AAC / HE-AAC) are served via [openRandomAccess] with HTTP
 *   Range support and a bounded 2 MiB block cache.
 * - A bounded session pool (max 3 entries: outgoing crossfade + current + prefetched next) keeps
 *   crossfade overlap safe while bounding total memory usage.
 */
internal class AppleMusicStreamServer(
    private val http: AmHttpClient,
    private val loopback: LoopbackStreamServer,
    private val cacheRoot: AmFile,
    private val hasNativeAlacDecoder: Boolean = platformHasAlacDecoder(),
    private val maxSessions: Int = DEFAULT_MAX_SESSIONS,
    private val maxHeadPrefetchBytes: Long = DEFAULT_HEAD_PREFETCH_BYTES,
    private val maxSegmentCacheBytes: Long = DEFAULT_SEGMENT_CACHE_BYTES,
) {
    private val hls = HlsLosslessMaterializer(http, cacheRoot, decodeAlacToWav = !hasNativeAlacDecoder)
    private val prepScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sessionsLock = AmLock()
    private val sessions = LinkedHashMap<String, StreamSession>() // LRU by insertion order
    private val inflightLock = AmLock()
    private val inflight = HashMap<String, InflightPrep>()

    private class InflightPrep(
        val deferred: CompletableDeferred<StreamSession>,
        var job: Job? = null,
        var waiters: Int = 0,
    )

    private interface StreamSession {
        val key: String
        val accountId: String
        val trackId: String
        val prefix: String
        val entryUrl: String
        suspend fun preloadHead(maxBytes: Long)
        fun clearMemory()
    }

    private fun sessionKey(accountId: String, track: Track, variant: AudioVariant?): String {
        val vid = variant?.id.orEmpty()
        val q = variant?.format?.quality?.name.orEmpty()
        val sp = variant?.format?.spatial?.name.orEmpty()
        return "$accountId\u0000${track.id}\u0000$vid\u0000$q\u0000$sp"
    }

    private fun makePrefix(trackId: String): String {
        val safe = trackId.replace(Regex("[^A-Za-z0-9._-]"), "_").take(48)
        return "am-$safe-${(amNanoTime() and 0xFFFF_FFFFL).toString(16)}"
    }

    /** Resolves (or reuses a prefetched) streaming loopback URI for immediate playback. */
    suspend fun resolve(client: AmCoreClient, track: Track, variant: AudioVariant?): String {
        val session = getOrPrepare(client, track, variant)
        return session.entryUrl
    }

    /**
     * Prepares stream metadata/license and temporarily caches only the opening portion of [track]
     * so switching or crossfading starts immediately without buffering the full track.
     */
    suspend fun preload(client: AmCoreClient, track: Track, variant: AudioVariant?): String {
        val session = getOrPrepare(client, track, variant)
        try {
            session.preloadHead(maxHeadPrefetchBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Head prefetch is strictly best-effort; on-demand playback still works without it.
            amLogError("AppleMusicStreamServer preloadHead failed for ${track.id}: ${e::class.simpleName}: ${e.message}")
        }
        return session.entryUrl
    }

    /** Releases temporary stream/prefetch entries not belonging to [keepTrackIds]. */
    fun releasePrefetch(keepTrackIds: Set<String> = emptySet()) {
        val removed = ArrayList<StreamSession>()
        amSynchronized(sessionsLock) {
            val it = sessions.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next().value
                if (entry.trackId !in keepTrackIds) {
                    removed.add(entry)
                    it.remove()
                }
            }
        }
        removed.forEach(::disposeSession)
    }

    fun clearAccount(accountId: String) {
        val removed = ArrayList<StreamSession>()
        amSynchronized(sessionsLock) {
            val it = sessions.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next().value
                if (entry.accountId == accountId) {
                    removed.add(entry)
                    it.remove()
                }
            }
        }
        removed.forEach(::disposeSession)
    }

    fun close() {
        prepScope.cancel()
        amSynchronized(inflightLock) {
            inflight.values.forEach { it.deferred.cancel() }
            inflight.clear()
        }
        val removed = amSynchronized(sessionsLock) {
            sessions.values.toList().also { sessions.clear() }
        }
        removed.forEach(::disposeSession)
    }

    private fun disposeSession(session: StreamSession) {
        loopback.unregisterPrefix(session.prefix)
        session.clearMemory()
    }

    private suspend fun getOrPrepare(
        client: AmCoreClient,
        track: Track,
        variant: AudioVariant?,
    ): StreamSession {
        val key = sessionKey(client.accountId, track, variant)
        amSynchronized(sessionsLock) {
            val existing = sessions.remove(key)
            if (existing != null) {
                sessions[key] = existing
                return existing
            }
        }

        // Ref-counted singleflight: cancelling preload(B) when switching to B must not cancel an
        // overlapping resolve(B) waiting on the same in-flight preparation.
        val (prep, started) = amSynchronized(inflightLock) {
            val running = inflight[key]
            if (running != null) {
                running.waiters++
                running to false
            } else {
                val created = InflightPrep(CompletableDeferred(), waiters = 1)
                inflight[key] = created
                created to true
            }
        }
        if (started) {
            val job = prepScope.launch {
                try {
                    val created = prepareSession(key, client, track, variant)
                    val evicted = ArrayList<StreamSession>()
                    amSynchronized(sessionsLock) {
                        sessions.remove(key)?.let(evicted::add)
                        sessions[key] = created
                        while (sessions.size > maxSessions) {
                            val eldestKey = sessions.keys.firstOrNull() ?: break
                            sessions.remove(eldestKey)?.let(evicted::add)
                        }
                    }
                    evicted.forEach(::disposeSession)
                    prep.deferred.complete(created)
                } catch (e: CancellationException) {
                    prep.deferred.cancel(e)
                    throw e
                } catch (e: Throwable) {
                    prep.deferred.completeExceptionally(e)
                } finally {
                    amSynchronized(inflightLock) {
                        if (inflight[key] === prep) inflight.remove(key)
                    }
                }
            }
            val cancelImmediately = amSynchronized(inflightLock) {
                prep.job = job
                prep.waiters == 0 && !prep.deferred.isCompleted
            }
            if (cancelImmediately) job.cancel()
        }

        try {
            return prep.deferred.await()
        } finally {
            val cancelJob = amSynchronized(inflightLock) {
                prep.waiters = (prep.waiters - 1).coerceAtLeast(0)
                if (prep.waiters == 0 && !prep.deferred.isCompleted) {
                    if (inflight[key] === prep) inflight.remove(key)
                    prep.job
                } else {
                    null
                }
            }
            cancelJob?.cancel()
        }
    }

    private suspend fun prepareSession(
        key: String,
        client: AmCoreClient,
        track: Track,
        variant: AudioVariant?,
    ): StreamSession {
        val port = client.classic as? PortedClassicAssetPort
            ?: throw FairPlayException(
                FairPlayErrorCode.NOT_CONFIGURED,
                "The Store-backed Classic asset port is not registered for this account.",
            )
        if (!port.isConfigured()) throw FairPlayException(
            FairPlayErrorCode.NOT_CONFIGURED,
            "Protected FairPlay playback is not configured for this account.",
        )
        if (track.video) throw FairPlayException(
            FairPlayErrorCode.UNSUPPORTED_KEY_SYSTEM,
            "Protected video playback is not supported by this build.",
        )
        if (track.live) throw FairPlayException(
            FairPlayErrorCode.UNSUPPORTED_KEY_SYSTEM,
            "Live radio FairPlay playback is not supported by this build.",
        )

        // Prefer FairPlay Streaming enhanced HLS (ALAC Lossless / Hi-Res / Dolby Atmos / Dolby Audio).
        try {
            val prepared = hls.prepareStream(client, track, variant)
            if (prepared != null) {
                val prefix = makePrefix(track.id)
                val useWavStream = prepared.isAlac && !hasNativeAlacDecoder
                val session = HlsStreamSession(
                    key = key,
                    accountId = client.accountId,
                    trackId = track.id,
                    prefix = prefix,
                    prepared = prepared,
                    hls = hls,
                    loopback = loopback,
                    streamAsWav = useWavStream,
                    maxCacheBytes = maxSegmentCacheBytes,
                )
                session.register()
                return session
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            amLogError("AppleMusicStreamServer HLS failed, falling back to Classic for ${track.id}: ${e::class.simpleName}: ${e.message}")
        }

        // Fall back to Classic FairPlay `.m4p` via RandomAccessReader over HTTP Range.
        val dispatch = try {
            port.dispatch(track.id, client.accountId)
        } catch (e: NoClassicAssetsException) {
            throw FairPlayException(
                FairPlayErrorCode.NOT_CONFIGURED,
                "This track is offered only as a FairPlay Streaming HLS rendition; no Classic asset was returned.",
                cause = e,
            )
        }
        val audio = dispatch.Assets().filter { it.isAudio() && it.url.isNotBlank() && it.hasKeyMaterial() }
        if (audio.isEmpty()) throw FairPlayException(
            FairPlayErrorCode.NOT_CONFIGURED,
            "This track has no decryptable FairPlay Classic audio asset.",
        )
        val quality = variant?.format?.quality
        val ordered: List<ClassicAsset> = if (quality == Quality.EFFICIENT) {
            audio.sortedWith(
                compareBy<ClassicAsset> { it.bitRate().takeIf { b -> b > 0 } ?: Int.MAX_VALUE }
                    .thenByDescending { it.fileSize },
            )
        } else {
            audio.sortedWith(
                compareByDescending<ClassicAsset> { it.bitRate() }
                    .thenByDescending { it.fileSize }
                    .thenBy { it.flavor },
            )
        }
        var lastError: Throwable? = null
        for (asset in ordered) {
            try {
                if (!asset.url.startsWith("https://", ignoreCase = true)) {
                    throw ClassicException("classic: media URL is not HTTPS")
                }
                val keys = dispatch.deriveKeys(asset)
                val audioKey = keys["audio"] ?: throw ClassicException("classic asset is missing its audio track key")
                val cdnHeaders = dispatch.CDNHeaders()
                val fileSize = resolveRemoteSize(asset, cdnHeaders)
                val rangeSource = HttpRangeSource(http, asset.url, cdnHeaders)
                val reader = openRandomAccess(
                    src = rangeSource,
                    fileSize = fileSize,
                    keysByTrack = mapOf("audio" to TrackKey(audioKey.key.copyOf(), audioKey.iv.copyOf())),
                    opts = RandomAccessOptions(
                        initialProbeBytes = 256L * 1024L,
                        blockSize = CLASSIC_BLOCK_SIZE,
                        maxCachedBlocks = CLASSIC_MAX_CACHED_BLOCKS,
                    ),
                )
                val prefix = makePrefix(track.id)
                val session = ClassicStreamSession(
                    key = key,
                    accountId = client.accountId,
                    trackId = track.id,
                    prefix = prefix,
                    reader = reader,
                    loopback = loopback,
                )
                session.register()
                return session
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw FairPlayException(
            FairPlayErrorCode.INVALID_REQUEST,
            "Unable to stream a FairPlay Classic rendition for track ${track.id}: ${lastError?.message ?: "no usable asset"}",
            cause = lastError,
        )
    }

    private suspend fun resolveRemoteSize(asset: ClassicAsset, headers: Map<String, String>): Long {
        if (asset.fileSize > 0L) return asset.fileSize
        // Probe with Range: bytes=0-0 to obtain Content-Range total without downloading the file.
        val req = AmRequest(
            method = "GET",
            url = asset.url,
            headers = headers + ("Range" to "bytes=0-0"),
            options = RequestOptions(
                followRedirects = true,
                timeoutMs = 15_000L,
                connectTimeoutMs = 10_000L,
                sign = false,
                includeCookies = false,
                redactLogs = true,
            ),
        )
        val resp = http.executeStream(req)
        try {
            val cr = resp.header("Content-Range")
            val total = cr?.substringAfter('/', "")?.trim()?.toLongOrNull()
            if (total != null && total > 0L) return total
            val cl = resp.header("Content-Length")?.toLongOrNull()
            if (resp.statusCode == 200 && cl != null && cl > 0L) return cl
            throw ClassicException("classic: unable to determine remote media size (HTTP ${resp.statusCode})")
        } finally {
            resp.close()
        }
    }

    /** Range-backed reader for Classic `.m4p` containers. Fetches only the requested byte span. */
    private class HttpRangeSource(
        private val http: AmHttpClient,
        private val url: String,
        private val baseHeaders: Map<String, String>,
    ) : RangeSource {
        override fun readRange(offset: Long, length: Long): ByteArray {
            if (length <= 0L) return ByteArray(0)
            val end = offset + length - 1L
            return runBlocking {
                val req = AmRequest(
                    method = "GET",
                    url = url,
                    headers = baseHeaders + ("Range" to "bytes=$offset-$end"),
                    options = RequestOptions(
                        followRedirects = true,
                        timeoutMs = 30_000L,
                        connectTimeoutMs = 15_000L,
                        sign = false,
                        includeCookies = false,
                        redactLogs = true,
                    ),
                )
                val resp = http.executeStream(req)
                try {
                    if (resp.statusCode == 416) throw AmEOFException("EOF at $offset")
                    if (resp.statusCode !in 200..299) {
                        throw ClassicException("classic: CDN HTTP ${resp.statusCode}")
                    }
                    resp.readBounded(length.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() + 1024)
                } finally {
                    resp.close()
                }
            }
        }
    }

    /**
     * Serves a decrypted enhanced HLS rendition over loopback.
     * Supports both clear VOD HLS v7 (`/index.m3u8` + `/init.mp4` + `/seg/<i>.m4s`) and
     * incremental RIFF/WAVE streaming (`/audio.wav`) for Android devices without native ALAC.
     */
    private class HlsStreamSession(
        override val key: String,
        override val accountId: String,
        override val trackId: String,
        override val prefix: String,
        private val prepared: HlsLosslessMaterializer.PreparedHlsStream,
        private val hls: HlsLosslessMaterializer,
        private val loopback: LoopbackStreamServer,
        private val streamAsWav: Boolean,
        private val maxCacheBytes: Long,
    ) : StreamSession {
        private val cacheLock = AmLock()
        private val segCache = LinkedHashMap<Int, ByteArray>() // bounded LRU
        private var cachedBytes = 0L
        private var baseUrl = ""
        override var entryUrl = ""
            private set

        fun register() {
            baseUrl = loopback.registerPrefix(
                HelperPrefixEntry(prefix = prefix, openSubpath = ::serve),
            )
            entryUrl = if (streamAsWav) "$baseUrl/audio.wav" else "$baseUrl/index.m3u8"
        }

        private fun buildClearPlaylist(): ByteArray {
            val pl = prepared.playlist
            val text = buildString {
                append("#EXTM3U\n")
                append("#EXT-X-VERSION:7\n")
                append("#EXT-X-TARGETDURATION:").append(pl.targetDurationSec.coerceAtLeast(1)).append('\n')
                append("#EXT-X-PLAYLIST-TYPE:VOD\n")
                append("#EXT-X-MEDIA-SEQUENCE:0\n")
                append("#EXT-X-MAP:URI=\"").append(baseUrl).append("/init.mp4\"\n")
                for (i in pl.segments.indices) {
                    val dur = pl.segments[i].durationSec.takeIf { it > 0.0 } ?: pl.targetDurationSec.toDouble().coerceAtLeast(1.0)
                    append("#EXTINF:").append(formatDuration(dur)).append(",\n")
                    append(baseUrl).append("/seg/").append(i).append(".m4s\n")
                }
                append("#EXT-X-ENDLIST\n")
            }
            return text.encodeToByteArray()
        }

        private fun formatDuration(sec: Double): String {
            val milli = (sec * 1000.0).roundToLong().coerceAtLeast(1L)
            val whole = milli / 1000L
            val frac = (milli % 1000L).toString().padStart(3, '0')
            return "$whole.$frac"
        }

        override suspend fun preloadHead(maxBytes: Long) {
            if (maxBytes <= 0L || prepared.playlist.segments.isEmpty()) return
            // Cache only the opening portion: segment 0, plus segment 1 if seg 0 is tiny (< 1 MiB).
            val first = loadClearSegment(0)
            if (first.size.toLong() < 1L * 1024 * 1024 && prepared.playlist.segments.size > 1) {
                val second = loadClearSegment(1)
                if (first.size.toLong() + second.size.toLong() > maxBytes) {
                    removeSegmentFromCache(1)
                }
            } else if (first.size.toLong() > maxBytes) {
                // Keep head prefetch bounded even for unusually huge single-segment playlists.
                removeSegmentFromCache(0)
            }
        }

        private fun removeSegmentFromCache(index: Int) {
            amSynchronized(cacheLock) {
                segCache.remove(index)?.let { cachedBytes -= it.size.toLong() }
            }
        }

        private suspend fun loadClearSegment(index: Int): ByteArray {
            amSynchronized(cacheLock) {
                segCache.remove(index)?.let { hit ->
                    segCache[index] = hit
                    return hit
                }
            }
            val data = hls.fetchAndDecryptSegment(prepared, index)
            if (data.size.toLong() <= maxCacheBytes) {
                amSynchronized(cacheLock) {
                    segCache.remove(index)?.let { cachedBytes -= it.size.toLong() }
                    segCache[index] = data
                    cachedBytes += data.size.toLong()
                    while (segCache.size > MAX_CACHED_SEGMENTS || cachedBytes > maxCacheBytes) {
                        val eldestKey = segCache.keys.firstOrNull() ?: break
                        segCache.remove(eldestKey)?.let { cachedBytes -= it.size.toLong() }
                    }
                }
            }
            return data
        }

        private fun serve(subPath: String, method: String, rangeHeader: String?): HelperStreamBody? {
            return when {
                subPath == "index.m3u8" -> {
                    val bytes = buildClearPlaylist()
                    serveBytes(bytes, "application/vnd.apple.mpegurl", rangeHeader)
                }
                subPath == "init.mp4" -> {
                    serveBytes(prepared.parsedInit.clearInit, "audio/mp4", rangeHeader)
                }
                subPath.startsWith("seg/") && subPath.endsWith(".m4s") -> {
                    val idx = subPath.removePrefix("seg/").removeSuffix(".m4s").toIntOrNull() ?: return null
                    if (idx !in prepared.playlist.segments.indices) return null
                    if (method == "HEAD") {
                        return HelperStreamBody(
                            input = AmByteArrayInputStream(ByteArray(0)),
                            contentLength = -1L,
                            statusCode = 200,
                            contentType = "audio/mp4",
                        )
                    }
                    val bytes = runBlocking { loadClearSegment(idx) }
                    serveBytes(bytes, "audio/mp4", rangeHeader)
                }
                subPath == "audio.wav" && streamAsWav -> {
                    if (method == "HEAD") {
                        return HelperStreamBody(
                            input = AmByteArrayInputStream(ByteArray(0)),
                            contentLength = -1L,
                            statusCode = 200,
                            contentType = "audio/wav",
                            acceptRanges = false,
                        )
                    }
                    HelperStreamBody(
                        input = SegmentWavInputStream(this),
                        contentLength = -1L,
                        statusCode = 200,
                        contentType = "audio/wav",
                        acceptRanges = false,
                    )
                }
                else -> null
            }
        }

        override fun clearMemory() {
            amSynchronized(cacheLock) {
                segCache.clear()
                cachedBytes = 0L
            }
        }

        /**
         * Streams clear ALAC fragments one segment at a time as RIFF/WAVE PCM so peak RAM stays
         * bounded to roughly one segment (~2–4 MiB) on Android devices lacking native `audio/alac`.
         */
        private class SegmentWavInputStream(
            private val session: HlsStreamSession,
        ) : AmInputStream() {
            private val decoder = AlacFragmentWavDecoder(session.prepared.parsedInit.clearInit)
            private var currentBuf: ByteArray = decoder.streamingHeader()
            private var pos = 0
            private var nextSeg = 0
            private val segCount = session.prepared.playlist.segments.size
            private var closed = false

            private fun refill(): Boolean {
                while (pos >= currentBuf.size) {
                    if (closed || nextSeg >= segCount) return false
                    val segIdx = nextSeg++
                    val clearFrag = runBlocking { session.loadClearSegment(segIdx) }
                    val out = AmByteArrayOutputStream(clearFrag.size * 2)
                    decoder.decodeFragment(clearFrag) { pcm, len -> out.write(pcm, 0, len) }
                    // Release consumed segment promptly once decoded to keep memory flat.
                    if (segIdx > 0) session.removeSegmentFromCache(segIdx - 1)
                    currentBuf = out.toByteArray()
                    pos = 0
                }
                return true
            }

            override fun read(): Int {
                if (!refill()) return -1
                return currentBuf[pos++].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len <= 0) return 0
                if (!refill()) return -1
                val avail = minOf(len, currentBuf.size - pos)
                currentBuf.copyInto(b, off, pos, pos + avail)
                pos += avail
                return avail
            }

            override fun close() {
                closed = true
                currentBuf = ByteArray(0)
                pos = 0
            }
        }
    }

    /**
     * Serves a decrypted Classic `.m4p` container over loopback using [RandomAccessReader].
     * Full HTTP Range / 206 support with a bounded 2 MiB block cache.
     */
    private class ClassicStreamSession(
        override val key: String,
        override val accountId: String,
        override val trackId: String,
        override val prefix: String,
        private val reader: RandomAccessReader,
        private val loopback: LoopbackStreamServer,
    ) : StreamSession {
        override var entryUrl = ""
            private set

        fun register() {
            val base = loopback.registerPrefix(
                HelperPrefixEntry(prefix = prefix, openSubpath = ::serve),
            )
            entryUrl = "$base/audio.m4a"
        }

        override suspend fun preloadHead(maxBytes: Long) {
            val total = reader.size()
            if (total <= 0L || maxBytes <= 0L) return
            val target = minOf(total, minOf(CLASSIC_HEAD_PREFETCH_BYTES, maxBytes)).toInt()
            val scratch = ByteArray(minOf(target, 64 * 1024))
            var offset = 0L
            while (offset < target) {
                val want = minOf(scratch.size.toLong(), target - offset).toInt()
                val buf = if (want == scratch.size) scratch else ByteArray(want)
                val n = reader.readAt(buf, offset)
                if (n <= 0) break
                offset += n
            }
        }

        private fun serve(subPath: String, method: String, rangeHeader: String?): HelperStreamBody? {
            if (subPath != "audio.m4a") return null
            val total = reader.size()
            val isPartial = !rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=", ignoreCase = true)
            val (rawStart, rawEnd) = LoopbackStreamServer.parseRange(rangeHeader, total)
            if (total <= 0L) {
                return HelperStreamBody(
                    input = AmByteArrayInputStream(ByteArray(0)),
                    contentLength = 0L,
                    statusCode = 200,
                    contentType = "audio/mp4",
                )
            }
            if (rawStart >= total) {
                return HelperStreamBody(
                    input = AmByteArrayInputStream(ByteArray(0)),
                    contentLength = 0L,
                    statusCode = 416,
                    contentRange = "bytes */$total",
                    contentType = "audio/mp4",
                )
            }
            val end = (rawEnd ?: (total - 1L)).coerceIn(rawStart, total - 1L)
            val len = end - rawStart + 1L
            val input: AmInputStream = if (method == "HEAD") {
                AmByteArrayInputStream(ByteArray(0))
            } else {
                RandomAccessInputStream(reader, rawStart, len)
            }
            return HelperStreamBody(
                input = input,
                contentLength = len,
                statusCode = if (isPartial) 206 else 200,
                contentRange = if (isPartial) "bytes $rawStart-$end/$total" else null,
                contentType = "audio/mp4",
            )
        }

        override fun clearMemory() {
            // RandomAccessReader cache is bounded (<= 2 MiB) and released when the session is dropped.
        }

        private class RandomAccessInputStream(
            private val reader: RandomAccessReader,
            startOffset: Long,
            private var remaining: Long,
        ) : AmInputStream() {
            private var pos = startOffset

            override fun read(): Int {
                if (remaining <= 0L) return -1
                val one = ByteArray(1)
                val n = reader.readAt(one, pos)
                if (n <= 0) return -1
                pos += n
                remaining -= n
                return one[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0L || len <= 0) return if (remaining <= 0L) -1 else 0
                val want = minOf(len.toLong(), remaining).toInt()
                val tmp = if (off == 0 && want == b.size) b else ByteArray(want)
                val n = reader.readAt(tmp, pos)
                if (n <= 0) return -1
                if (tmp !== b) tmp.copyInto(b, off, 0, n)
                pos += n
                remaining -= n
                return n
            }
        }
    }

    companion object {
        internal const val DEFAULT_MAX_SESSIONS = 3
        internal const val DEFAULT_HEAD_PREFETCH_BYTES = 4L * 1024 * 1024 // 4 MiB max head cache
        internal const val DEFAULT_SEGMENT_CACHE_BYTES = 8L * 1024 * 1024 // 8 MiB per stream max
        private const val MAX_CACHED_SEGMENTS = 2
        private const val CLASSIC_BLOCK_SIZE = 256L * 1024L
        private const val CLASSIC_MAX_CACHED_BLOCKS = 8 // 2 MiB max per Classic stream
        private const val CLASSIC_HEAD_PREFETCH_BYTES = 512L * 1024L

        private fun serveBytes(bytes: ByteArray, contentType: String, rangeHeader: String?): HelperStreamBody {
            val total = bytes.size.toLong()
            val isPartial = !rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=", ignoreCase = true)
            val (start, endOpt) = LoopbackStreamServer.parseRange(rangeHeader, total)
            if (isPartial && total > 0L && start >= total) {
                return HelperStreamBody(
                    input = AmByteArrayInputStream(ByteArray(0)),
                    contentLength = 0L,
                    statusCode = 416,
                    contentRange = "bytes */$total",
                    contentType = contentType,
                )
            }
            val safeStart = start.coerceIn(0L, total).toInt()
            val safeEnd = (endOpt ?: (total - 1L)).coerceIn(safeStart.toLong(), (total - 1L).coerceAtLeast(0L)).toInt()
            val slice = if (bytes.isEmpty() || !isPartial) bytes else bytes.copyOfRange(safeStart, safeEnd + 1)
            val range = if (isPartial && bytes.isNotEmpty()) "bytes $safeStart-$safeEnd/$total" else null
            return HelperStreamBody(
                input = AmByteArrayInputStream(slice),
                contentLength = slice.size.toLong(),
                statusCode = if (isPartial && bytes.isNotEmpty()) 206 else 200,
                contentRange = range,
                contentType = contentType,
            )
        }
    }
}
