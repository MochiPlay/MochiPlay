package dev.mochiplay.provider.applemusic

import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmHttpException
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.KtorAmHttpClient
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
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
    private class Session(override val prefix: String, override val streamFormat: AudioFormat? = null) : AppleStreamSession {
        override val entryUrl = "memory:$prefix"
        override var reusable = true
        override suspend fun preloadHead(maxBytes: Long) = Unit
        override fun clearMemory() = Unit
    }

    private fun variant(quality: Quality) = AudioVariant("default", AudioFormat(quality, spatial = Spatial.STEREO))

    @Test
    fun coldReturnToLosslessReopensThePlaylistAfterTransientFailure() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val hits = AtomicInteger()
        val denied = AtomicInteger()
        val http = KtorAmHttpClient()
        val pool = AppleStreamSessions(3) {}
        val hls = HlsLosslessMaterializer(http, AmFile("."), decodeAlacToWav = false)
        val requested = variant(Quality.HI_RES)
        server.createContext("/") { exchange ->
            exchange.use {
                val song = it.requestURI.path
                val status = when {
                    song == "/A" && hits.incrementAndGet() == 2 -> 503
                    song == "/denied" -> { denied.incrementAndGet(); 403 }
                    else -> 200
                }
                val hz = if (song == "/A") 44100 else 96000
                val bytes = "#EXTM3U\n#EXT-X-STREAM-INF:CODECS=\"alac\",SAMPLE-RATE=$hz\ntrack.m3u8\n".encodeToByteArray()
                it.sendResponseHeaders(status, bytes.size.toLong())
                it.responseBody.write(bytes)
            }
        }
        server.start()
        suspend fun select(song: String): Quality? {
            pool.releaseMatching { it.trackId != song }
            val key = AppleStreamKey("account", song, requested)
            val url = "http://127.0.0.1:${server.address.port}/$song"
            return pool.getOrPrepare(key, forPlayback = true) {
                val selected = prepareOnlineHls(requested) {
                    hls.selectStreamingAlac(hls.fetchPlaylist(url, "master"), url, Quality.HI_RES)
                } ?: error("Unexpected AAC fallback")
                Session(song, selected.streamFormat)
            }.streamFormat?.quality
        }
        try {
            assertEquals(Quality.LOSSLESS, select("A"))
            assertEquals(Quality.HI_RES, select("B"))
            assertEquals(Quality.LOSSLESS, select("A"))
            assertEquals(3, hits.get())
            val error = assertFailsWith<AppleLosslessUnavailable> { select("denied") }
            assertEquals(403, generateSequence<Throwable>(error) { it.cause }.filterIsInstance<AmHttpException>().first().statusCode)
            assertEquals(1, denied.get())
        } finally {
            pool.close()
            http.close()
            server.stop(0)
        }
    }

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
    fun prefetchedFallbackPlaysOnceAndReselectionRechecksTheTrack() = runBlocking {
        val pool = AppleStreamSessions(3) {}
        try {
            for (tier in listOf(Quality.LOSSLESS, Quality.HIGH)) {
                val key = AppleStreamKey("account", "song-$tier", variant(Quality.HI_RES))
                val fallback = Session("fallback", AudioFormat(tier))
                pool.getOrPrepare(key) { fallback }
                assertSame(fallback, pool.getOrPrepare(key, forPlayback = true) { error("Lost prefetch") })
                val refreshed = Session("hi-res", AudioFormat(Quality.HI_RES))
                assertSame(refreshed, pool.getOrPrepare(key, forPlayback = true) { refreshed })
                assertSame(refreshed, pool.getOrPrepare(key, forPlayback = true) { error("Lost Hi-Res") })
            }
        } finally {
            pool.close()
        }
    }

    @Test
    fun onlyExplicitLossyStereoConfirmsAacWhenThereIsNoMaster() {
        fun checkSong(attrs: String) = catalogOffersOnlyLossyStereo(
            kotlinx.serialization.json.Json.parseToJsonElement(attrs) as kotlinx.serialization.json.JsonObject
        )
        assertEquals(true, checkSong("""{"audioVariants":["lossy-stereo"]}"""))
        assertEquals(false, checkSong("""{"audioVariants":["lossy-stereo","lossless"]}"""))
        assertEquals(false, checkSong("""{"audioTraits":["hi-res-lossless"],"audioVariants":["lossy-stereo"]}"""))
        assertEquals(false, checkSong("{}"))
    }

    @Test
    fun hiResPrefersTheBestAlacAndOnlyFallsBackToConfirmedAac() = runBlocking {
        val http = object : AmHttpClient {
            override suspend fun execute(request: AmRequest): AmResponse = error("Unexpected network call")
        }
        val selector = HlsLosslessMaterializer(http, AmFile("."), decodeAlacToWav = false)
        val base = "https://example.org/master.m3u8"
        fun alac(rate: Int) = "#EXT-X-STREAM-INF:CODECS=\"alac\",AUDIO=\"audio-alac-stereo-$rate-24\"\n$rate.m3u8\n"
        val cd = alac(48_000)
        val hi = alac(96_000)
        val conflict = hi.replace("\"alac\"", "\"mp4a.40.2\"")
        assertNull(prepareOnlineHls(variant(Quality.HI_RES)) { selector.selectStreamingAlac(conflict, base, Quality.HI_RES) })
        val aac = "#EXT-X-STREAM-INF:CODECS=\"mp4a.40.2\",BANDWIDTH=256000\naac.m3u8\n"
        for (tier in listOf(Quality.HI_RES, Quality.LOSSLESS)) {
            assertNull(prepareOnlineHls(variant(tier)) { selector.selectStreamingAlac(aac, base, tier) })
            assertFailsWith<AppleLosslessUnavailable> {
                prepareOnlineHls(variant(tier)) { selector.selectStreamingAlac("#EXTM3U\n", base, tier) }
            }
        }
        val fallback = selector.selectStreamingAlac(aac + alac(44_100) + cd, base, Quality.HI_RES)!!
        assertEquals("https://example.org/48000.m3u8", fallback.uri)
        assertEquals(Quality.LOSSLESS, fallback.streamFormat.quality)
        assertEquals(48_000, fallback.streamFormat.sampleRate)
        assertEquals(24, fallback.streamFormat.bitDepth)
        val shortRate = cd.replace("48000-24", "44.1-24")
        assertEquals(44_100, selector.selectStreamingAlac(shortRate, base, Quality.HI_RES)?.sampleRate)
        assertEquals(96_000, selector.selectStreamingAlac(cd + alac(96), base, Quality.HI_RES)?.sampleRate)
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
