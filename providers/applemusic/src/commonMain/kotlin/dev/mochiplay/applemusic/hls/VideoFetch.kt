package dev.mochiplay.applemusic.hls

import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmHttpException
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.UrlValidator
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class FetchedMediaSegment(
    val index: Int,
    val uri: String,
    val data: ByteArray,
    val key: DrmKey? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is FetchedMediaSegment && index == other.index && uri == other.uri &&
            data.contentEquals(other.data) && key == other.key

    override fun hashCode(): Int {
        var r = index
        r = 31 * r + uri.hashCode()
        r = 31 * r + data.contentHashCode()
        r = 31 * r + (key?.hashCode() ?: 0)
        return r
    }
}

/**
 * Fetches an HLS media playlist and its initialization / media segments with optional
 * byte-range headers and strict URL validation. Mirrors `hls/{video_fetch,audio}.go`.
 */
suspend fun fetchEncryptedMediaPlaylist(
    http: AmHttpClient,
    playlistUrl: String,
    headers: Map<String, String> = emptyMap(),
): EncryptedMediaPlaylist {
    val safeUrl = UrlValidator.validate(playlistUrl, allowLoopback = true)
    val req = AmRequest(
        method = "GET",
        url = safeUrl,
        headers = headers,
        options = currentRequestOptions().copy(followRedirects = true, includeCookies = false, sign = false),
    )
    val resp = http.executeStream(req)
    val body = try {
        if (!resp.isSuccessful) {
            throw AmHttpException(resp.statusCode, safeUrl, "hls: fetch playlist HTTP ${resp.statusCode}")
        }
        withContext(Dispatchers.Default) { resp.readAllBytes().decodeToString() }
    } finally {
        resp.close()
    }
    return parseEncryptedMediaPlaylist(body, safeUrl)
}

suspend fun fetchHlsResource(
    http: AmHttpClient,
    url: String,
    byteRange: HlsByteRange? = null,
    headers: Map<String, String> = emptyMap(),
): ByteArray {
    val safeUrl = UrlValidator.validate(url, allowLoopback = true)
    val reqHeaders = if (byteRange != null) {
        val end = byteRange.offset + byteRange.length - 1
        headers + ("Range" to "bytes=${byteRange.offset}-$end")
    } else {
        headers
    }
    val req = AmRequest(
        method = "GET",
        url = safeUrl,
        headers = reqHeaders,
        options = currentRequestOptions().copy(followRedirects = true, includeCookies = false, sign = false),
    )
    val resp = http.executeStream(req)
    try {
        if (!resp.isSuccessful) {
            throw AmHttpException(resp.statusCode, safeUrl, "hls: fetch resource HTTP ${resp.statusCode}")
        }
        return withContext(Dispatchers.Default) { resp.readAllBytes() }
    } finally {
        resp.close()
    }
}

suspend fun fetchInitSegment(
    http: AmHttpClient,
    playlist: EncryptedMediaPlaylist,
    headers: Map<String, String> = emptyMap(),
): ByteArray? {
    if (playlist.initUri.isBlank()) return null
    return fetchHlsResource(http, playlist.initUri, playlist.initRange, headers)
}

suspend fun fetchMediaSegments(
    http: AmHttpClient,
    playlist: EncryptedMediaPlaylist,
    headers: Map<String, String> = emptyMap(),
    onSegment: suspend (FetchedMediaSegment) -> Unit,
) {
    for ((idx, seg) in playlist.segments.withIndex()) {
        val bytes = fetchHlsResource(http, seg.uri, seg.byteRange, headers)
        onSegment(FetchedMediaSegment(idx, seg.uri, bytes, seg.key))
    }
}
