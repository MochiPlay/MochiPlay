package dev.mochiplay.applemusic.subtitles

import dev.mochiplay.applemusic.mp4.IsoBox
import dev.mochiplay.applemusic.mp4.Mp4Sample
import dev.mochiplay.applemusic.mp4.readBoxes
import dev.mochiplay.applemusic.mp4.readTrackSamples
import dev.mochiplay.applemusic.mp4.requireClearMedia
import dev.mochiplay.applemusic.mp4.timescale
import dev.mochiplay.applemusic.mp4.trackId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

/** Prefer dedicated timed text, then caption tracks, then the first video track yielding CC1. */
fun extractFromMp4(bytes: ByteArray): List<Track> {
    val boxes = readBoxes(bytes)
    requireClearMedia(boxes)
    val movie = boxes.firstOrNull { it.type == "moov" } ?: return emptyList()
    val tracks = movie.mediaTracks()
    val origin = presentationOrigin(tracks, boxes) ?: Duration.ZERO
    val movieScale = movie.child("mvhd")?.timescale()?.takeIf { it > 0 } ?: 1000L
    for (kind in listOf(KIND_TX3G, KIND_CLCP, KIND_CC)) {
        val result = mutableListOf<Track>()
        for (track in tracks) {
            if (track.kind != kind) continue
            val shift = if (track.progressive) track.editOffset(movieScale) else -origin
            val cues = if (kind == KIND_TX3G) track.timedText(bytes, shift) else decodeCea608(track.packets(bytes, shift))
            if (cues.isEmpty()) continue
            val language = track.language()
            result += Track(language, track.name(language), kind, cues = cues)
            if (kind == KIND_CC) break
        }
        if (result.isNotEmpty()) return result
    }
    return emptyList()
}

/** A standalone CMAF segment may contain several moofs. Keep original, unrebased timestamps. */
fun extractFragmentCc1Packets(init: ByteArray, fragBytes: ByteArray): List<Cea608Packet> {
    if (init.isEmpty() || fragBytes.isEmpty()) return emptyList()
    return try {
        val tracks = readBoxes(init).firstOrNull { it.type == "moov" }?.mediaTracks().orEmpty()
        for (kind in listOf(KIND_CLCP, KIND_CC)) {
            val track = tracks.firstOrNull { it.kind == kind } ?: continue
            val packets = track.packets(fragBytes, Duration.ZERO)
            if (packets.isNotEmpty()) return packets
        }
        emptyList()
    } catch (_: IllegalArgumentException) {
        // A truncated fragment or out-of-bounds sample must not produce partial captions.
        emptyList()
    }
}

/** Earliest tfdt on the main media timeline, preferring video, audio, then text. */
fun fragmentMediaOrigin(init: ByteArray, fragBytes: ByteArray): Duration? = try {
    val boxes = readBoxes(fragBytes)
    val initBoxes = if (init === fragBytes) boxes else readBoxes(init)
    val movie = initBoxes.firstOrNull { it.type == "moov" }
    if (movie == null) null else presentationOrigin(movie.mediaTracks(), boxes)
} catch (_: IllegalArgumentException) {
    null
}

/** Returns null for progressive MP4s or when no media track carries a tfdt. */
fun mp4PresentationOrigin(bytes: ByteArray): Duration? = fragmentMediaOrigin(bytes, bytes)

private fun presentationOrigin(tracks: List<MediaTrack>, boxes: List<IsoBox>): Duration? {
    val byId = tracks.associateBy { it.box.trackId() }
    var priority = Int.MAX_VALUE
    var earliest: Duration? = null
    for (box in boxes) {
        if (box.type != "moof") continue
        for (traf in box.children()) {
            if (traf.type != "traf") continue
            val id = traf.child("tfhd")?.i32(4) ?: continue
            val track = byId[id] ?: continue
            val rank = when (track.handler) {
                "vide" -> 0
                "soun" -> 1
                "clcp", "sbtl", "text" -> 2
                else -> continue
            }
            if (rank > priority) continue
            val tfdt = traf.child("tfdt") ?: continue
            val base = if (tfdt.version == 1) tfdt.i64(4) else tfdt.u32(4)
            if (base < 0) continue
            val time = ticks(base, track.scale)
            if (rank < priority || earliest == null || time < earliest) {
                priority = rank
                earliest = time
            }
        }
    }
    return earliest
}

private fun IsoBox.mediaTracks(): List<MediaTrack> = children().mapNotNull { track ->
    if (track.type != "trak" || track.child("tkhd") == null) return@mapNotNull null
    val media = track.child("mdia") ?: return@mapNotNull null
    val header = media.child("mdhd") ?: return@mapNotNull null
    val handler = media.child("hdlr") ?: return@mapNotNull null
    if (header.timescale() == 0L) return@mapNotNull null
    MediaTrack(track, header, handler)
}

private data class NalConfig(val isHevc: Boolean, val lengthSize: Int)

