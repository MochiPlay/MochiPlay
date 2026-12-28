package dev.mochiplay.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.mochiplay.i18n.I18n
import dev.mochiplay.provider.*
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal class OutputFixture : Platform, PlaybackSession {
    val dir = Files.createTempDirectory("mochi-output").toFile()
    val aac = AudioVariant("high", AudioFormat(Quality.HIGH, "AAC"))
    val lossless = AudioVariant("lossless", AudioFormat(Quality.LOSSLESS, "ALAC", 44100, 16))
    val hires = AudioVariant("default", AudioFormat(Quality.HI_RES, "ALAC", 96000, 24, channels = 2))
    val tracks = (1..3).map {
        Track(MediaRef("music", "$it"), "Track $it", "Artist", "Album", durationMs = 160000,
            variants = listOf(hires, lossless, aac))
    }
    var failNext = false
    var resolvedFormat: AudioFormat? = null
    var last: PlayRequest? = null
    override val player get() = this
    override val outputModes = OutputMode.entries
    override val filesDir = dir.absolutePath
    override val canSelectOutput = true
    override fun selectOutput() = Unit
    override fun pickMusic(directory: Boolean, onPicked: (List<ImportedFile>) -> Unit) = Unit
    override fun share(text: String) = Unit
    override fun openLink(url: String) = Unit
    @Composable override fun Video(modifier: Modifier) = Unit
    override var onTransport: (Transport) -> Unit = {}
    override val state = MutableStateFlow(PlaybackState())
    override fun load(request: PlayRequest) {
        last = request
        state.value = PlaybackState(request.track.ref, request.startMs, request.track.durationMs,
            playing = request.autoplay, format = request.variant?.format, volume = state.value.volume,
            decoded = AudioFormat(codec = "PCM", sampleRate = request.variant?.format?.sampleRate, bitDepth = 32, channels = 2),
            decodedFloat = false,
            output = AudioFormat(codec = "PCM", sampleRate = 48000, bitDepth = 32, channels = 2),
            route = "USB Audio DAC", outputFloat = true, outputBackend = "WASAPI", outputExclusive = false)
    }
    override fun stop() { state.value = PlaybackState(volume = state.value.volume) }
    override fun release() = stop()
    override fun play() { state.value = state.value.copy(playing = true) }
    override fun pause() { state.value = state.value.copy(playing = false) }
    override fun seek(positionMs: Long) { state.value = state.value.copy(positionMs = positionMs) }
    override fun volume(value: Float) { state.value = state.value.copy(volume = value) }
    val provider = object : MusicProvider {
        override val id = "music"
        override val version = "1"
        override val name = id
        override val state = MutableStateFlow(SourceState(Capabilities(setOf(Action.PLAY, Action.QUALITY,
            Action.SEEK, Action.STREAM_FORMAT, Action.SKIP), selection = Selection.EXACT)))
        override fun terms(region: String, locale: String) = TermsBundle(version, name, name, name, "2026-01-01")
        override val playback = object : PlaybackService {
            override suspend fun resolve(track: Track, variant: AudioVariant?): PlayTarget {
                if (failNext) {
                    failNext = false
                    error("temporary failure")
                }
                resolvedFormat?.let { return PlayTarget.File("memory:${track.id}", streamFormat = it) }
                return PlayTarget.Managed(track.id)
            }
        }
    }
}

internal suspend fun AppStore.awaitPlayback(predicate: (PlaybackState) -> Boolean) = withTimeout(5000) {
    while (!predicate(playback)) delay(10)
}

class OutputModeTest {
    @Test fun losslessFallbackShowsThePlayingTierWithoutChangingHiResPreference() = runBlocking {
        I18n.useLanguage("zh-CN")
        withContext(Dispatchers.Main) {
            val f = OutputFixture()
            val store = AppStore(f, f.provider)
            try {
                store.accept()
                store.wifiQuality = Quality.HI_RES
                val fallback = f.lossless.format.copy(sampleRate = 48_000, bitDepth = 24)
                f.resolvedFormat = fallback
                store.play(f.tracks.first(), f.tracks)
                store.awaitPlayback { it.playing && it.format == fallback }
                assertEquals(f.lossless, store.chosen)
                assertEquals(Quality.HI_RES, store.wifiQuality)
                f.resolvedFormat = f.aac.format.copy(bitrate = 256_000)
                store.next()
                store.awaitPlayback { it.playing && it.ref == f.tracks[1].ref }
                assertEquals(f.aac, store.chosen)
                assertEquals("AAC", store.playback.format?.codec)
                f.resolvedFormat = null
                store.next()
                store.awaitPlayback { it.playing && it.ref == f.tracks[2].ref }
                assertEquals(f.hires, store.chosen)
                store.playIndex(0)
                store.awaitPlayback { it.playing && it.ref == f.tracks[0].ref }
                assertEquals(f.hires, store.chosen)
            } finally {
                store.close()
                f.dir.deleteRecursively()
            }
        }
    }

    @Test fun retrySelectionAndOutputChangesPreservePositionAndPlayIntent() = runBlocking {
        I18n.useLanguage("zh-CN")
        withContext(Dispatchers.Main) {
            val f = OutputFixture()
            val store = AppStore(f, f.provider)
            try {
                store.accept()
                store.play(f.tracks.first(), f.tracks)
                store.awaitPlayback { it.playing && it.format == f.aac.format }
                f.seek(22500)
                store.awaitPlayback { it.positionMs == 22500L }
                f.failNext = true
                store.selectVariant(f.hires)
                store.awaitPlayback { it.error == "temporary failure" }
                store.selectVariant(f.hires)
                store.awaitPlayback { it.playing && it.format == f.hires.format }
                assertEquals(22500L, f.last?.startMs)
                store.selectVariant(f.aac)
                store.selectVariant(f.lossless)
                store.awaitPlayback { it.playing && it.format == f.lossless.format }
                store.volume(.5f)
                store.selectOutputMode(OutputMode.EXCLUSIVE)
                assertEquals(OutputMode.HIFI, store.outputMode)
                store.volume(1f)
                store.selectOutputMode(OutputMode.EXCLUSIVE)
                store.awaitPlayback { it.playing && f.last?.outputMode == OutputMode.EXCLUSIVE }
                assertEquals(22500L, store.playback.positionMs)
                store.volume(.2f)
                assertEquals(1f, store.playback.volume)
                store.next()
                store.awaitPlayback { it.playing && it.ref == f.tracks[1].ref }
                assertEquals(OutputMode.EXCLUSIVE, f.last?.outputMode)
                store.selectVariant(f.hires)
                store.awaitPlayback { it.playing && it.format == f.hires.format }
                store.playIndex(0)
                store.awaitPlayback { it.playing && it.format == f.lossless.format }
                store.toggle()
                store.awaitPlayback { !it.playing }
                store.selectOutputMode(OutputMode.STANDARD)
                store.awaitPlayback { !it.buffering && f.last?.outputMode == OutputMode.STANDARD }
                assertFalse(store.playback.playing)
                assertTrue(store.canAdjustVolume)
            } finally {
                store.close()
                f.dir.deleteRecursively()
            }
        }
    }
}
