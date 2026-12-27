package dev.mochiplay.applemusic.hls

import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.AmResponse
import dev.mochiplay.applemusic.internal.http.HttpRange
import dev.mochiplay.applemusic.internal.http.MediaHttp
import dev.mochiplay.applemusic.internal.http.UrlValidator
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import dev.mochiplay.applemusic.mp4.readBoxes
import dev.mochiplay.applemusic.mp4.requireClearMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

class EmptyResponseException : IllegalStateException("HLS: empty response")

private const val MAX_PLAYLIST_BYTES = 4L shl 20
private const val MAX_FILE_BYTES = 64L shl 20

/** The buffer is borrowed only for the duration of [write]. */
suspend fun streamResource(
    client: AmHttpClient,
    url: String,
    byteRange: ByteRange? = null,
    headers: Map<String, String> = emptyMap(),
    maxBytes: Long = MAX_FILE_BYTES,
    write: suspend (buffer: ByteArray, offset: Int, length: Int) -> Unit,
): Long = transfer(client, url, byteRange, headers, maxBytes, write = write)

private suspend fun transfer(
    client: AmHttpClient,
    url: String,
    range: ByteRange?,
    headers: Map<String, String>,
    maxBytes: Long,
    allowWholeFile: Boolean = false,
    onUrl: (String) -> Unit = {},
    write: suspend (ByteArray, Int, Int) -> Unit,
): Long = withContext(Dispatchers.Default) {
    UrlValidator.validate(url)
    require(maxBytes > 0 && (range == null || range.length <= maxBytes)) { "HLS: transfer exceeds size limit" }
    val outbound = headers.filterKeys {
        !it.equals("Range", true) && !it.equals("Accept-Encoding", true) &&
            !it.equals("Authorization", true) && !it.equals("Cookie", true)
    }.toMutableMap()
    outbound["Accept-Encoding"] = "identity"
    if (range != null) outbound["Range"] = HttpRange.format(range.offset, range.length)
    val options = currentRequestOptions().copy(sign = false, includeCookies = false)
    val response = client.executeStream(AmRequest(url = url, headers = outbound, options = options))
    try {
        onUrl(response.url.ifBlank { url })
        val fallback = range != null && allowWholeFile && response.statusCode == 200
        val expectedCode = if (range == null || fallback) 200 else 206
        if (response.statusCode != expectedCode) throw MediaHttp.failure(response)
        val length = response.header("Content-Length")?.let { value ->
            requireNotNull(value.trim().toLongOrNull()?.takeIf { it >= 0 }) { "HLS: invalid Content-Length" }
        }
        if (range != null && !fallback) {
            HttpRange.validate(response.header("Content-Range").orEmpty(), range.offset, range.length)
            require(length == null || length == range.length) { "HLS: range length mismatch" }
        }
        if (fallback) {
            require(length == null || length >= requireNotNull(range).endExclusive) { "HLS: truncated video file" }
        }
        val expected = range?.length ?: length
        require(expected == null || expected <= maxBytes) { "HLS: response exceeds size limit" }
        val count = response.copyPayload(if (fallback) range else null, expected ?: maxBytes, write)
        check(expected == null || count == expected) { "HLS: truncated response" }
        if (count == 0L) throw EmptyResponseException()
        count
    } finally {
        response.close()
    }
}

/** A 200 fallback is only valid for video downloads; strict resource reads require a matching 206. */
private suspend fun AmResponse.copyPayload(
    slice: ByteRange?,
    limit: Long,
    write: suspend (ByteArray, Int, Int) -> Unit,
): Long {
    val read = readChunk
    val buffer = if (read == null) body else ByteArray(32 * 1024)
    var skip = slice?.offset ?: 0L
    var written = 0L
    while (true) {
        coroutineContext.ensureActive()
        val count = read?.invoke(buffer, 0, buffer.size) ?: buffer.size
        if (count < 0 || count == 0 && read == null) break
        check(count in 1..buffer.size) { "HLS: invalid stream read" }
        val offset = minOf(skip, count.toLong()).toInt()
        skip -= offset
        val available = count - offset
        val n = minOf(available.toLong(), limit - written).toInt()
        require(slice != null || n == available) { "HLS: response exceeds requested length" }
        if (n > 0) write(buffer, offset, n)
        written += n
        if (read == null || slice != null && written == limit) break
    }
    return written
}

