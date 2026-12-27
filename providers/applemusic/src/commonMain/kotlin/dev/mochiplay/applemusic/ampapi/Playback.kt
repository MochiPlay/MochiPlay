package dev.mochiplay.applemusic.ampapi

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.http.AmHttpException
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

const val PLAY_USER_HEADER = "X-Apple-Music-User-Token"
const val DEFAULT_WEB_PLAYBACK_URL = "https://play.music.apple.com/WebObjects/MZPlay.woa/wa/webPlayback"
const val DEFAULT_WEB_PLAYBACK_LICENSE_URL = "https://play.music.apple.com/WebObjects/MZPlay.woa/wa/acquireWebPlaybackLicense"

const val KEY_SYSTEM_FAIRPLAY = "com.apple.fps"
const val KEY_SYSTEM_PLAYREADY = "com.microsoft.playready"
const val KEY_SYSTEM_WIDEVINE = "com.widevine.alpha"

class LicenseError(
    val keySystem: String,
    val status: Int,
    val errorCode: String = "",
    val customerMessage: String = "",
) : RuntimeException(buildMessage(keySystem, status, errorCode, customerMessage)) {
    val nonRetryable: Boolean get() = true

    companion object {
        private fun buildMessage(keySystem: String, status: Int, errorCode: String, customerMessage: String): String {
            val sys = keySystem.ifBlank { "drm" }
            return buildString {
                append("ampapi: acquireWebPlaybackLicense (").append(sys).append(") rejected (status=").append(status)
                if (errorCode.isNotEmpty()) append(" errorCode=").append(errorCode)
                if (customerMessage.isNotEmpty()) append(": ").append(customerMessage)
                append(')')
            }
        }
    }
}

data class WebPlaybackVideo(
    val hlsPlaylistUrl: String,
    val keyCertUrl: String = "",
    val keyServerUrl: String = "",
)

data class UploadAssetInfo(
    val url: String,
    val fileExtension: String = "",
    val artworkUrl: String = "",
    val name: String = "",
    val artistName: String = "",
    val albumName: String = "",
    val albumArtist: String = "",
    val composerName: String = "",
    val genre: String = "",
    val trackNumber: Int = 0,
    val trackCount: Int = 0,
    val discNumber: Int = 0,
    val discCount: Int = 0,
    val year: Int = 0,
    val explicit: Int = 0,
    val durationMs: Int = 0,
    val bitRate: Int = 0,
    val sampleRate: Int = 0,
)

fun normalizeFailureType(raw: JsonElement?): String {
    if (raw == null || raw is JsonNull) return ""
    val primitive = raw as? JsonPrimitive ?: return ""
    val text = primitive.content.trim().trim('"')
    if (text.isEmpty() || text == "null") return ""
    if (!primitive.isString) {
        val longVal = primitive.longOrNull
        if (longVal != null) return if (longVal == 0L) "" else longVal.toString()
        val dbl = primitive.doubleOrNull
        if (dbl != null) return if (dbl == 0.0) "" else dbl.toLong().toString()
    }
    return text
}

fun checkPlaybackError(rawFailureType: JsonElement?, customerMessage: String = "", endpoint: String = "webPlayback"): PlaybackError? {
    val ft = normalizeFailureType(rawFailureType)
    if (ft.isEmpty()) return null
    val msg = customerMessage.trim()
    val detail = if (endpoint.isNotBlank() && msg.isNotEmpty()) "$endpoint: $msg" else msg.ifEmpty { endpoint }
    return PlaybackError(failureType = ft, customerMessage = detail)
}

private fun isWebPlaybackHlsUrl(raw: String): Boolean {
    val clean = raw.trim().substringBefore('?').substringBefore('#').lowercase()
    return clean.endsWith(".m3u8") || clean.endsWith(".m3u")
}

private fun isBlobstoreUrl(raw: String): Boolean {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("https://", ignoreCase = true)) return false
    val host = trimmed.removePrefix("https://").removePrefix("HTTPS://").substringBefore('/').substringBefore(':').lowercase()
    return host.endsWith(".blobstore.apple.com") || host.endsWith("-blobstore.apple.com")
}

/**
 * Authenticated JSON POST against Apple's webPlayback or acquireWebPlaybackLicense endpoint
 * using `X-Apple-Music-User-Token`, reusing [AmpClient]'s rate gate and headers.
 */
