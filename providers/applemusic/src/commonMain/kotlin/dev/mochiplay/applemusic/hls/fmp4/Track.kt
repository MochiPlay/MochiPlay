package dev.mochiplay.applemusic.hls.fmp4

import dev.mochiplay.applemusic.hls.ByteRange
import dev.mochiplay.applemusic.hls.MediaPlaylist
import dev.mochiplay.applemusic.hls.fetchResource
import dev.mochiplay.applemusic.hls.resourceUrl
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import dev.mochiplay.applemusic.mp4.IsoBox
import dev.mochiplay.applemusic.mp4.readBoxes
import dev.mochiplay.applemusic.mp4.requireClearMedia
import dev.mochiplay.applemusic.subtitles.Cea608Packet
import dev.mochiplay.applemusic.subtitles.extractFragmentCc1Packets
import dev.mochiplay.applemusic.subtitles.fragmentMediaOrigin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

data class Piece(val url: String, val range: ByteRange? = null, val duration: Double = 0.0)

data class Track(val codec: String, val init: Piece, val segments: List<Piece>)

data class OpenOptions(
    val headers: Map<String, String> = emptyMap(),
    val initCache: InitCache? = null,
    val maxPieceBytes: Long = 64L shl 20,
    val pieceTimeoutMs: Long = 30_000L,
) {
    init { require(maxPieceBytes in 1L..Int.MAX_VALUE.toLong() && pieceTimeoutMs > 0) }
}

fun newTrack(playlistUrl: String, codec: String, playlist: MediaPlaylist): Track {
    require(playlist.isContinuous()) { "HLS: discontinuity or initialization map change" }
    val init = Piece(resourceUrl(playlistUrl, playlist.mediaUri), playlist.mapRange)
    val segments = playlist.segments.map { Piece(resourceUrl(playlistUrl, it.uri), it.byteRange, it.duration) }
    return Track(codec, init, segments).also(::validateTrack)
}

fun validateTrack(track: Track) {
    require(track.codec.isNotBlank() && track.codec.none { it in "\"\r\n," }) { "HLS: invalid track codec" }
    require(track.init.url.isNotBlank() && track.segments.isNotEmpty()) { "HLS: missing init or segments" }
    require(track.segments.all { it.url.isNotBlank() && it.duration.isFinite() && it.duration.seconds > Duration.ZERO }) {
        "HLS: invalid segment"
    }
    require(trackDuration(track).isFinite()) { "HLS: track duration overflow" }
}

fun trackDuration(track: Track): Duration = track.segments.sumOf { it.duration }.seconds

private suspend fun fetchPiece(client: AmHttpClient, piece: Piece, options: OpenOptions): ByteArray {
    val request = currentRequestOptions().copy(timeoutMs = options.pieceTimeoutMs)
    return withTimeout(options.pieceTimeoutMs) {
        withContext(request) { fetchResource(client, piece.url, piece.range, options.headers, options.maxPieceBytes) }
    }
}

private fun parseInit(bytes: ByteArray): List<IsoBox> {
    val boxes = readBoxes(bytes)
    requireClearMedia(boxes)
    require(boxes.any { it.type == "moov" }) { "HLS: missing fMP4 movie header" }
    return boxes
}

suspend fun openTrack(client: AmHttpClient, track: Track, options: OpenOptions = OpenOptions()): TrackReader {
    val snapshot = track.copy(segments = track.segments.toList())
    validateTrack(snapshot)
    val init = snapshot.init
    var parsed: List<IsoBox>? = null
    suspend fun load(): ByteArray = fetchPiece(client, init, options).also { parsed = parseInit(it) }
    val bytes = options.initCache?.read(init.url, init.range, ::load) ?: load()
    require(bytes.size <= options.maxPieceBytes) { "HLS: cached init exceeds piece limit" }
    if (parsed == null) parseInit(bytes)
    return TrackReader(client, snapshot, options, bytes)
}

/** Keeps only the checked initialization segment and nominal HLS offsets resident. */
class TrackReader internal constructor(
    private val client: AmHttpClient,
    private val track: Track,
    private val options: OpenOptions,
    private val initBytes: ByteArray,
) {
    private val starts = buildList {
        var seconds = 0.0
        add(Duration.ZERO)
        for (segment in track.segments) {
            seconds += segment.duration
            add(seconds.seconds)
        }
    }
    val codec: String get() = track.codec
    val segmentCount: Int get() = track.segments.size
    val duration: Duration get() = starts.last()

    fun init(): ByteArray = initBytes.copyOf()
    fun initSegment(): List<IsoBox> = readBoxes(init())
    fun segmentStart(index: Int): Duration = starts[index.coerceIn(0, segmentCount)]
    fun segmentOrigin(segment: ByteArray): Duration? = fragmentMediaOrigin(initBytes, segment)
    fun extractCc1(segment: ByteArray): List<Cea608Packet> = extractFragmentCc1Packets(initBytes, segment)

    suspend fun read(index: Int): ByteArray {
        require(index in track.segments.indices) { "HLS: invalid segment index" }
        val bytes = fetchPiece(client, track.segments[index], options)
        val boxes = readBoxes(bytes)
        requireClearMedia(boxes)
        require(boxes.any { it.type == "moof" } && boxes.any { it.type == "mdat" }) { "HLS: invalid fMP4 fragment" }
        return bytes
    }
}
