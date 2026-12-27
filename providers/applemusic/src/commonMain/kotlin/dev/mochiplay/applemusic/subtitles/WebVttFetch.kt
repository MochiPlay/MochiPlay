package dev.mochiplay.applemusic.subtitles

import dev.mochiplay.applemusic.hls.ByteRange
import dev.mochiplay.applemusic.hls.EmptyResponseException
import dev.mochiplay.applemusic.hls.MasterPlaylist
import dev.mochiplay.applemusic.hls.fetchResource
import dev.mochiplay.applemusic.hls.parseMediaPlaylist
import dev.mochiplay.applemusic.hls.resourceUrl
import dev.mochiplay.applemusic.internal.http.AmHttpClient

data class WebVttFetchOptions(
    val headers: Map<String, String> = emptyMap(),
    val fetchPlaylist: (suspend (url: String) -> String)? = null,
    val webVtt: WebVttOptions = WebVttOptions(),
)

/** Keep segment text so the caller can rebase it later, once the video origin is known. */
suspend fun fetchHlsWebVttSegments(
    client: AmHttpClient,
    playlistUrl: String,
    options: WebVttFetchOptions = WebVttFetchOptions(),
): List<String> {
    val url = playlistUrl.trim()
    if (url.isEmpty()) return emptyList()
    val headers = options.headers.filterKeys { !it.equals("Range", ignoreCase = true) }
    val body = options.fetchPlaylist?.invoke(url) ?: fetchResource(client, url, headers = headers).decodeToString()
    if (body.removePrefix("\uFEFF").trimStart().startsWith("WEBVTT")) return listOf(body)
    val playlist = parseMediaPlaylist(body, url)
    val maps = mutableMapOf<Pair<String, ByteRange?>, String>()
    val result = mutableListOf<String>()
    for (segment in playlist.segments) {
        // MAP changes apply only to subsequent segments, and may reuse the same URI with another range.
        val header = if (segment.mapUri.isEmpty()) "" else {
            val mapUrl = resourceUrl(url, segment.mapUri)
            maps.getOrPut(mapUrl to segment.mapRange) {
                fetchResource(client, mapUrl, segment.mapRange, headers).decodeToString()
                    .removePrefix("\uFEFF").trimEnd('\r', '\n')
            }
        }
        val text = try {
            fetchResource(client, resourceUrl(url, segment.uri), segment.byteRange, headers).decodeToString()
        } catch (e: EmptyResponseException) {
            if (header.isNotEmpty() && segment.byteRange == null) continue
            throw e
        }
        result += if (header.isEmpty()) text else header + "\n\n" + text.removePrefix("\uFEFF")
    }
    return result
}

suspend fun fetchHlsWebVtt(
    client: AmHttpClient,
    playlistUrl: String,
    options: WebVttFetchOptions = WebVttFetchOptions(),
): List<Cue> = mergeWebVttSegments(fetchHlsWebVttSegments(client, playlistUrl, options), options.webVtt)

fun annotateClosedCaptionTracks(tracks: List<Track>, master: MasterPlaylist?, ccGroup: String = ""): List<Track> {
    if (master == null || tracks.isEmpty()) return tracks
    val renditions = master.closedCaptionRenditions(ccGroup).ifEmpty { master.closedCaptionRenditions() }
    return tracks.mapIndexed { index, track ->
        val rendition = renditions.getOrNull(index) ?: return@mapIndexed track
        track.copy(
            language = rendition.language.ifEmpty { track.language },
            name = rendition.name.ifEmpty { track.name },
            forced = rendition.forced,
        )
    }
}
