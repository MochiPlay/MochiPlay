package dev.mochiplay.app

import dev.mochiplay.i18n.*
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.OutputMode
import dev.mochiplay.provider.PlaybackState
import dev.mochiplay.provider.Quality
import kotlin.time.TimeSource

internal class ExclusiveOutputUnavailable : Exception()

// Applied to a fresh handle, not to an AO still playing the previous song. No fixed
// sample rate: WASAPI shared may require the Windows mix rate; exclusive must match.
internal fun OutputMode.configureWindowsAudio(option: (String, String) -> Unit) {
    if (this == OutputMode.STANDARD) return
    option("ao", "wasapi")
    option("gapless-audio", "no")
    if (this == OutputMode.HIFI) {
        option("audio-format", "float")
        return
    }
    option("audio-exclusive", "yes")
    option("audio-fallback-to-null", "no")
    option("audio-channels", "auto")
    option("replaygain", "no")
    // Let a DAC settle after opening/reclocking. Do not apply a software fade.
    option("audio-wait-open", "0.2")
}

internal fun PlaybackState.withoutOutput() = copy(
    output = null, outputBackend = null, outputExclusive = null, outputFloat = null, route = null, decoded = null, decodedFloat = null,
)

/** Decode and AO properties come from the same client. A catalog tier is not evidence of lossless audio. */
internal class MpvAudio(private val get: (String) -> String?) {
    private fun positive(key: String) = get(key)?.toIntOrNull()?.takeIf { it > 0 }

    fun streamFormat(source: AudioFormat? = null): AudioFormat? {
        val codec = get("audio-codec-name") ?: get("current-tracks/audio/codec") ?: return null
        val hz = positive("audio-params/samplerate") ?: positive("current-tracks/audio/demux-samplerate")
        val count = positive("audio-params/channel-count") ?: positive("current-tracks/audio/demux-channel-count")
        val pcm = codec.startsWith("pcm_s") || codec.startsWith("pcm_u") || codec.startsWith("pcm_f")
        val lossless = pcm || codec == "flac" || codec == "alac" || codec == "ape" || codec == "truehd"
        return AudioFormat(
            quality = if (lossless) losslessQuality(hz) else source?.quality?.takeIf { it == Quality.EFFICIENT || it == Quality.HIGH },
            codec = if (pcm) "PCM" else codec.uppercase(),
            sampleRate = hz, channels = count, spatial = spatialLayout(count),
            bitDepth = source?.bitDepth?.takeIf { lossless },
            bitrate = positive("current-tracks/audio/demux-bitrate") ?: positive("audio-bitrate") ?: source?.bitrate?.takeIf {
                source.codec.equals(codec, ignoreCase = true)
            },
            digitalMaster = source?.digitalMaster,
        )
    }

    private fun pcm(params: String): Pair<AudioFormat, Boolean>? {
        val hz = positive("$params/samplerate") ?: return null
        val channels = positive("$params/channel-count")
        val format = get("$params/format")?.removeSuffix("p")
        // Container width, not source precision or the DAC's effective bit depth.
        val depth = when (format) {
            "u8" -> 8
            "s16" -> 16
            "s24" -> 24
            "s32", "float" -> 32
            "double" -> 64
            else -> return null
        }
        val data = AudioFormat(codec = "PCM", sampleRate = hz, bitDepth = depth, channels = channels, spatial = spatialLayout(channels))
        return data to (format == "float" || format == "double")
    }

    fun sample(state: PlaybackState, source: AudioFormat?): PlaybackState {
        val decoded = pcm("audio-params")
        val stream = state.copy(format = streamFormat(source), decoded = decoded?.first, decodedFloat = decoded?.second)
        val backend = get("current-ao")?.takeUnless { it == "null" }?.uppercase() ?: return stream.withoutOutput()
        val (output, floating) = pcm("audio-out-params") ?: return stream.withoutOutput()
        // The bundled mpv WASAPI driver cannot open a shared PCM client when exclusive
        // is set. The option alone is meaningless without an active WASAPI output.
        val exclusive = if (backend == "WASAPI") when (get("audio-exclusive")) {
            "yes" -> true
            "no" -> false
            else -> null
        } else null
        return stream.copy(
            output = output, outputBackend = backend, outputExclusive = exclusive, outputFloat = floating,
            route = get("audio-device")?.takeUnless { it == "auto" } ?: text(Res.string.output_default_device),
        )
    }

    // WASAPI may negotiate a different rate or layout even with --audio-exclusive.
    // Start paused, wait for both sides, then recheck on device/stream changes.
    private var opening: TimeSource.Monotonic.ValueTimeMark? = null
    private var verified = false

    fun exclusiveSample(state: PlaybackState, source: AudioFormat?): PlaybackState? {
        val inputRate = positive("audio-params/samplerate")
        val result = sample(state, source)
        val output = result.output
        if (inputRate == null || output == null) {
            val start = opening ?: TimeSource.Monotonic.markNow().also { opening = it }
            if (verified || start.elapsedNow().inWholeSeconds >= 10 || get("current-ao") == "null") {
                throw ExclusiveOutputUnavailable()
            }
            return null
        }
        val inputLayout = get("audio-params/channels")
        val depth = output.bitDepth
        if (result.outputExclusive != true || inputRate != output.sampleRate || inputLayout == null ||
            inputLayout != get("audio-out-params/channels") || depth == null || depth < (result.format?.bitDepth ?: 0) ||
            get("volume")?.toDoubleOrNull() != 100.0 || get("mute") != "no"
        ) throw ExclusiveOutputUnavailable()
        verified = true
        return result
    }
}
