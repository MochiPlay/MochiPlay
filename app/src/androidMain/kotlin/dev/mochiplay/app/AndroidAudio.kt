package dev.mochiplay.app

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.Quality
import dev.mochiplay.provider.Spatial

@OptIn(UnstableApi::class)
internal fun pcmBits(encoding: Int): Int? = when (encoding) {
    C.ENCODING_PCM_8BIT -> 8
    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 24
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 32
    else -> null
}

@OptIn(UnstableApi::class)
internal fun describeAudio(
    mime: String?, sampleRate: Int?, bits: Int?, channels: Int?, bitrate: Int?, selected: AudioFormat? = null
): AudioFormat {
    val codec = when (mime) {
        MimeTypes.AUDIO_RAW, MimeTypes.AUDIO_WAV, "audio/x-wav" -> "PCM"
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_MPEG -> "MP3"
        MimeTypes.AUDIO_ALAC -> "ALAC"
        MimeTypes.AUDIO_FLAC -> "FLAC"
        else -> mime?.substringAfter('/')?.uppercase()
    }
    // Don't transfer a catalogue lossless badge to a lossy stream or a device output.
    val lossless = codec == "PCM" || codec == "FLAC" || codec == "ALAC"
    val quality = when {
        lossless && (sampleRate ?: 0) > 48000 -> Quality.HI_RES
        lossless -> Quality.LOSSLESS
        selected?.quality == Quality.LOSSLESS || selected?.quality == Quality.HI_RES -> null
        else -> selected?.quality
    }
    val spatial = when (mime) {
        MimeTypes.AUDIO_E_AC3_JOC -> Spatial.ATMOS
        MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3 -> Spatial.DOLBY_AUDIO
        else -> when (channels) {
            2 -> Spatial.STEREO
            6, 8 -> Spatial.SURROUND
            else -> null
        }
    }
    return AudioFormat(quality, codec, sampleRate, if (lossless) bits ?: selected?.bitDepth else null,
        bitrate, channels, spatial, digitalMaster = selected?.digitalMaster)
}

@OptIn(UnstableApi::class)
internal fun Format.streamInfo(selected: AudioFormat?): AudioFormat = describeAudio(
    sampleMimeType, sampleRate.takeIf { it > 0 }, pcmBits(pcmEncoding), channelCount.takeIf { it > 0 },
    bitrate.takeIf { it > 0 } ?: selected?.bitrate, selected
)

/** AudioTrack input describes the Android mixer boundary, not the DAC or Bluetooth encoding. */
@OptIn(UnstableApi::class)
internal fun AudioSink.AudioTrackConfig.mixerInfo(): AudioFormat {
    val bits = pcmBits(encoding)
    return AudioFormat(codec = if (bits != null) "PCM" else null, sampleRate = sampleRate,
        bitDepth = bits, channels = Integer.bitCount(channelConfig).takeIf { it > 0 })
}
