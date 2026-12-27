package dev.mochiplay.applemusic.ampapi

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.http.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import dev.mochiplay.applemusic.schedule.RequestGate
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlin.time.Clock
import kotlin.time.TimeSource

const val AMP_API = "https://amp-api.music.apple.com"
private const val EDGE_API = "https://amp-api-edge.music.apple.com"
private const val ORIGIN = "https://music.apple.com"

/** The host owns token issuance and must scope both refresh callbacks to one account. */
class AmpConfig(
    val http: AmHttpClient,
    val developerToken: String,
    val mediaUserToken: String = "",
    val storefront: String = "us",
    val language: String = "",
    val omitDefaultLanguage: Boolean = false,
    val includeMusicVideos: Boolean = false,
    val refreshDeveloperToken: (suspend () -> String)? = null,
    val refreshUserToken: (suspend () -> String)? = null,
    val maxParallel: Int = 4,
    val requestsPerSecond: Int = 4,
    val burst: Int = 6,
    val useEdge: Boolean = true,
)

/** Expiration hint only. Parsing the claims does not authenticate a JWT. */
fun parseJwtExpiry(token: String): Long? = try {
    val parts = token.split('.')
    if (parts.size != 3) null else {
        val claims = AmEncoding.base64UrlDecode(parts[1]).decodeToString()
        Json.parseToJsonElement(claims).jsonObject.str("exp").toLongOrNull()
    }
} catch (_: IllegalArgumentException) { null }

fun validateMediaUserToken(token: String) {
    require(token.trim().matches(Regex("[A-Za-z0-9+/=_-]{16,4096}"))) { "Invalid media user token" }
}


private class Credential(initial: String, private val refresh: (suspend () -> String)?, private val user: Boolean) {
    private val lock = Mutex()
    private val state = MutableStateFlow(initial.trim())
    val current get() = state.value
    private var expiry = parseJwtExpiry(current)
    private var loadedAt = TimeSource.Monotonic.markNow()

    suspend fun get(rejected: String? = null): String = lock.withLock {
        val expired = !user && (loadedAt.elapsedNow().inWholeHours >= 12 ||
            (expiry ?: Long.MAX_VALUE) <= Clock.System.now().epochSeconds + 60)
        if (refresh != null && (if (rejected == null) current.isEmpty() || expired else current == rejected)) {
            val next = refresh.invoke().trim()
            if (next.isNotBlank()) {
                if (user) validateMediaUserToken(next)
                require(next.all { it.code in 33..126 }) { "Invalid token" }
                state.value = next
                expiry = parseJwtExpiry(next)
                loadedAt = TimeSource.Monotonic.markNow()
            }
        }
        current
    }
}

class AmpClient(internal val config: AmpConfig) {
    val storefront = storefrontCode(config.storefront)
    val language = config.language.trim().ifEmpty { if (config.omitDefaultLanguage) "" else "en-US" }
    private val developer = Credential(config.developerToken, config.refreshDeveloperToken, false)
    private val user = Credential(config.mediaUserToken, config.refreshUserToken, true)
    val mediaUserToken: String get() = user.current
    private val gate = RequestGate(config.maxParallel, config.requestsPerSecond, config.burst)
    internal val storefronts = StorefrontCache()

    init {
        require(developer.current.isNotEmpty() || config.refreshDeveloperToken != null) { "Developer token required" }
        require(developer.current.all { it.code in 33..126 }) { "Invalid developer token" }
        if (mediaUserToken.isNotEmpty()) validateMediaUserToken(mediaUserToken)
    }

    private fun relativePath(path: String): String {
        val relative = path.removePrefix(AMP_API).removePrefix(EDGE_API)
        require(relative.startsWith("/v1/") && relative.none { it.code < 32 || it == '#' || it == '\\' }) {
            "Untrusted Apple Music request URL"
        }
        return relative
    }