private fun IsoBox.nalConfig(): NalConfig? {
    val hevc = when (type) {
        "avc1", "avc3" -> false
        "hvc1", "hev1", "dvh1", "dvhe" -> true
        else -> return null
    }
    val config = child(if (hevc) "hvcC" else "avcC")
    val index = if (hevc) 21 else 4
    val lengthSize = if (config != null && config.payloadSize > index) (config.u8(index) and 3) + 1 else 4
    return NalConfig(hevc, lengthSize)
}

private class MediaTrack(val box: IsoBox, val header: IsoBox, val hdlr: IsoBox) {
    val handler = hdlr.fourCC(8)
    val scale = header.timescale()
    private val table = box.path("mdia", "minf", "stbl")
    private val entries = table?.child("stsd")?.children().orEmpty()
    private val configs = if (handler == "vide") entries.map { it.nalConfig() } else emptyList()
    val kind = when (handler) {
        "sbtl", "text" -> KIND_TX3G.takeIf { entries.any { entry -> entry.type == "tx3g" } }
        "clcp" -> KIND_CLCP
        "vide" -> KIND_CC.takeIf { configs.any { config -> config != null } }
        else -> null
    }
    val progressive: Boolean get() = ((table?.child("stsz") ?: table?.child("stz2"))?.u32(8) ?: 0L) > 0

    fun language(): String {
        val packed = header.u16(if (header.version == 1) 32 else 20)
        val code = CharArray(3) { i -> ('`'.code + ((packed ushr (10 - i * 5)) and 31)).toChar() }.concatToString()
        return when (code) {
            "eng", "und" -> "en"
            "jpn" -> "ja"
            "zho", "chi" -> "zh"
            "kor" -> "ko"
            "spa" -> "es"
            "fra", "fre" -> "fr"
            "deu", "ger" -> "de"
            else -> if (code.all { it in 'a'..'z' }) code else "en"
        }
    }

    fun name(lang: String): String {
        if (hdlr.payloadSize > 24) {
            val name = hdlr.bytes.decodeToString(hdlr.payloadStart + 24, hdlr.end).substringBefore('\u0000').trim()
            when (name.lowercase()) {
                "", "core media closed caption", "core media video", "subtitlehandler" -> Unit
                else -> return name
            }
        }
        return when (lang) {
            "en" -> "English"
            "ja" -> "Japanese"
            "zh" -> "Chinese"
            "ko" -> "Korean"
            "es" -> "Spanish"
            "fr" -> "French"
            "de" -> "German"
            else -> lang.uppercase()
        }
    }

    fun editOffset(movieScale: Long): Duration {
        val edits = box.child("edts") ?: return Duration.ZERO
        var shift = Duration.ZERO
        for (list in edits.children()) {
            if (list.type != "elst") continue
            val wide = list.version == 1
            val stride = if (wide) 20 else 12
            repeat(list.count(4, stride)) { i ->
                val at = 8 + i * stride
                val mediaTime = if (wide) list.i64(at + 8) else list.i32(at + 4).toLong()
                if (mediaTime >= 0) return shift - ticks(mediaTime, scale)
                val emptyEdit = if (wide) list.i64(at) else list.u32(at)
                shift += ticks(emptyEdit, movieScale)
            }
        }
        return shift
    }

    fun timedText(bytes: ByteArray, shift: Duration): List<Cue> {
        val cues = mutableListOf<Cue>()
        for (sample in readTrackSamples(bytes, box)) {
            if (entries[sample.descriptionIndex - 1].type != "tx3g" || sample.size < 2) continue
            val p = sample.offset
            val length = ((bytes[p].toInt() and 255) shl 8) or (bytes[p + 1].toInt() and 255)
            if (length == 0 || length > sample.size - 2) continue
            val text = bytes.decodeToString(p + 2, p + 2 + length).trim()
            if (text.isEmpty()) continue
            val start = maxOf(Duration.ZERO, ticks(sample.pts, scale) + shift)
            val end = ticks(sample.pts.addTicks(sample.duration), scale) + shift
            cues += Cue(start, maxOf(start, end), text)
        }
        return normalizeCues(cues)
    }

    fun packets(bytes: ByteArray, shift: Duration): List<Cea608Packet> {
        val result = mutableListOf<Cea608Packet>()
        for (sample in readTrackSamples(bytes, box)) {
            val end = sample.offset + sample.size
            val pts = maxOf(Duration.ZERO, ticks(sample.pts, scale) + shift)
            fun emit(a: Int, b: Int) {
                result += Cea608Packet(pts, result.size, a, b)
            }
            if (handler == "clcp") {
                scanClcp(bytes, sample.offset, end, ::emit)
            } else {
                val config = configs[sample.descriptionIndex - 1] ?: continue
                scanVideo(bytes, sample.offset, end, config.lengthSize, config.isHevc, ::emit)
            }
        }
        return result
    }
}

private val Mp4Sample.pts: Long get() = dts.addTicks(compositionOffset)

private fun Long.addTicks(delta: Long): Long =
    if (delta > 0 && this > Long.MAX_VALUE - delta) Long.MAX_VALUE else this + delta

private fun ticks(value: Long, scale: Long): Duration =
    if (value <= 0) Duration.ZERO else (value.toDouble() / scale * 1_000_000_000).toLong().nanoseconds
