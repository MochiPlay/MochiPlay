package dev.mochiplay.applemusic.mp4

import dev.mochiplay.applemusic.subtitles.Track
import dev.mochiplay.applemusic.subtitles.normalizeCues

private fun packedLanguage(tag: String): Int {
    val language = tag.trim().lowercase().substringBefore('-').substringBefore('_')
    val code = when (language) {
        "en" -> "eng"
        "ja" -> "jpn"
        "zh", "chi" -> "zho"
        "ko" -> "kor"
        "es" -> "spa"
        "fr", "fre" -> "fra"
        "de", "ger" -> "deu"
        "it" -> "ita"
        "pt" -> "por"
        "ru" -> "rus"
        else -> language.takeIf { it.length == 3 && it.all { c -> c in 'a'..'z' } } ?: "und"
    }
    return code.fold(0) { bits, c -> (bits shl 5) or (c.code - 96) }
}

internal fun subtitleTrack(input: Track, id: Int, width: Int, height: Int): SourceTrack? {
    val cues = normalizeCues(input.cues)
    if (cues.isEmpty()) return null
    val samples = mutableListOf<Mp4Sample>()
    val parts = mutableListOf<ByteArray>()
    var offset = 0
    var cursor = 0L
    fun appendUntil(end: Long, text: String) {
        if (end <= cursor) return
        val value = text.encodeToByteArray()
        require(value.size <= 65535) { "mp4: tx3g cue exceeds 65535 UTF-8 bytes" }
        val data = byteArrayOf((value.size ushr 8).toByte(), value.size.toByte()) + value
        while (end > cursor) {
            val duration = minOf(end - cursor, 0xffffffffL)
            require(samples.size < 4_000_000 && offset <= Int.MAX_VALUE - data.size)
            samples += Mp4Sample(offset, data.size, cursor, duration)
            parts += data
            cursor += duration
            offset += data.size
        }
    }
    for (cue in cues) {
        appendUntil(cue.start.inWholeMilliseconds, "")
        appendUntil(cue.end.inWholeMilliseconds, cue.text)
    }
    appendUntil(cursor + 100, "")
    val w = width.takeIf { it > 0 } ?: 1920
    val h = height.takeIf { it > 0 } ?: 1080
    val boxHeight = maxOf(60, h * 15 / 100)
    val tkhd = ByteArray(84).apply {
        put32(0, 3)
        put32(12, id)
        put32(32, 0xffff0002.toInt())
        put32(40, 1 shl 16)
        put32(56, 1 shl 16)
        put32(68, (h - boxHeight).coerceAtLeast(0) shl 16)
        put32(72, 1 shl 30)
        put32(76, w shl 16)
        put32(80, boxHeight shl 16)
    }
    val mdhd = box("mdhd", ByteArray(12), be32(1000), be32(0), be32(packedLanguage(input.language) shl 16))
    val name = input.name.ifBlank { "SubtitleHandler" }
    val hdlr = box("hdlr", ByteArray(8), fourCC("sbtl"), ByteArray(12), name.encodeToByteArray(), byteArrayOf(0))
    val dinf = box("dinf", box("dref", be32(0), be32(1), box("url ", be32(1))))
    val style = ByteArray(38).apply {
        this[7] = 1
        if (input.forced) put32(8, 0xc0000000.toInt())
        this[12] = 1
        this[13] = -1
        put32(22, (boxHeight shl 16) or w)
        this[31] = 1
        this[33] = (boxHeight / 3).coerceIn(18, 54).toByte()
        put32(34, -1)
    }
    val font = box("ftab", byteArrayOf(0, 1, 0, 1, 10), "Sans-Serif".encodeToByteArray())
    val stsd = box("stsd", be32(0), be32(1), box("tx3g", style, font))
    val minf = box("minf", box("nmhd", be32(0)), dinf, box("stbl", stsd))
    val track = box("trak", box("tkhd", tkhd), box("mdia", mdhd, hdlr, minf))
    return SourceTrack(id, joinBytes(parts), null, readBoxes(track).single(), samples)
}
