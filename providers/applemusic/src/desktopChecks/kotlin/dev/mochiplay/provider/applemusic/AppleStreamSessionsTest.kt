package dev.mochiplay.provider.applemusic

import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.AmResponse
import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.AudioVariant
import dev.mochiplay.provider.Quality
import dev.mochiplay.provider.Spatial
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

class AppleStreamSessionsTest {
    private class Session(override val prefix: String) : AppleStreamSession {
        override val entryUrl = "memory:$prefix"
        override var reusable = true
        override suspend fun preloadHead(maxBytes: Long) = Unit
        override fun clearMemory() = Unit
    }

    private fun variant(quality: Quality) = AudioVariant("default", AudioFormat(quality, spatial = Spatial.STEREO))

    @Test
    fun failedLosslessPreparationCannotCacheAacOrBlockImmediateRetry() = runBlocking {
        val pool = AppleStreamSessions(3) {}
        val aac = Session("aac")
        try {
            val high = AppleStreamKey("account", "song", variant(Quality.HIGH))
            pool.getOrPrepare(high) { aac }
            for (quality in listOf(Quality.LOSSLESS, Quality.HI_RES)) {
                val requested = variant(quality)
                val key = AppleStreamKey("account", "song", requested)
                val failure = IllegalArgumentException("temporary network failure")
                for (cause in listOf(null, failure)) {
                    val error = assertFailsWith<AppleLosslessUnavailable> {
                        pool.getOrPrepare(key) {
                            prepareOnlineHls<Session>(requested) {
                                if (cause != null) throw cause
                                null
                            } ?: aac
                        }
                    }
                    // Coroutine stack recovery may wrap the original exception in a copy.
                    val source = generateSequence<Throwable>(error) { it.cause }
                        .firstOrNull { it !is AppleLosslessUnavailable }
                    assertSame(cause, source)
                }
                val alac = Session(quality.name)
                assertSame(alac, pool.getOrPrepare(key) { prepareOnlineHls(requested) { alac } ?: aac })
                assertSame(alac, pool.getOrPrepare(key) { error("Should reuse the successful session") })
            }
            assertSame(aac, pool.getOrPrepare(high) { error("AAC was evicted by a failed request") })
        } finally {
            pool.close()
        }
    }

    @Test
    fun explicitAacSkipsHlsWhileSpatialAndAutomaticSelectionRemainAvailable() = runBlocking {
        for (quality in listOf(Quality.HIGH, Quality.EFFICIENT)) {
            assertNull(prepareOnlineHls<String>(variant(quality)) { "unexpected HLS" })
        }
        val atmos = AudioVariant("atmos", AudioFormat(Quality.HIGH, spatial = Spatial.ATMOS))
        assertEquals("spatial", prepareOnlineHls(atmos) { "spatial" })
        assertEquals("auto", prepareOnlineHls(null) { "auto" })
        assertNull(prepareOnlineHls<String>(null) { null })
        assertFailsWith<CancellationException> {
            prepareOnlineHls<String>(variant(Quality.HI_RES)) { throw CancellationException() }
        }
        Unit
    }

    @Test
    fun onlineSelectionRequiresTheRequestedSampleRateTier() {
        val http = object : AmHttpClient {
            override suspend fun execute(request: AmRequest): AmResponse = error("Unexpected network call")
        }
        val selector = HlsLosslessMaterializer(http, AmFile("."), decodeAlacToWav = false)
        val base = "https://example.org/master.m3u8"
        fun alac(rate: Int) = "#EXT-X-STREAM-INF:CODECS=\"alac\",AUDIO=\"audio-alac-stereo-$rate-24\"\n$rate.m3u8\n"
        val cd = alac(48_000)
        val hi = alac(96_000)
        assertNull(selector.selectStreamingAlac(hi.replace("\"alac\"", "\"mp4a.40.2\""), base, Quality.HI_RES))
        assertNull(selector.selectStreamingAlac(cd, base, Quality.HI_RES))
        assertNull(selector.selectStreamingAlac(hi, base, Quality.LOSSLESS))
        assertEquals(48_000, selector.selectStreamingAlac(cd + hi, base, Quality.LOSSLESS)?.sampleRate)
        assertEquals(96_000, selector.selectStreamingAlac(cd + hi, base, Quality.HI_RES)?.sampleRate)
        assertEquals(48_000, selector.selectAlacFromMaster(cd, base, Quality.HI_RES)?.sampleRate)
    }

    @Test
    fun streamFormatReportsOnlyDeclaredAlacPrecision() {
        val http = object : AmHttpClient {
            override suspend fun execute(request: AmRequest): AmResponse = error("Unexpected network call")
        }
        val selector = HlsLosslessMaterializer(http, AmFile("."), decodeAlacToWav = false)
        fun format(attrs: String) = selector.selectStreamingAlac(
            "#EXT-X-STREAM-INF:CODECS=\"alac\",BANDWIDTH=2400000$attrs\nstream.m3u8\n",
            "https://example.org/master.m3u8", null,
        )!!.streamFormat
        val actual = format(",SAMPLE-RATE=96000,BIT-DEPTH=24")
        assertEquals("ALAC", actual.codec)
        assertEquals(Quality.HI_RES, actual.quality)
        assertEquals(96_000, actual.sampleRate)
        assertEquals(24, actual.bitDepth)
        assertNull(actual.bitrate)
        val unknown = format("")
        assertNull(unknown.sampleRate)
        assertNull(unknown.bitDepth)
    }

    @Test
    fun cancellingPreloadKeepsOverlappingPlaybackAndFailedSessionCanBeReplaced() = runBlocking {
        val released = CompletableDeferred<AppleStreamSession>()
        val pool = AppleStreamSessions(3) { released.complete(it) }
        val key = AppleStreamKey("account", "song", variant(Quality.LOSSLESS))
        val ready = CompletableDeferred<Session>()
        try {
            withTimeout(5_000) {
                val preload = launch(start = CoroutineStart.UNDISPATCHED) { pool.getOrPrepare(key) { ready.await() } }
                val playback = async(start = CoroutineStart.UNDISPATCHED) {
                    pool.getOrPrepare(key) { error("Duplicate preparation") }
                }
                preload.cancelAndJoin()
                val first = Session("first")
                ready.complete(first)
                assertSame(first, playback.await())
                first.reusable = false
                val fresh = Session("fresh")
                assertSame(fresh, pool.getOrPrepare(key) { fresh })
                assertSame(first, released.await())
            }
        } finally {
            pool.close()
        }
    }

    @Test
    fun cancelledLateResultCannotReplaceNewPlayback() = runBlocking {
        val released = CompletableDeferred<AppleStreamSession>()
        val pool = AppleStreamSessions(3) { released.complete(it) }
        val key = AppleStreamKey("account", "song", variant(Quality.HI_RES))
        val started = CompletableDeferred<Unit>()
        val late = CompletableDeferred<Session>()
        val stale = Session("stale")
        try {
            withTimeout(5_000) {
                val preload = launch {
                    pool.getOrPrepare(key) {
                        started.complete(Unit)
                        withContext(NonCancellable) { late.await() }
                    }
                }
                started.await()
                preload.cancelAndJoin()
                val current = Session("current")
                assertSame(current, pool.getOrPrepare(key) { current })
                late.complete(stale)
                assertSame(stale, released.await())
                assertSame(current, pool.getOrPrepare(key) { error("Lost the current session") })
            }
        } finally {
            late.complete(stale)
            pool.close()
        }
    }
}