private class Payload(private val limit: Long) {
    init { require(limit in 1L..Int.MAX_VALUE.toLong()) { "HLS: invalid buffer limit" } }
    private var data = ByteArray(0)
    var size: Int = 0
        private set

    fun append(buffer: ByteArray, offset: Int, count: Int) {
        val end = size.toLong() + count
        require(end <= limit) { "HLS: buffer limit exceeded" }
        if (end > data.size) data = data.copyOf(maxOf(end, minOf(limit, data.size * 2L)).toInt())
        buffer.copyInto(data, size, offset, offset + count)
        size = end.toInt()
    }

    fun bytes(): ByteArray = if (size == data.size) data else data.copyOf(size)
}

suspend fun fetchResource(
    client: AmHttpClient,
    url: String,
    byteRange: ByteRange? = null,
    headers: Map<String, String> = emptyMap(),
    maxBytes: Long = MAX_FILE_BYTES,
): ByteArray {
    val buffer = Payload(maxBytes)
    streamResource(client, url, byteRange, headers, maxBytes, buffer::append)
    return buffer.bytes()
}

private suspend fun <T> fetchPlaylist(
    client: AmHttpClient,
    url: String,
    headers: Map<String, String>,
    maxBytes: Long,
    parse: (String, String) -> T,
): T {
    var baseUrl = url
    val buffer = Payload(maxBytes)
    transfer(client, url, null, headers, maxBytes, onUrl = { baseUrl = it }, write = buffer::append)
    val body = buffer.bytes().decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF").trimStart()
    require(body.lineSequence().first().trimEnd() == "#EXTM3U") { "HLS: invalid playlist header" }
    return parse(body, baseUrl)
}

suspend fun fetchMasterPlaylist(
    client: AmHttpClient,
    url: String,
    headers: Map<String, String> = emptyMap(),
    maxBytes: Long = MAX_PLAYLIST_BYTES,
): MasterPlaylist = fetchPlaylist(client, url, headers, maxBytes, ::parseMasterPlaylist)

suspend fun fetchMediaPlaylist(
    client: AmHttpClient,
    url: String,
    headers: Map<String, String> = emptyMap(),
    maxBytes: Long = MAX_PLAYLIST_BYTES,
): MediaPlaylist = fetchPlaylist(client, url, headers, maxBytes, ::parseMediaPlaylist)

data class VideoDownloadOptions(
    val headers: Map<String, String> = emptyMap(),
    val maxPlaylistBytes: Long = 1L shl 20,
    val maxFileBytes: Long = MAX_FILE_BYTES,
    val stallTimeoutMs: Long = 0L,
)

suspend fun fetchVideoMaster(
    client: AmHttpClient,
    url: String,
    options: VideoDownloadOptions = VideoDownloadOptions(),
): List<VideoVariant> = fetchPlaylist(client, url, options.headers, options.maxPlaylistBytes, ::parseVideoMaster)

suspend fun fetchVideoMedia(
    client: AmHttpClient,
    url: String,
    options: VideoDownloadOptions = VideoDownloadOptions(),
): VideoMediaPlaylist = fetchPlaylist(client, url, options.headers, options.maxPlaylistBytes, ::parseVideoMedia)

suspend fun downloadVideoVariant(
    client: AmHttpClient,
    variant: VideoVariant,
    options: VideoDownloadOptions = VideoDownloadOptions(),
): ByteArray = downloadVideoMedia(client, fetchVideoMedia(client, variant.uri, options), options)

/** Validate the complete animated-cover MP4 before exposing any bytes to the caller. */
suspend fun downloadVideoMedia(
    client: AmHttpClient,
    media: VideoMediaPlaylist,
    options: VideoDownloadOptions = VideoDownloadOptions(),
): ByteArray {
    require(media.pieces.isNotEmpty()) { "HLS: no video pieces" }
    val buffer = Payload(options.maxFileBytes)
    val request = currentRequestOptions()
    val timeout = options.stallTimeoutMs.takeIf { it > 0 } ?: request.timeoutMs
    withContext(request.copy(timeoutMs = timeout)) {
        for (piece in media.pieces) {
            transfer(client, piece.uri, piece.byteRange, options.headers, options.maxFileBytes - buffer.size,
                allowWholeFile = true, write = buffer::append)
        }
    }
    val bytes = buffer.bytes()
    requireClearMedia(readBoxes(bytes))
    return bytes
}
