package dev.mochiplay.app

import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.OutputMode
import dev.mochiplay.provider.PlaybackState
import dev.mochiplay.provider.Quality
import kotlin.test.*

class DesktopAudioOutputTest {
    @Test
    fun modeOptionsDoNotForceSampleRateOrAmplify() {
        fun options(mode: OutputMode) = buildMap { mode.configureWindowsAudio { k, v -> put(k, v) } }
        assertTrue(options(OutputMode.STANDARD).isEmpty())
        val hifi = options(OutputMode.HIFI)
        assertEquals("float", hifi["audio-format"])
        assertNull(hifi["audio-samplerate"])
        assertNull(hifi["audio-exclusive"])
        val exclusive = options(OutputMode.EXCLUSIVE)
        assertEquals("wasapi", exclusive["ao"])
        assertEquals("yes", exclusive["audio-exclusive"])
        assertEquals("no", exclusive["audio-fallback-to-null"])
        assertEquals("no", exclusive["gapless-audio"])
        assertNull(exclusive["audio-samplerate"])
        assertNull(exclusive["volume"])
    }

    @Test
    fun decodedCodecOverridesCatalogTier() {
        val properties = mutableMapOf("audio-params/samplerate" to "96000")
        val reader = MpvAudio(properties::get)
        val requested = AudioFormat(quality = Quality.HI_RES, codec = "ALAC", bitDepth = 24)
        assertNull(reader.streamFormat(requested))
        for (codec in listOf("aac", "mp3", "opus", "pcm_mulaw")) {
            properties["audio-codec-name"] = codec
            val stream = assertNotNull(reader.streamFormat(requested))
            assertNull(stream.quality)
            assertNull(stream.bitDepth)
        }
        properties["audio-codec-name"] = "alac"
        assertEquals(Quality.HI_RES, reader.streamFormat(requested)?.quality)
    }

    private val negotiated = mapOf(
        "audio-codec-name" to "flac", "audio-params/samplerate" to "44100", "audio-params/channels" to "stereo",
        "audio-out-params/samplerate" to "44100", "audio-out-params/format" to "s32",
        "audio-out-params/channels" to "stereo", "audio-device" to "wasapi/test", "current-ao" to "wasapi",
        "audio-exclusive" to "yes", "volume" to "100.000000", "mute" to "no",
    )

    @Test
    fun exclusiveRequiresMatchingLiveOutputAndUnityGain() {
        val state = PlaybackState()
        val source = AudioFormat(bitDepth = 24)
        val properties = mutableMapOf("audio-exclusive" to "yes")
        val reader = MpvAudio(properties::get)
        assertNull(reader.exclusiveSample(state, source))
        assertNull(reader.sample(state, source).outputExclusive)
        properties.putAll(negotiated)
        val active = assertNotNull(reader.exclusiveSample(state, source))
        assertEquals(true, active.outputExclusive)
        assertEquals("WASAPI", active.outputBackend)
        assertEquals(false, active.outputFloat)
        assertNull(active.withoutOutput().outputExclusive)
        for ((key, value) in listOf(
            "audio-exclusive" to "no", "current-ao" to "null", "current-ao" to "other",
            "audio-out-params/samplerate" to "48000", "audio-out-params/channels" to "mono",
            "audio-out-params/format" to "s16", "volume" to "80", "mute" to "yes",
        )) {
            properties[key] = value
            assertFailsWith<ExclusiveOutputUnavailable>(key) { reader.exclusiveSample(state, source) }
            properties[key] = negotiated.getValue(key)
        }
        properties.remove("current-ao")
        assertFailsWith<ExclusiveOutputUnavailable> { reader.exclusiveSample(state, source) }
    }

    @Test
    fun sharedFloatReportsMixRateWithoutClaimingLosslessOutput() {
        val props = negotiated + mapOf(
            "audio-params/format" to "s32p",
            "audio-exclusive" to "no", "audio-out-params/format" to "floatp", "audio-out-params/samplerate" to "48000",
        )
        val state = MpvAudio(props::get).sample(PlaybackState(), null)
        assertEquals(44100, state.format?.sampleRate)
        assertEquals(32, state.decoded?.bitDepth)
        assertEquals(false, state.decodedFloat)
        assertNull(state.format?.bitDepth)
        assertEquals(48000, state.output?.sampleRate)
        assertEquals(false, state.outputExclusive)
        assertEquals(true, state.outputFloat)
        assertNull(state.output?.quality)
    }
}
