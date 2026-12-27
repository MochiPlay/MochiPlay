package dev.mochiplay.applemusic.wrapper

import dev.mochiplay.applemusic.ampapi.isCatalogId
import dev.mochiplay.applemusic.ampapi.obj
import dev.mochiplay.applemusic.ampapi.str
import dev.mochiplay.applemusic.ampapi.strings
import dev.mochiplay.applemusic.classic.ClassicAssetInfo
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.UrlValidator
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

const val PREFETCH_KEY_URI = "skd://itunes.apple.com/P000000000/s1/e1"
const val PREFETCH_ADAM_ID = "0"

data class WrapperInstance(
    val id: String,
    val baseUrl: String = "",
    val regions: List<String> = emptyList(),
    val healthy: Boolean = true,
    val activeRequests: Int = 0,
)

data class WrapperM3u8Response(
    val playlistUrl: String,
    val playlistBody: String = "",
    val storefront: String = "",
    val instanceId: String = "",
)

data class WrapperKeyResponse(
    val keyUri: String,
    val format: String = "",
    val payloadBase64: String = "",
    val ivHex: String = "",
    val instanceId: String = "",
)

data class WrapperWebPlaybackResponse(
    val hlsPlaylistUrl: String = "",
    val keyCertUrl: String = "",
    val keyServerUrl: String = "",
    val raw: JsonObject = JsonObject(emptyMap()),
)

data class WrapperLicenseResponse(
    val license: ByteArray,
    val keySystem: String,
)

fun normalizeLicenseDrmType(raw: String): String? = when (raw.trim().lowercase()) {
    "wv", "widevine", "com.widevine.alpha" -> "wv"
    "pr", "playready", "com.microsoft.playready" -> "pr"
    "fps", "fairplay", "com.apple.fps", "com.apple.fps.1_0" -> "fps"
    else -> null
}

fun Capabilities.supportsCompactKey(): Boolean = raw.strings("keyFormats").any { it.equals("aes128cbc", true) }
fun Capabilities.supportsWebPlayback(): Boolean = supports("webPlayback")
fun Capabilities.supportsClassic(): Boolean = supports("classic")
fun Capabilities.supportsMvFairPlayKey(): Boolean = supports("mvFairPlayKey")
fun Capabilities.supportsLicense(keySystem: String = ""): Boolean {
    if (!supports("license")) return false
    val types = raw.strings("licenseDrmTypes").mapNotNull(::normalizeLicenseDrmType)
    if (keySystem.isBlank()) return types.any { it == "wv" || it == "pr" }
    val want = normalizeLicenseDrmType(keySystem) ?: return false
    return want in types
}

/**
 * Multi-instance wrapper route scheduler matching `wrapper/client.go`.
 * Routes requests by storefront/region with round-robin balancing across healthy instances.
 */
