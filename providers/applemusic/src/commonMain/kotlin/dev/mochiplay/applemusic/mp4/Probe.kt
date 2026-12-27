package dev.mochiplay.applemusic.mp4

import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

data class AudioStreamInfo(val codec: String, val bitDepth: Int, val sampleRate: Int, val channels: Int)

data class VideoStreamInfo(
    val codec: String,
    val width: Int,
    val height: Int,
    val displayWidth: Int,
    val displayHeight: Int,
    val pixelAspectNum: Long,
    val pixelAspectDen: Long,
    val videoRange: String,
    val frameRate: Double,
    val bitrate: Int,
    val duration: Duration,
)

internal fun movie(bytes: ByteArray): IsoBox {
    val moov = requireNotNull(scanBoxes(bytes).firstOrNull { it.type == "moov" }) { "mp4: missing moov" }
    requireClearMedia(listOf(moov))
    return moov
}
internal fun IsoBox.timescale(): Long = u32(if (version == 1) 20 else 12)
internal fun IsoBox.durationSeconds(): Double {
    val scale = timescale()
    val duration = if (version == 1) i64(24) else u32(16).takeUnless { it == 0xffffffffL } ?: 0
    return if (duration > 0 && scale > 0) duration.toDouble() / scale else 0.0
}

fun probeAudioInfo(bytes: ByteArray): AudioStreamInfo = movie(bytes).audioInfo()

internal fun IsoBox.audioInfo(): AudioStreamInfo {
    val entry = requireNotNull(tracks("soun").firstOrNull()?.table()?.child("stsd")?.children()?.firstOrNull()) {
        "mp4: no audio sample entry"
    }
    var channels = entry.u16(16)
    var depth = entry.u16(18)
    var rate = entry.u16(24)
    fun config(name: String) = entry.child(name) ?: entry.path("wave", name)
    when (entry.type) {
        "alac" -> config("alac")?.takeIf { it.payloadSize >= 28 }?.let {
            if (it.u8(9) > 0 && it.i32(24) > 0) {
                depth = it.u8(9)
                channels = it.u8(13).takeIf { n -> n > 0 } ?: channels
                rate = it.i32(24)
            }
        }
        "ac-3", "ec-3" -> {
            val enhanced = entry.type == "ec-3"
            val cfg = config(if (enhanced) "dec3" else "dac3")
            val at = if (enhanced) 2 else 0
            if (cfg != null && cfg.payloadSize >= at + 3) {
                val sampleRate = intArrayOf(48000, 44100, 32000, 0)[cfg.u8(at) ushr 6]
                val mode = if (enhanced) cfg.u8(3) else cfg.u8(1) ushr 2
                val deps = enhanced && (cfg.u8(4) and 30 != 0)
                if (sampleRate != 0 && (!deps || cfg.payloadSize >= 6)) {
                    rate = sampleRate
                    channels = intArrayOf(2, 1, 2, 3, 3, 4, 4, 5)[(mode ushr 1) and 7] + (mode and 1)
                    if (deps) {
                        val loc = cfg.u16(4) and 511
                        channels += loc.countOneBits() + (loc and 0x19c).countOneBits()
                    }
                }
            }
        }
    }
    return AudioStreamInfo(entry.type, depth, rate, channels)
}

fun probeVideoInfo(bytes: ByteArray): VideoStreamInfo {
    val moov = movie(bytes)
    val track = requireNotNull(moov.tracks("vide").firstOrNull()) { "mp4: no video track" }
    val table = track.table()
    val entry = requireNotNull(table.child("stsd")?.children()?.firstOrNull()) { "mp4: no video sample entry" }
    val width = entry.u16(24)
    val height = entry.u16(26)
    val pasp = entry.child("pasp")
    val num = pasp?.u32(0) ?: 0
    val den = pasp?.u32(4) ?: 0
    val display = if (num > 0 && den > 0) (width * num.toDouble() / den).roundToInt().coerceAtLeast(1) else width
    val children = entry.children().map { it.type.lowercase() }
    val transfer = entry.child("colr")?.takeIf { it.fourCC(0) in setOf("nclc", "nclx") }?.u16(6)
    val range = when {
        entry.type.startsWith("dvh") || children.any { it in setOf("dvcc", "dvvc", "dvwc") } -> "DV"
        transfer == 18 -> "HLG"
        transfer == 16 || "mdcv" in children || "clli" in children -> "PQ"
        else -> "SDR"
    }
    val movieDuration = moov.child("mvhd")?.durationSeconds() ?: 0.0
    val duration = track.path("mdia", "mdhd")?.durationSeconds()?.takeIf { it > 0 } ?: movieDuration
    val sizes = (table.child("stsz") ?: table.child("stz2"))?.let(::SizeTable)
    val fps = ((sizes?.count ?: 0) / duration).takeIf { it in 1.0..240.0 } ?: 0.0
    val total = sizes?.totalBytes() ?: 0
    val average = entry.child("btrt")?.u32(8) ?: 0
    val bitrate = when {
        total > 0 && duration > 0 -> (total * 8.0 / duration).roundToInt()
        average > 0 -> average.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        duration > 0 -> (bytes.size * 8.0 / duration).roundToInt()
        else -> 0
    }
    val standard = listOf(23.976, 24.0, 25.0, 29.97, 30.0, 48.0, 50.0, 59.94, 60.0, 120.0)
    val closest = standard.minBy { kotlin.math.abs(it - fps) }
    val frameRate = if (kotlin.math.abs(closest - fps) < 0.015) closest else (fps * 100).roundToInt() / 100.0
    return VideoStreamInfo(entry.type, width, height, display, height, num, den, range,
        frameRate, bitrate, (movieDuration.takeIf { it > 0 } ?: duration).seconds)
}
