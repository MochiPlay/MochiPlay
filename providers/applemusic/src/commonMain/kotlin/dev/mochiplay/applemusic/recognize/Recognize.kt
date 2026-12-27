package dev.mochiplay.applemusic.recognize

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import kotlinx.serialization.Serializable

/** Audio fingerprint payload for Shazam / Apple Music recognition (`recognize/`). */
@Serializable
data class AudioSignature(
    val sampleRateHz: Int = 16000,
    val sampleCount: Int,
    val durationMs: Long,
    val payloadBytesBase64: String,
    val timezone: String = "UTC",
)

@Serializable
data class RecognitionMatch(
    val trackId: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val artworkUrl: String = "",
    val offsetSeconds: Double = 0.0,
    val score: Double = 0.0,
    val appleMusicId: String = "",
    val isrc: String = "",
)

/**
 * Simple PCM RMS & spectral-peak signature builder (no native deps, safe on all KMP targets).
 */
object PcmSignatureBuilder {
    fun buildSimpleSignature(pcm16Le: ByteArray, sampleRateHz: Int = 16000): AudioSignature {
        require(sampleRateHz > 0) { "sampleRateHz must be positive" }
        val sampleCount = pcm16Le.size / 2
        val durationMs = (sampleCount * 1000L) / sampleRateHz
        val frameSize = 512
        val frames = sampleCount / frameSize
        val energyBytes = ByteArray(frames)
        for (f in 0 until frames) {
            var sum = 0.0
            val base = f * frameSize * 2
            for (i in 0 until frameSize) {
                val lo = pcm16Le[base + i * 2].toInt() and 0xFF
                val hi = pcm16Le[base + i * 2 + 1].toInt()
                val s = (hi shl 8) or lo
                sum += s * s
            }
            val rms = kotlin.math.sqrt(sum / frameSize)
            energyBytes[f] = (rms / 128.0).toInt().coerceIn(0, 255).toByte()
        }
        return AudioSignature(
            sampleRateHz = sampleRateHz,
            sampleCount = sampleCount,
            durationMs = durationMs,
            payloadBytesBase64 = AmEncoding.base64Encode(energyBytes),
        )
    }
}