suspend fun AmpClient.postWebPlayback(
    endpoint: String = DEFAULT_WEB_PLAYBACK_URL,
    userToken: String = mediaUserToken,
    payload: JsonObject,
): JsonObject {
    validateMediaUserToken(userToken)
    val target = endpoint.trim().ifEmpty { DEFAULT_WEB_PLAYBACK_URL }
    require(target.startsWith("https://", ignoreCase = true)) { "HTTPS required for webPlayback endpoint" }
    val dev = config.developerToken.trim().ifEmpty {
        config.refreshDeveloperToken?.invoke()?.trim().orEmpty()
    }
    require(dev.isNotBlank()) { "Developer token required" }
    val headers = mapOf(
        "Authorization" to "Bearer $dev",
        PLAY_USER_HEADER to userToken.trim(),
        "Origin" to "https://music.apple.com",
        "Referer" to "https://music.apple.com/",
        "Accept" to "application/json",
        "Content-Type" to "application/json",
        "User-Agent" to "MochiPlay/1.0",
    )
    val request = AmRequest(
        method = "POST",
        url = target,
        headers = headers,
        body = payload.toString().encodeToByteArray(),
        options = currentRequestOptions().copy(maxRetries = 0, followRedirects = false, includeCookies = false, sign = false),
    )
    val response = config.http.executeStream(request)
    try {
        val raw = withContext(Dispatchers.Default) { response.boundedBody(16 shl 20) }
        if (!response.isSuccessful) {
            throw AmHttpException(response.statusCode, target, "Apple Music webPlayback HTTP ${response.statusCode}")
        }
        return if (raw.isEmpty()) JsonObject(emptyMap()) else Json.parseToJsonElement(raw.decodeToString()).jsonObject
    } finally {
        response.close()
    }
}

suspend fun AmpClient.uploadAssetInfo(
    libraryId: String,
    userToken: String = mediaUserToken,
    endpoint: String = DEFAULT_WEB_PLAYBACK_URL,
): UploadAssetInfo {
    val payload = buildJsonObject {
        put("universalLibraryId", libraryId.trim())
        put("isLibrary", true)
        if (language.isNotBlank()) put("language", language)
    }
    val out = postWebPlayback(endpoint, userToken, payload)
    checkPlaybackError(out["failureType"], out.str("customerMessage"), "webPlayback")?.let { throw it }
    val songs = out["songList"] as? JsonArray ?: JsonArray(emptyList())
    for (songEl in songs) {
        val song = songEl as? JsonObject ?: continue
        val artwork = song.str("artworkURL").trim()
        val assets = song["assets"] as? JsonArray ?: continue
        for (assetEl in assets) {
            val asset = assetEl as? JsonObject ?: continue
            val url = asset.str("URL").trim()
            val meta = asset["metadata"] as? JsonObject ?: continue
            val ext = meta.str("fileExtension").trim().lowercase()
            if (url.isEmpty() || ext.isEmpty() || ext == "m4p" || ext == "m4v") continue
            if (!isBlobstoreUrl(url)) continue
            var br = (meta["bitRate"] as? JsonPrimitive)?.intOrNull ?: 0
            if (br in 1..9999) br *= 1000
            return UploadAssetInfo(
                url = url,
                fileExtension = ext,
                artworkUrl = artwork,
                name = meta.str("itemName").trim(),
                artistName = meta.str("artistName").trim(),
                albumName = meta.str("playlistName").trim(),
                albumArtist = meta.str("playlistArtistName").trim(),
                composerName = meta.str("composerName").trim(),
                genre = meta.str("genre").trim(),
                trackNumber = (meta["trackNumber"] as? JsonPrimitive)?.intOrNull ?: 0,
                trackCount = (meta["trackCount"] as? JsonPrimitive)?.intOrNull ?: 0,
                discNumber = (meta["discNumber"] as? JsonPrimitive)?.intOrNull ?: 0,
                discCount = (meta["discCount"] as? JsonPrimitive)?.intOrNull ?: 0,
                year = (meta["year"] as? JsonPrimitive)?.intOrNull ?: 0,
                explicit = (meta["explicit"] as? JsonPrimitive)?.intOrNull ?: 0,
                durationMs = (meta["duration"] as? JsonPrimitive)?.intOrNull ?: 0,
                bitRate = br,
                sampleRate = (meta["sampleRate"] as? JsonPrimitive)?.intOrNull ?: 0,
            )
        }
    }
    throw IllegalStateException("Apple Music webPlayback returned no unencrypted upload asset")
}

suspend fun AmpClient.uploadAsset(
    libraryId: String,
    userToken: String = mediaUserToken,
    endpoint: String = DEFAULT_WEB_PLAYBACK_URL,
): String = uploadAssetInfo(libraryId, userToken, endpoint).url