    suspend fun doRaw(
        path: String, query: Map<String, String> = emptyMap(), method: String = "GET", body: JsonElement? = null,
        userToken: String = mediaUserToken, omitDefaultLanguage: Boolean = false,
        allowAnonymousFallback: Boolean = false, retry429: Boolean = method == "GET",
    ): AmResponse {
        val opts = currentRequestOptions()
        val read = method == "GET" || method == "HEAD"
        val params = if (omitDefaultLanguage || language.isEmpty()) query else mapOf("l" to language) + query
        val target = continueNextUrl(relativePath(path), params)
        val route = target.substringBefore('?')
        val personal = route.startsWith("/v1/me/") || route == "/v1/me" || route.endsWith("/lyrics") || route.endsWith("/syllable-lyrics")
        var token = userToken.trim()
        if (token.isNotEmpty()) validateMediaUserToken(token)
        require(!personal || token.isNotEmpty()) { "Music user token required" }
        var dev = developer.get()
        require(dev.isNotBlank()) { "Developer token required" }
        var edge = config.useEdge && read && token.isEmpty() && !personal &&
            listOf("catalog", "editorial", "recommendations", "storefronts").any { route.startsWith("/v1/$it/") }
        var refreshedDeveloper = false
        var refreshedUser = false
        var retried = false
        val bytes = body?.toString()?.encodeToByteArray()
        while (true) {
            val headers = buildMap {
                put("Authorization", "Bearer $dev")
                if (token.isNotEmpty()) put("Media-User-Token", token)
                put("Origin", ORIGIN)
                put("Referer", "$ORIGIN/")
                put("User-Agent", "MochiPlay/1.0")
                put("Accept", "application/json")
                if (bytes != null) put("Content-Type", "application/json")
            }
            var url = (if (edge) EDGE_API else AMP_API) + target
            var redirects = 0
            val response = run {
                val request = AmRequest(method, url, headers, bytes, opts.copy(
                    maxRetries = 0, followRedirects = false, includeCookies = false, sign = false,
                ))
                var reply = gate.execute(config.http, request)
                while (read && opts.followRedirects && reply.statusCode in setOf(301, 302, 303, 307, 308)) {
                    val location = reply.header("Location").orEmpty()
                    reply.close()
                    require(++redirects <= 4) { "Too many Apple Music redirects" }
                    val origin = if (location.startsWith(EDGE_API + "/")) EDGE_API else AMP_API
                    url = origin + relativePath(location)
                    reply = gate.execute(config.http, request.copy(url = url))
                }
                reply
            }
            if (response.isSuccessful) return response
            val status = response.statusCode
            val retry = retryAfterMs(response.header("Retry-After"))?.coerceIn(1000L, 60000L)?.div(1000)
            response.close()
            if (edge && (status in setOf(401, 403, 404, 429) || status >= 500)) {
                edge = false
                continue
            }
            if (status == 429 && retry429 && !retried && (opts.maxRetries ?: 1) > 0 && (read || method == "POST")) {
                retried = true
                continue
            }
            if (status == 401 && !refreshedDeveloper) {
                refreshedDeveloper = true
                val next = developer.get(dev)
                if (next != dev) { dev = next; continue }
            }
            if (status in setOf(401, 403) && token.isNotEmpty()) {
                if (!refreshedUser && (userToken.trim() == config.mediaUserToken.trim() || token == mediaUserToken)) {
                    refreshedUser = true
                    val next = user.get(token)
                    if (next.isNotBlank() && next != token) { token = next; continue }
                }
                if (read && allowAnonymousFallback && !personal) { token = ""; continue }
            }
            throw AmHttpException(status, route, "Apple Music $method $route: HTTP $status", retry, !read || status in 400..499 && status != 429)
        }
    }

    suspend fun doJson(
        path: String, query: Map<String, String> = emptyMap(), method: String = "GET", body: JsonElement? = null,
        userToken: String = mediaUserToken, omitDefaultLanguage: Boolean = false,
        allowAnonymousFallback: Boolean = false, retry429: Boolean = method == "GET",
    ): JsonObject {
        val response = doRaw(path, query, method, body, userToken, omitDefaultLanguage, allowAnonymousFallback, retry429)
        return try {
            withContext(Dispatchers.Default) {
                val bytes = response.boundedBody()
                if (bytes.isEmpty()) emptyObject else Json.parseToJsonElement(bytes.decodeToString()).jsonObject
            }
        } finally { response.close() }
    }
}

internal fun AmResponse.boundedBody(maxBytes: Int = 64 shl 20): ByteArray {
    val reader = readChunk ?: return body.also { require(it.size <= maxBytes) { "HTTP response too large" } }
    var buffer = ByteArray(8192)
    var used = 0
    while (used <= maxBytes) {
        if (used == buffer.size) buffer = buffer.copyOf(minOf(maxBytes + 1, buffer.size * 2))
        val count = reader(buffer, used, buffer.size - used)
        if (count < 0) return buffer.copyOf(used)
        check(count > 0) { "Empty stream read" }
        used += count
    }
    throw IllegalArgumentException("HTTP response too large")
}