class WrapperRouter(
    private val http: AmHttpClient,
    private val instances: List<WrapperInstance>,
    private val tokenProvider: suspend () -> String = { "" },
    private val userAgent: String = "MochiPlay/1.0",
) {
    private val lock = Mutex()
    private var cursor = 0
    private val health = instances.associate { it.id to it.healthy }.toMutableMap()

    suspend fun selectInstance(region: String = ""): WrapperInstance {
        require(instances.isNotEmpty()) { "No wrapper instances configured" }
        val wantRegion = region.trim().lowercase()
        return lock.withLock {
            val pool = instances.filter { health[it.id] != false }
                .ifEmpty { instances }
            val matching = if (wantRegion.isNotEmpty()) {
                pool.filter { inst -> inst.regions.isEmpty() || inst.regions.any { it.equals(wantRegion, true) } }
                    .ifEmpty { pool }
            } else {
                pool
            }
            val chosen = matching[cursor.mod(matching.size)]
            cursor = (cursor + 1) and 0x7FFF_FFFF
            chosen
        }
    }

    suspend fun markHealth(instanceId: String, healthy: Boolean) = lock.withLock {
        health[instanceId] = healthy
    }

    suspend fun m3u8(adamId: String, region: String = "", query: Map<String, String> = emptyMap()): WrapperM3u8Response {
        require(isCatalogId(adamId)) { "Invalid catalog ID" }
        val effRegion = region.ifBlank { regionFromContext() }
        val inst = selectInstance(effRegion)
        val params = buildMap {
            put("adamId", adamId)
            if (effRegion.isNotBlank()) put("region", effRegion)
            putAll(query)
        }
        val data = callInstance(inst, "/m3u8", params, null)
        val playlistUrl = data.str("m3u8").ifBlank { data.str("url") }
        if (playlistUrl.isNotBlank() && !playlistUrl.startsWith("#EXTM3U")) {
            UrlValidator.validate(playlistUrl, allowLoopback = false)
        }
        return WrapperM3u8Response(
            playlistUrl = if (playlistUrl.startsWith("#EXTM3U")) "" else playlistUrl,
            playlistBody = if (playlistUrl.startsWith("#EXTM3U")) playlistUrl else data.str("body"),
            storefront = data.str("storefront").ifBlank { effRegion },
            instanceId = inst.id,
        )
    }

    suspend fun key(adamId: String, keyUri: String, region: String = ""): WrapperKeyResponse {
        require(adamId == PREFETCH_ADAM_ID || isCatalogId(adamId)) { "Invalid catalog ID" }
        require(keyUri.startsWith("skd://") || keyUri.startsWith("http://") || keyUri.startsWith("https://")) {
            "Invalid key URI"
        }
        val effRegion = region.ifBlank { regionFromContext() }
        val inst = selectInstance(effRegion)
        val params = buildMap {
            put("adamId", adamId)
            put("uri", keyUri)
            if (effRegion.isNotBlank()) put("region", effRegion)
        }
        val data = callInstance(inst, "/key", params, null)
        return WrapperKeyResponse(
            keyUri = keyUri,
            format = data.str("format"),
            payloadBase64 = data.str("key").ifBlank { data.str("payload") },
            ivHex = data.str("iv"),
            instanceId = inst.id,
        )
    }

    suspend fun classic(adamId: String, region: String = ""): List<ClassicAssetInfo> {
        require(isCatalogId(adamId)) { "Invalid catalog ID" }
        val effRegion = region.ifBlank { regionFromContext() }
        val inst = selectInstance(effRegion)
        val params = buildMap {
            put("adamId", adamId)
            if (effRegion.isNotBlank()) put("region", effRegion)
        }
        val data = callInstance(inst, "/classic", params, null)
        val assets = (data["assets"] as? JsonArray) ?: return emptyList()
        return assets.filterIsInstance<JsonObject>().mapNotNull { item ->
            val url = item.str("url").ifBlank { item.str("URL") }
            if (url.isNotBlank()) UrlValidator.validate(url, allowLoopback = false)
            ClassicAssetInfo(
                id = item.str("id").ifBlank { adamId },
                title = item.str("title"),
                url = url,
                codec = item.str("codec"),
                bitrate = (item["bitrate"] as? JsonPrimitive)?.intOrNull ?: 0,
                sampleRate = (item["sampleRate"] as? JsonPrimitive)?.intOrNull ?: 0,
                bitDepth = (item["bitDepth"] as? JsonPrimitive)?.intOrNull ?: 0,
                durationMs = (item["durationMs"] as? JsonPrimitive)?.longOrNull ?: 0L,
                sizeBytes = (item["sizeBytes"] as? JsonPrimitive)?.longOrNull ?: 0L,
                md5 = item.str("md5"),
                isVideo = item.str("isVideo") == "true",
                isProtected = item.str("isProtected") != "false",
                qualityTier = item.str("qualityTier"),
                trackKinds = item.strings("trackKinds"),
            )
        }
    }

    suspend fun webPlayback(adamId: String, region: String = ""): WrapperWebPlaybackResponse {
        require(isCatalogId(adamId)) { "Invalid catalog ID" }
        val effRegion = region.ifBlank { regionFromContext() }
        val inst = selectInstance(effRegion)
        val params = buildMap {
            put("adamId", adamId)
            if (effRegion.isNotBlank()) put("region", effRegion)
        }
        val data = callInstance(inst, "/webplayback", params, null)
        val hls = data.str("hlsPlaylistUrl").ifBlank { data.str("hls-playlist-url") }
        if (hls.isNotBlank()) UrlValidator.validate(hls, allowLoopback = false)
        return WrapperWebPlaybackResponse(
            hlsPlaylistUrl = hls,
            keyCertUrl = data.str("keyCertUrl").ifBlank { data.str("hls-key-cert-url") },
            keyServerUrl = data.str("keyServerUrl").ifBlank { data.str("hls-key-server-url") },
            raw = data,
        )
    }

    suspend fun mv(adamId: String, region: String = ""): WrapperWebPlaybackResponse {
        require(isCatalogId(adamId)) { "Invalid catalog ID" }
        val effRegion = region.ifBlank { regionFromContext() }
        val inst = selectInstance(effRegion)
        val params = buildMap {
            put("adamId", adamId)
            if (effRegion.isNotBlank()) put("region", effRegion)
        }
        val data = callInstance(inst, "/mv", params, null)
        val hls = data.str("hlsPlaylistUrl").ifBlank { data.str("hls-playlist-url").ifBlank { data.str("url") } }
        if (hls.isNotBlank()) UrlValidator.validate(hls, allowLoopback = false)
        return WrapperWebPlaybackResponse(
            hlsPlaylistUrl = hls,
            keyCertUrl = data.str("keyCertUrl"),
            keyServerUrl = data.str("keyServerUrl"),
            raw = data,
        )
    }

    suspend fun license(
        adamId: String,
        keySystem: String,
        keyUri: String,
        challenge: ByteArray,
        region: String = "",
    ): WrapperLicenseResponse {
        val drm = normalizeLicenseDrmType(keySystem)
            ?: throw IllegalArgumentException("Unsupported DRM type: $keySystem")
        val effRegion = region.ifBlank { regionFromContext() }
        val inst = selectInstance(effRegion)
        val body = buildJsonObject {
            put("adamId", adamId)
            put("drmType", drm)
            put("uri", keyUri)
            put("challenge", AmEncoding.base64Encode(challenge))
            if (effRegion.isNotBlank()) put("region", effRegion)
        }
        val data = callInstance(inst, "/license", emptyMap(), body)
        val encoded = data.str("license")
        require(encoded.isNotBlank()) { "Missing license in wrapper response" }
        return WrapperLicenseResponse(
            license = AmEncoding.base64Decode(encoded),
            keySystem = keySystem,
        )
    }

    private suspend fun callInstance(
        instance: WrapperInstance,
        endpoint: String,
        query: Map<String, String>,
        body: JsonObject?,
    ): JsonObject {
        val base = validateConnectServer(instance.baseUrl)
        val tok = tokenProvider().trim()
        val headers = buildMap {
            if (tok.isNotEmpty()) put("Authorization", "Bearer $tok")
            put("User-Agent", userAgent)
            put("Accept", "application/json")
            if (body != null) put("Content-Type", "application/json")
        }
        val url = if (query.isEmpty()) {
            base + endpoint
        } else {
            base + endpoint + "?" + query.entries.joinToString("&") { (k, v) ->
                "${encodeQuery(k)}=${encodeQuery(v)}"
            }
        }
        val req = AmRequest(
            method = if (body == null) "GET" else "POST",
            url = url,
            headers = headers,
            body = body?.toString()?.encodeToByteArray(),
            options = currentRequestOptions().copy(maxRetries = 0, followRedirects = false, sign = false, includeCookies = false),
        )
        val resp = http.executeStream(req)
        try {
            val raw = withContext(Dispatchers.Default) { resp.readAllBytes() }
            if (resp.statusCode >= 500) markHealth(instance.id, false)
            val envelope = try {
                Json.parseToJsonElement(raw.decodeToString()) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            }
            val code = envelope?.str("code")?.toIntOrNull() ?: -1
            if (resp.statusCode != 200 || code != 0 || envelope == null) {
                throw ReplyError(endpoint, resp.statusCode, code, envelope?.str("msg").orEmpty())
            }
            markHealth(instance.id, true)
            return envelope.obj("data")
        } finally {
            resp.close()
        }
    }

    private fun encodeQuery(value: String): String = buildString {
        for (b in value.encodeToByteArray()) {
            val v = b.toInt() and 0xFF
            val c = v.toChar()
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_' || c == '.' || c == '~') {
                append(c)
            } else {
                append('%')
                append("0123456789ABCDEF"[v ushr 4])
                append("0123456789ABCDEF"[v and 0x0F])
            }
        }
    }
}