suspend fun AmpClient.webPlaybackMusicVideo(
    adamId: String,
    userToken: String = mediaUserToken,
    endpoint: String = DEFAULT_WEB_PLAYBACK_URL,
): WebPlaybackVideo {
    val cleanId = adamId.trim()
    require(cleanId.isNotEmpty()) { "empty adamID" }
    val out = postWebPlayback(endpoint, userToken, buildJsonObject { put("salableAdamId", cleanId) })
    checkPlaybackError(out["failureType"], out.str("customerMessage"), "webPlayback")?.let { throw it }

    val data = out["data"] as? JsonArray ?: JsonArray(emptyList())
    for (itemEl in data) {
        val attrs = (itemEl as? JsonObject)?.get("attributes") as? JsonObject ?: continue
        val hls = attrs.str("hls").trim()
        if (hls.isNotEmpty()) return WebPlaybackVideo(hlsPlaylistUrl = hls)
        val assets = attrs["assets"] as? JsonArray ?: continue
        for (aEl in assets) {
            val a = aEl as? JsonObject ?: continue
            if (a.str("flavor").trim() == "28:ctrp256") {
                val u = a.str("URL").trim()
                if (u.isNotEmpty()) return WebPlaybackVideo(hlsPlaylistUrl = u)
            }
        }
    }
    val songList = out["songList"] as? JsonArray ?: JsonArray(emptyList())
    for (songEl in songList) {
        val song = songEl as? JsonObject ?: continue
        var master = song.str("hls-playlist-url").trim().ifEmpty { song.str("mp-hls-playlist-url").trim() }
        if (master.isEmpty()) {
            val assets = song["assets"] as? JsonArray ?: JsonArray(emptyList())
            for (aEl in assets) {
                val u = (aEl as? JsonObject)?.str("URL")?.trim().orEmpty()
                if (u.isNotEmpty() && isWebPlaybackHlsUrl(u)) {
                    master = u
                    break
                }
            }
        }
        if (master.isNotEmpty()) {
            return WebPlaybackVideo(
                hlsPlaylistUrl = master,
                keyCertUrl = song.str("hls-key-cert-url").trim(),
                keyServerUrl = song.str("hls-key-server-url").trim(),
            )
        }
    }
    if (data.isEmpty() && songList.isEmpty()) {
        throw IllegalStateException("webPlayback music video: empty songList response")
    }
    throw IllegalStateException("Apple Music webPlayback returned no HLS playlist for music video")
}

suspend fun AmpClient.acquireWebPlaybackLicense(
    adamId: String,
    keySystem: String,
    keyUri: String,
    challenge: ByteArray,
    userToken: String = mediaUserToken,
    isLibrary: Boolean = false,
    endpoint: String = DEFAULT_WEB_PLAYBACK_LICENSE_URL,
): ByteArray {
    val cleanAdam = adamId.trim()
    val cleanSystem = keySystem.trim()
    val cleanUri = keyUri.trim()
    require(cleanAdam.isNotEmpty() && cleanSystem.isNotEmpty() && cleanUri.isNotEmpty() && challenge.isNotEmpty()) {
        "acquireWebPlaybackLicense requires adamId, keySystem, keyUri, and challenge"
    }
    val payload = buildJsonObject {
        put("adamId", cleanAdam)
        put("challenge", AmEncoding.base64Encode(challenge))
        put("isLibrary", isLibrary)
        put("key-system", cleanSystem)
        put("uri", cleanUri)
        put("user-initiated", true)
    }
    val out = postWebPlayback(endpoint, userToken, payload)
    checkPlaybackError(out["failureType"], out.str("customerMessage"), "acquireWebPlaybackLicense")?.let { throw it }

    val status = (out["status"] as? JsonPrimitive)?.intOrNull ?: 0
    val errCode = normalizeFailureType(out["errorCode"]).let { if (it == "0") "" else it }
    val msg = out.str("customerMessage").trim()
    if (status != 0) {
        when {
            status == 2002 || status == 3076 || status == 3077 ->
                throw PlaybackError(status.toString(), if (msg.isNotEmpty()) "acquireWebPlaybackLicense: $msg" else "acquireWebPlaybackLicense")
            errCode == "2002" || errCode == "3076" || errCode == "3077" ->
                throw PlaybackError(errCode, if (msg.isNotEmpty()) "acquireWebPlaybackLicense: $msg" else "acquireWebPlaybackLicense")
            else -> throw LicenseError(cleanSystem, status, errCode, msg)
        }
    }
    val lic = out.str("license").trim()
    if (lic.isEmpty()) {
        throw LicenseError(cleanSystem, status, errCode, msg.ifEmpty { "empty license response" })
    }
    return AmEncoding.base64Decode(lic)
}
