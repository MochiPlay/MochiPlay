package dev.mochiplay.applemusic.hls

data class Segment(
    val uri: String,
    val byteRange: ByteRange? = null,
    val duration: Double = 0.0,
    val mapUri: String = "",
    val mapRange: ByteRange? = null,
    val mediaSequence: Long = 0,
    val programDateTime: String = "",
    val discontinuity: Boolean = false,
)

data class SingleFileSpec(val url: String, val initLen: Long, val totalSize: Long)

/** Durations are in seconds. WebVTT and MPEG-TS playlists need not declare a map. */
data class MediaPlaylist(
    val segments: List<Segment>,
    val mediaUri: String = "",
    val mapRange: ByteRange? = null,
    val targetDuration: Double = 0.0,
    val mediaSequence: Long = 0,
    val endList: Boolean = false,
) {
    val duration: Double = segments.sumOf { it.duration }
    val headLen: Long get() = mapRange?.takeIf { it.offset == 0L }?.length ?: 0L

    fun isContinuous(): Boolean = segments.all {
        !it.discontinuity && it.mapUri == mediaUri && it.mapRange == mapRange
    }

    fun contiguousSingleFile(playlistUrl: String, minByteRangeTotal: Long = 0): SingleFileSpec? {
        if (headLen == 0L || mediaUri.isEmpty() || segments.isEmpty() || !isContinuous()) return null
        val url = resourceUrl(playlistUrl, mediaUri)
        var end = headLen
        for (segment in segments) {
            val range = segment.byteRange ?: return null
            if (range.offset != end || resourceUrl(playlistUrl, segment.uri) != url) return null
            end = range.endExclusive
        }
        return if (end >= minByteRangeTotal) SingleFileSpec(url, headLen, end) else null
    }

    /** Zero means that full-segment lengths are unknown or cannot be summed exactly. */
    fun estimatedBytes(): Long {
        var size = mapRange?.length ?: 0L
        for (segment in segments) {
            val length = segment.byteRange?.length ?: return 0L
            if (size > Long.MAX_VALUE - length) return 0L
            size += length
        }
        return size
    }
}

fun parseMediaPlaylist(body: String, baseUrl: String): MediaPlaylist = parseMedia(body, baseUrl, null)

private fun parseMedia(body: String, baseUrl: String, onPiece: ((String, ByteRange?) -> Unit)?): MediaPlaylist {
    val segments = mutableListOf<Segment>()
    val nextOffsets = mutableMapOf<String, Long>()
    var firstMap = ""
    var firstRange: ByteRange? = null
    var map = ""
    var mapRange: ByteRange? = null
    var range: ByteRange? = null
    var duration = 0.0
    var targetDuration = 0.0
    var sequence = 0L
    var endList = false
    var discontinuity = false
    var date = ""
    for (line in playlistLines(body)) {
        val tag = line.substringBefore(':')
        val value = line.substringAfter(':', "").trim()
        when (tag) {
            "#EXT-X-MEDIA", "#EXT-X-STREAM-INF" -> error("HLS: expected a media playlist, got a master")
            "#EXT-X-MAP" -> {
                val attrs = parseAttrs(value)
                val uri = attrs["URI"]
                require(!uri.isNullOrBlank()) { "HLS: missing map URI" }
                map = resolveMediaUrl(baseUrl, uri)
                mapRange = attrs["BYTERANGE"]?.let(::parseByteRange)
                if (firstMap.isEmpty()) {
                    firstMap = map
                    firstRange = mapRange
                }
                nextOffsets[map] = mapRange?.endExclusive ?: 0L
                onPiece?.invoke(map, mapRange)
            }
            "#EXT-X-TARGETDURATION" -> targetDuration = parseSeconds(value)
            "#EXT-X-MEDIA-SEQUENCE" -> {
                sequence = value.toLongOrNull() ?: -1L
                require(sequence >= 0 && segments.isEmpty()) { "HLS: invalid media sequence" }
            }
            "#EXT-X-ENDLIST" -> endList = true
            "#EXT-X-DISCONTINUITY" -> discontinuity = true
            "#EXT-X-PROGRAM-DATE-TIME" -> date = value
            "#EXTINF" -> duration = parseSeconds(value.substringBefore(',').trim())
            "#EXT-X-BYTERANGE" -> range = parseByteRange(value)
            else -> {
                if (line.startsWith('#')) continue
                require(sequence <= Long.MAX_VALUE - segments.size) { "HLS: media sequence overflow" }
                val uri = resolveMediaUrl(baseUrl, line)
                val resolvedRange = range?.let { if (it.hasOffset) it else it.copy(offset = nextOffsets[uri] ?: 0L) }
                if (resolvedRange != null) nextOffsets[uri] = resolvedRange.endExclusive else nextOffsets.remove(uri)
                segments += Segment(uri, resolvedRange, duration, map, mapRange, sequence + segments.size, date, discontinuity)
                onPiece?.invoke(uri, resolvedRange)
                range = null
                duration = 0.0
                date = ""
                discontinuity = false
            }
        }
    }
    require(firstMap.isNotEmpty() || segments.isNotEmpty()) { "HLS: no media segments" }
    val result = MediaPlaylist(segments, firstMap, firstRange, targetDuration, sequence, endList)
    require(result.duration.isFinite()) { "HLS: duration overflow" }
    return result
}

private fun parseSeconds(value: String): Double {
    val seconds = value.toDoubleOrNull()
    require(seconds != null && seconds.isFinite() && seconds >= 0) { "HLS: invalid duration" }
    return seconds
}

data class VideoPiece(val uri: String, val byteRange: ByteRange? = null) {
    val offset: Long get() = byteRange?.offset ?: 0L
    val length: Long get() = byteRange?.length ?: -1L
}

data class VideoMediaPlaylist(val pieces: List<VideoPiece>) {
    val files: List<String> = pieces.map { it.uri }.distinct()
}

/** Include init maps in wire order and coalesce adjacent spans from the same file. */
fun parseVideoMedia(body: String, baseUrl: String): VideoMediaPlaylist {
    val pieces = mutableListOf<VideoPiece>()
    parseMedia(body, baseUrl) { uri, range ->
        val last = pieces.lastOrNull()
        if (last != null && last.uri == uri && range != null && last.byteRange?.endExclusive == range.offset) {
            pieces[pieces.lastIndex] = VideoPiece(uri, ByteRange(range.endExclusive - last.offset, last.offset))
        } else {
            pieces += VideoPiece(uri, range)
        }
    }
    return VideoMediaPlaylist(pieces)
}
