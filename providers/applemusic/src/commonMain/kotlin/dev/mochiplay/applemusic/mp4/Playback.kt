package dev.mochiplay.applemusic.mp4

data class PcmWindow(val start: Long, val length: Long)

data class PlaybackHeader(
    val audio: AudioStreamInfo,
    val timescale: Long = 0,
    val hasEditList: Boolean = false,
    val priming: Long = 0,
    val padding: Long = 0,
    val originalSamples: Long = 0,
) {
    /** Trim only when the decoded length exactly agrees with iTunSMPB. */
    fun pcmWindow(rate: Int, decoded: Long): PcmWindow? {
        if (audio.codec != "mp4a" || rate !in 1..768000 || timescale !in 1..0xffffffffL || decoded <= 0 ||
            originalSamples !in 1 until (1L shl 43) || priming !in 0..16383 || padding !in 0..16383) return null
        fun scale(n: Long) = (n * rate + timescale / 2) / timescale
        val start = if (hasEditList) 0 else scale(priming)
        val length = scale(originalSamples)
        return if (length > 0 && length != decoded && start + length + scale(padding) == decoded) PcmWindow(start, length) else null
    }
}

/** Accepts a partial download ending anywhere after the complete moov. */
fun probePlaybackHeader(bytes: ByteArray): PlaybackHeader {
    val moov = movie(bytes)
    val info = moov.audioInfo()
    if (info.codec != "mp4a") return PlaybackHeader(info)
    val track = moov.tracks("soun").first()
    val header = PlaybackHeader(info, track.path("mdia", "mdhd")?.timescale() ?: 0, track.path("edts", "elst") != null)
    val items = moov.path("udta", "meta", "ilst")?.children() ?: return header
    for (item in items.filter { it.type == "----" && it.size <= 4096 }) {
        val tags = parseIlstBox(box("ilst", item.raw()))
        val value = tags.custom["iTunSMPB"] ?: tags.multiCustom["iTunSMPB"]?.firstOrNull() ?: continue
        val fields = value.trim().split(Regex("\\s+"))
        if (fields.take(4).map { it.length } != listOf(8, 8, 8, 16)) continue
        val prime = fields[1].toLongOrNull(16)?.takeIf { it in 0..16383 } ?: continue
        val padding = fields[2].toLongOrNull(16)?.takeIf { it in 0..16383 } ?: continue
        val original = fields[3].toLongOrNull(16)?.takeIf { it in 1 until (1L shl 43) } ?: continue
        return header.copy(priming = prime, padding = padding, originalSamples = original)
    }
    return header
}

fun audioEditSeconds(moov: IsoBox): Double {
    for (track in moov.tracks("soun")) {
        val scale = track.path("mdia", "mdhd")?.timescale()?.takeIf { it > 0 } ?: continue
        for (edits in track.child("edts")?.children().orEmpty().filter { it.type == "elst" }) {
            val wide = edits.version == 1
            val step = if (wide) 20 else 12
            repeat(edits.count(4, step)) { i ->
                val time = if (wide) edits.i64(16 + i * step) else edits.i32(12 + i * step).toLong()
                if (time > 0) return time.toDouble() / scale
            }
        }
    }
    return 0.0
}

fun initAudioEditSeconds(initBytes: ByteArray): Double = try {
    audioEditSeconds(movie(initBytes))
} catch (_: IllegalArgumentException) {
    0.0
}
