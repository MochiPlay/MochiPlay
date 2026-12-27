package dev.mochiplay.applemusic.cloudlibrary

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.UrlValidator
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import dev.mochiplay.applemusic.internal.plist.PlistValue
import dev.mochiplay.applemusic.mp4.readBoxes
import dev.mochiplay.applemusic.mp4.requireClearMedia
import kotlinx.coroutines.CancellationException
import kotlin.time.Clock

enum class AudioFormat(val extension: String, val codec: Long, val subtype: Long = 0) {
    AAC("m4a", 0x6d703461, 2), ALAC("m4a", 0x616c6163), MP3("mp3", 0x2e6d7033), FLAC("flac", 0x666c6163),
}

data class UploadMetadata(
    val title: String,
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val genre: String = "",
    val composer: String = "",
    val comment: String = "",
    val year: Int = 0,
    val trackNumber: Int = 0,
    val trackCount: Int = 0,
    val discNumber: Int = 0,
    val discCount: Int = 0,
    val compilation: Boolean = false,
    val durationMs: Long = 0,
    val sampleRate: Int = 0,
    val bitRateKbps: Int = 0,
    val filename: String = "",
    val persistentId: String = AmEncoding.toHex(AmCrypto.secureRandomBytes(8)).uppercase(),
    val addedAtSeconds: Long = Clock.System.now().epochSeconds,
    val modifiedAtSeconds: Long = addedAtSeconds,
) {
    init {
        require(title.isNotBlank() && durationMs in 0..UINT32_MAX && sampleRate >= 0 && bitRateKbps >= 0)
        require(listOf(year, trackNumber, trackCount, discNumber, discCount).all { it in 0..65535 })
        require(addedAtSeconds in 0..UINT32_MAX && modifiedAtSeconds in 0..UINT32_MAX)
        require(persistentId.matches(Regex("[A-F0-9]{16}")))
    }

    internal fun edit(id: Long) = TrackEdit(id, title, artist, album, albumArtist, genre, composer, comment,
        year, trackNumber, trackCount, discNumber, discCount, compilation)
}

class UploadRequest(val audio: ByteArray, val metadata: UploadMetadata, val artwork: ByteArray = byteArrayOf()) {
    val format: AudioFormat = when {
        audio.size >= 8 && audio.decodeToString(4, 8) == "ftyp" -> {
            val roots = readBoxes(audio)
            requireClearMedia(roots)
            require(roots.any { it.type == "mdat" && it.payloadSize > 0 }) { "Missing audio data" }
            val entry = roots.single { it.type == "moov" }.children().single { it.type == "trak" }
                .path("mdia", "minf", "stbl", "stsd")?.children()?.singleOrNull()
            when (entry?.type) {
                "mp4a" -> AudioFormat.AAC
                "alac" -> AudioFormat.ALAC
                else -> throw IllegalArgumentException("Expected a single AAC or ALAC audio track")
            }
        }
        audio.size > 4 && audio.decodeToString(0, 4) == "fLaC" -> AudioFormat.FLAC
        audio.size > 3 && (audio.decodeToString(0, 3) == "ID3" ||
            (audio[0].toInt() == -1 && audio[1].toInt() and 0xe6 == 0xe2)) -> AudioFormat.MP3
        else -> throw IllegalArgumentException("Expected M4A, FLAC or MP3 audio")
    }

    fun trackDeclaration(): PlistValue.Dict = with(metadata) {
        PlistValue.Dict(mapOf(
            "persistent-id" to persistentId, "item-name" to title, "artist-name" to artist,
            "playlist-name" to album, "playlist-artist-name" to albumArtist, "genre-name" to genre,
            "composer" to composer, "comment" to comment, "year" to year, "track-number" to trackNumber,
            "track-count" to trackCount, "disc-number" to discNumber, "disc-count" to discCount,
            "compilation" to compilation, "duration" to durationMs, "sample-rate" to sampleRate.toDouble(),
            "bit-rate" to bitRateKbps, "size" to audio.size, "format" to format.extension,
            "filename" to filename.ifBlank { "$title.${format.extension}" }, "audio-codec" to format.codec,
            "audio-codec-sub-type" to format.subtype, "added-date" to PlistValue.DateVal(addedAtSeconds * 1000),
            "modified-date" to PlistValue.DateVal(modifiedAtSeconds * 1000), "artwork-size" to artwork.size,
            "kind" to "song", "item-checked" to true, "valid-fields" to 255, "album-rating-status" to 32,
            "cddb-fingerprint-not-avail" to true, "cddb-track-number" to maxOf(1, trackNumber),
            "parent-dir" to album, "grandparent-dir" to albumArtist.ifBlank { artist },
        ).mapValues { PlistValue.fromAny(it.value) })
    }
}

