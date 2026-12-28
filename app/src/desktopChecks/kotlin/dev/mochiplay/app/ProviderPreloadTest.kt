package dev.mochiplay.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import dev.mochiplay.i18n.I18n
import dev.mochiplay.provider.*
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

class ProviderPreloadTest {
    @Test
    fun managedPlaybackNeedsNeitherFileResolutionNorMixingToPreload() = runBlocking {
        I18n.useLanguage("zh-CN")
        val dir = Files.createTempDirectory("mochi-preload").toFile()
        val variant = AudioVariant("high", AudioFormat(quality = Quality.HIGH))
        val tracks = (1..3).map { Track(MediaRef("managed", "$it"), "$it", "artist", "album", variants = listOf(variant)) }
        val calls = CopyOnWriteArrayList<String>()
        val session = object : PlaybackSession {
            override val state = MutableStateFlow(PlaybackState())
            override var onTransport: (Transport) -> Unit = {}
            override fun load(request: PlayRequest) { state.value = PlaybackState(request.track.ref, playing = true) }
            override fun stop() { state.value = PlaybackState() }
            override fun release() = stop()
            override fun play() = Unit
            override fun pause() = Unit
            override fun seek(positionMs: Long) = Unit
            override fun volume(value: Float) = Unit
        }
        val service = object : PlaybackService {
            override val session = session
            override suspend fun resolve(track: Track, variant: AudioVariant?): PlayTarget {
                calls += "resolve:${track.id}"
                return PlayTarget.Managed(track.id)
            }
            override suspend fun preload(track: Track, variant: AudioVariant?) {
                calls += "preload:${track.id}:${variant?.id}"
                try { awaitCancellation() } finally { calls += "cancel:${track.id}" }
            }
            override fun releasePrefetch(keepTrackIds: Set<String>) { calls += "keep:${keepTrackIds.joinToString()}" }
        }
        val provider = object : MusicProvider {
            override val id = "managed"
            override val name = id
            override val version = "1"
            override val playback = service
            override val state = MutableStateFlow(SourceState(Capabilities(setOf(Action.PLAY, Action.QUALITY, Action.REORDER_QUEUE, Action.SKIP))))
            override fun terms(region: String, locale: String) = TermsBundle(version, name, name, name, "2026-01-01")
        }
        val platform = object : Platform {
            override val player = session
            override val filesDir = dir.absolutePath
            override fun pickMusic(directory: Boolean, onPicked: (List<ImportedFile>) -> Unit) = Unit
            override fun share(text: String) = Unit
            override fun openLink(url: String) = Unit
            override fun selectOutput() = Unit
            @Composable override fun Video(modifier: Modifier) = Unit
        }
        suspend fun expect(event: String) {
            val seen = withTimeoutOrNull(5000) {
                while (calls.lastOrNull() != event) {
                    Snapshot.sendApplyNotifications()
                    delay(10)
                }
                true
            }
            assertTrue(seen == true, "Expected $event, got $calls")
        }
        try {
            withContext(Dispatchers.Main) {
                val store = AppStore(platform, provider)
                try {
                    store.accept()
                    assertFalse(store.canCrossfade)
                    store.play(tracks.first(), tracks)
                    expect("preload:2:high")
                    store.move(2, 1)
                    expect("preload:3:high")
                    assertTrue("cancel:2" in calls)
                    store.setPreloadNext(false)
                    expect("keep:1")
                    assertTrue("cancel:3" in calls)
                    assertEquals(listOf("resolve:1"), calls.filter { it.startsWith("resolve:") })
                    store.setPreloadNext(true)
                    expect("preload:3:high")
                    store.next()
                    expect("preload:2:high")
                    assertTrue("keep:3" in calls)
                } finally { store.close() }
                assertEquals("keep:", calls.last { it.startsWith("keep:") })
            }
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun crossfadeKeepsOutgoingTrackAliveUntilTransitionFinishes() = runBlocking {
        I18n.useLanguage("zh-CN")
        val dir = Files.createTempDirectory("mochi-crossfade-keep").toFile()
        val variant = AudioVariant("lossless", AudioFormat(quality = Quality.LOSSLESS))
        val tracks = (1..3).map {
            Track(MediaRef("apple", "$it"), "Song $it", "artist", "album", durationMs = 60_000, variants = listOf(variant))
        }
        val kept = CopyOnWriteArrayList<Set<String>>()
        val fading = MutableStateFlow<MediaRef?>(null)
        val session = object : CrossfadePlayback {
            override val state = MutableStateFlow(PlaybackState())
            override val outgoingRef = fading
            override var onTransport: (Transport) -> Unit = {}
            override fun load(request: PlayRequest) {
                fading.value = null
                state.value = PlaybackState(request.track.ref, positionMs = 0, durationMs = 60_000, playing = true)
            }
            override fun crossfade(request: PlayRequest, durationMs: Long) {
                fading.value = state.value.ref
                state.value = PlaybackState(request.track.ref, positionMs = 0, durationMs = 60_000, playing = true)
            }
            override fun finishTransition() {
                fading.value = null
            }
            override suspend fun warmStart(target: PlayTarget.File) = Unit
            override fun stop() {
                fading.value = null
                state.value = PlaybackState()
            }
            override fun release() = stop()
            override fun play() = Unit
            override fun pause() = Unit
            override fun seek(positionMs: Long) = Unit
            override fun volume(value: Float) = Unit
        }
        val service = object : PlaybackService {
            override val session = session
            override suspend fun resolve(track: Track, variant: AudioVariant?): PlayTarget =
                PlayTarget.File("http://127.0.0.1:1/stream/${track.id}/index.m3u8")
            override fun releasePrefetch(keepTrackIds: Set<String>) {
                kept += keepTrackIds
            }
        }
        val provider = object : MusicProvider {
            override val id = "apple"
            override val name = id
            override val version = "1"
            override val playback = service
            override val state = MutableStateFlow(
                SourceState(Capabilities(setOf(Action.PLAY, Action.QUALITY, Action.SKIP, Action.CROSSFADE))),
            )
            override fun terms(region: String, locale: String) = TermsBundle(version, name, name, name, "2026-01-01")
        }
        val platform = object : Platform {
            override val player = session
            override val filesDir = dir.absolutePath
            override fun pickMusic(directory: Boolean, onPicked: (List<ImportedFile>) -> Unit) = Unit
            override fun share(text: String) = Unit
            override fun openLink(url: String) = Unit
            override fun selectOutput() = Unit
            @Composable override fun Video(modifier: Modifier) = Unit
        }
        suspend fun awaitKept(expected: Set<String>) {
            val ok = withTimeoutOrNull(5000) {
                while (kept.lastOrNull() != expected) {
                    Snapshot.sendApplyNotifications()
                    delay(10)
                }
                true
            }
            assertTrue(ok == true, "Expected keep=$expected, got $kept")
        }
        try {
            withContext(Dispatchers.Main) {
                val store = AppStore(platform, provider)
                try {
                    store.accept()
                    assertTrue(store.canCrossfade)
                    store.setCrossfadeEnabled(true)
                    store.play(tracks[0], tracks)
                    val started = withTimeoutOrNull(5000) {
                        while (!session.state.value.playing || session.state.value.ref != tracks[0].ref) delay(10)
                        true
                    }
                    assertTrue(started == true, "Track 1 never started playing")
                    awaitKept(setOf("1"))
                    kept.clear()

                    // Trigger crossfade 1 -> 2; track 1 must remain pinned while outgoing.
                    store.next()
                    val crossed = withTimeoutOrNull(5000) {
                        while (session.outgoingRef.value != tracks[0].ref) delay(10)
                        true
                    }
                    assertTrue(crossed == true, "Crossfade did not start; outgoing=${session.outgoingRef.value}")
                    awaitKept(setOf("2", "1"))
                    assertTrue(kept.none { it == setOf("2") }, "Outgoing track 1 was evicted mid-crossfade: $kept")

                    // Once transition finishes, outgoing track 1 is released.
                    session.finishTransition()
                    awaitKept(setOf("2"))
                } finally { store.close() }
            }
        } finally { dir.deleteRecursively() }
    }
}