/** Issued by an authorized upload service. URLs may be sensitive; never log them. */
class UploadPart(
    val url: String,
    val offset: Int,
    val length: Int,
    headers: Map<String, String> = emptyMap(),
    val includeContentMd5: Boolean = false,
) {
    val headers = headers.toMap()
}

class UploadPlan(val cloudId: Long, audio: List<UploadPart>, artwork: List<UploadPart> = emptyList()) {
    val audio = audio.toList()
    val artwork = artwork.toList()
}

interface CloudUploadService {
    suspend fun prepare(identity: CloudIdentity, track: PlistValue.Dict): UploadPlan
    suspend fun complete(plan: UploadPlan, responseCodes: List<Int>)
}

data class UploadResult(val track: TrackItem, val revision: Long, val uploadedBytes: Int, val artworkBytes: Int)
class PartialUploadException(val cloudId: Long, val completed: Boolean, cause: Throwable) :
    RuntimeException("Cloud upload incomplete for $cloudId", cause)

private fun validateParts(parts: List<UploadPart>, size: Int) {
    var position = 0
    for (part in parts) {
        require(part.offset == position && part.length in 1..(size - position)) { "Invalid upload range" }
        position += part.length
        require(part.url.startsWith("https://") && '#' !in part.url)
        UrlValidator.validate(part.url, allowedHosts = setOf("blobstore.apple.com", "*.blobstore.apple.com"))
        for ((name, value) in part.headers) {
            require(name.lowercase() in setOf("content-type", "content-md5", "date", "content-range", "content-disposition"))
            require(value.none { it.isISOControl() })
            require(!part.includeContentMd5 || !name.equals("content-md5", true))
        }
    }
    require(position == size) { "Incomplete upload ranges" }
}

private suspend fun AmHttpClient.put(part: UploadPart, data: ByteArray): Int {
    val body = if (part.length == data.size) data else data.copyOfRange(part.offset, part.offset + part.length)
    val headers = if (part.includeContentMd5) part.headers + ("Content-MD5" to AmEncoding.base64Encode(AmCrypto.md5(body))) else part.headers
    val options = currentRequestOptions().copy(
        sign = false, includeCookies = false, followRedirects = false, maxRetries = 0, redactLogs = true,
    )
    val response = execute(AmRequest("PUT", part.url, headers, body, options))
    return try {
        if (!response.isSuccessful) throw CloudProtocolException("PUT", "Upload rejected", response.statusCode)
        response.statusCode
    } finally {
        response.close()
    }
}

/** Requires a separate, credential-free HTTP client. No automatic library deletion on failure. */
suspend fun CloudLibraryClient.upload(request: UploadRequest, service: CloudUploadService, blobClient: AmHttpClient): UploadResult {
    val identity = bootstrap()
    val before = daapSession().revision
    val plan = service.prepare(identity, request.trackDeclaration())
    val id = plan.cloudId
    require(id in 1..UINT32_MAX)
    validateParts(plan.audio, request.audio.size)
    validateParts(plan.artwork, request.artwork.size)
    val m = request.metadata
    val size = request.audio.size.toLong()
    var completed = false
    try {
        write("mebs", listOf(id)) {
            container("mlcl") {
                container("mlit") {
                    metadata(m.edit(id))
                    u32("astm", m.durationMs)
                    u32("assz", size)
                    u64("asls", size)
                    text("asfm", request.format.extension)
                    u32("ascd", request.format.codec)
                    u32("ascs", request.format.subtype)
                    u32("aeMk", 1)
                    u32("aeCS", request.artwork.size.toLong())
                    u32("asda", m.addedAtSeconds)
                    u32("meia", m.addedAtSeconds)
                    u32("asdm", m.modifiedAtSeconds)
                }
            }
        }
        val codes = plan.audio.map { blobClient.put(it, request.audio) } + plan.artwork.map { blobClient.put(it, request.artwork) }
        service.complete(plan, codes)
        completed = true
        var result = listTracksDelta(before)
        if (result.isDelta && result.tracks.none { it.cloudId == id }) result = listTracks()
        val track = result.tracks.firstOrNull { it.cloudId == id } ?: throw CloudProtocolException("items", "Uploaded track missing")
        return UploadResult(track, result.revision, request.audio.size, request.artwork.size)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw PartialUploadException(id, completed, e)
    }
}
