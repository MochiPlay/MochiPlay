package dev.mochiplay.applemusic.ampapi

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmHttpException
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.time.Clock

const val DEFAULT_WEB_USER_AGENT =
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15"
const val DEFAULT_TOKEN_TTL_SECONDS = 12L * 3600L
const val DEFAULT_TOKEN_LEEWAY_SECONDS = 3600L
const val TOKEN_REFRESH_LEAD_SECONDS = 300L
private const val WEB_PLAY_KID_PREFIX = "eyJ0eXAiOiJKV1QiLCJhbGciOiJFUzI1NiIsImtpZCI6IldlYlBsYXlLaWQifQ."
private const val MAX_WEB_PLAYER_PAGE_BYTES = 4 * 1024 * 1024
private const val MAX_WEB_PLAYER_JS_BYTES = 16 * 1024 * 1024

private val indexJsPattern = Regex("""/assets/index[~-][^"'\s]+\.js""")
private val jwtPattern = Regex("""eyJ[A-Za-z0-9_\-=]{10,}\.[A-Za-z0-9_\-=]+\.[A-Za-z0-9_\-=]+""")
private val webBuildPattern = Regex(""""(\d+\.\d+\.\d+-external)"""")

data class DeveloperTokenResult(
    val token: String,
    val expiresAtEpochSeconds: Long = 0L,
)

/**
 * Optional caller-supplied developer JWT provider (e.g. a signed MusicKit token).
 * Returning null falls back to web player token acquisition.
 */
fun interface DeveloperTokenProvider {
    suspend fun acquire(forceRefresh: Boolean): DeveloperTokenResult?
}

internal fun jwtHasWebPlayKid(jwt: String): Boolean {
    if (jwt.startsWith(WEB_PLAY_KID_PREFIX)) return true
    val parts = jwt.split('.')
    if (parts.size < 2) return false
    return try {
        val obj = Json.parseToJsonElement(AmEncoding.base64UrlDecode(parts[0]).decodeToString()) as? JsonObject
        (obj?.get("kid") as? JsonPrimitive)?.content == "WebPlayKid"
    } catch (_: IllegalArgumentException) {
        false
    }
}

fun extractWebPlayerJwt(jsBody: String, nowEpochSeconds: Long = Clock.System.now().epochSeconds): String {
    var fallback = ""
    for (match in jwtPattern.findAll(jsBody)) {
        val candidate = match.value
        val exp = parseJwtExpiry(candidate)
        if (exp != null && nowEpochSeconds >= exp) continue
        if (jwtHasWebPlayKid(candidate)) return candidate
        if (fallback.isEmpty()) fallback = candidate
    }
    return fallback
}

fun extractWebPlayerBuild(jsBody: String): String =
    webBuildPattern.find(jsBody)?.groupValues?.getOrNull(1).orEmpty()

fun parseJwtExpiryDouble(token: String): Double? {
    val parts = token.split('.')
    if (parts.size < 2) return null
    return try {
        val claims = Json.parseToJsonElement(AmEncoding.base64UrlDecode(parts[1]).decodeToString()) as? JsonObject
        val exp = claims?.get("exp") as? JsonPrimitive ?: return null
        if (exp.isString) null else exp.doubleOrNull?.takeIf { it.isFinite() }
    } catch (_: IllegalArgumentException) {
        null
    }
}

internal data class WebToken(
    val value: String,
    val refreshAtEpochSeconds: Long,
    val expiresAtEpochSeconds: Long,
) {
    companion object {
        fun create(
            nowSeconds: Long,
            value: String,
            providerExpSeconds: Long = 0L,
            ttlSeconds: Long = DEFAULT_TOKEN_TTL_SECONDS,
        ): WebToken {
            val effectiveTtl = if (ttlSeconds > 0L) ttlSeconds else DEFAULT_TOKEN_TTL_SECONDS
            var hard = nowSeconds + effectiveTtl
            val jwtExp = parseJwtExpiry(value) ?: 0L
            for (exp in listOf(providerExpSeconds, jwtExp)) {
                if (exp > 0L && exp < hard) hard = exp
            }
            require(value.isNotBlank() && hard > nowSeconds) {
                "ampapi: missing or expired developer token"
            }
            var soft = nowSeconds + (hard - nowSeconds) / 2L
            if (jwtExp > 0L) {
                val safe = jwtExp - DEFAULT_TOKEN_LEEWAY_SECONDS
                if (safe > nowSeconds && safe < soft) soft = safe
            }
            return WebToken(value = value, refreshAtEpochSeconds = soft, expiresAtEpochSeconds = hard)
        }
    }
}

/**
 * Coalescing developer token cache with rejection tracking and proactive refresh window.
 */
class DeveloperTokenCache(
    private val ttlSeconds: Long = DEFAULT_TOKEN_TTL_SECONDS,
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
    private val fetcher: suspend (forceRefresh: Boolean) -> DeveloperTokenResult,
) {
    private val mutex = Mutex()
    private var cached: WebToken? = null
    private var pending: CompletableDeferred<Result<WebToken>>? = null
    private var retryAtSeconds: Long = 0L
    private var rejected: String = ""

    fun current(): String? {
        val tok = cached ?: return null
        return if (nowSeconds() < tok.expiresAtEpochSeconds) tok.value else null
    }

    suspend fun get(): String = load(force = false, rejectedToken = null)

    suspend fun forceRefresh(rejectedToken: String = ""): String = load(force = true, rejectedToken = rejectedToken)

    suspend fun refreshIfExpiring(leadSeconds: Long = TOKEN_REFRESH_LEAD_SECONDS): Boolean {
        val tok = cached ?: return false
        val now = nowSeconds()
        if (now + leadSeconds < tok.refreshAtEpochSeconds || now < retryAtSeconds) return false
        return try {
            load(force = true, rejectedToken = null)
            true
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun load(force: Boolean, rejectedToken: String?): String {
        while (true) {
            val existing: CompletableDeferred<Result<WebToken>>?
            val owned: CompletableDeferred<Result<WebToken>>?
            mutex.withLock {
                val now = nowSeconds()
                val cur = cached
                if (rejectedToken != null && rejectedToken.isNotEmpty() &&
                    (cur == null || cur.value == rejectedToken)
                ) {
                    rejected = rejectedToken
                    cached = null
                } else if (!force && cur != null && now < cur.expiresAtEpochSeconds) {
                    return cur.value
                }
                if (pending != null) {
                    existing = pending
                    owned = null
                } else {
                    val created = CompletableDeferred<Result<WebToken>>()
                    pending = created
                    existing = null
                    owned = created
                }
            }
            if (existing != null) {
                val result = existing.await()
                val tok = result.getOrElse { throw it }
                if (tok.value != rejected) return tok.value
                continue
            }
            val flight = owned!!
            val result = try {
                val fetched = fetcher(force || rejected.isNotEmpty())
                val wt = WebToken.create(
                    nowSeconds = nowSeconds(),
                    value = fetched.token.trim(),
                    providerExpSeconds = fetched.expiresAtEpochSeconds,
                    ttlSeconds = ttlSeconds,
                )
                if (wt.value == rejected && rejected.isNotEmpty()) {
                    Result.failure(IllegalStateException("ampapi: developer token provider returned the rejected token"))
                } else {
                    Result.success(wt)
                }
            } catch (e: Throwable) {
                Result.failure(e)
            }
            mutex.withLock {
                pending = null
                result.onSuccess {
                    cached = it
                    retryAtSeconds = 0L
                    rejected = ""
                }.onFailure {
                    retryAtSeconds = nowSeconds() + 10L
                }
                flight.complete(result)
            }
            return result.getOrElse { throw it }.value
        }
    }
}

/**
 * Fetches an Apple Music web player developer JWT by trying [provider] first,
 * then falling back to scraping the public web player bundle from [webPlayerBase].
 */
suspend fun scrapeWebDeveloperToken(
    http: AmHttpClient,
    webPlayerBase: String = "https://music.apple.com",
    userAgent: String = DEFAULT_WEB_USER_AGENT,
    ttlSeconds: Long = DEFAULT_TOKEN_TTL_SECONDS,
): DeveloperTokenResult {
    val base = webPlayerBase.trim().trimEnd('/')
    val opts = currentRequestOptions().copy(followRedirects = true, includeCookies = false, sign = false)
    val pageResp = http.executeStream(
        AmRequest(
            method = "GET",
            url = base,
            headers = mapOf("User-Agent" to userAgent),
            options = opts,
        ),
    )
    val html = try {
        if (!pageResp.isSuccessful) {
            throw AmHttpException(pageResp.statusCode, base, "ampapi: fetch web player failed: HTTP ${pageResp.statusCode}")
        }
        withContext(Dispatchers.Default) { pageResp.boundedBody(MAX_WEB_PLAYER_PAGE_BYTES).decodeToString() }
    } finally {
        pageResp.close()
    }
    val paths = indexJsPattern.findAll(html).map { it.value }.distinct().toList()
    if (paths.isEmpty()) {
        throw IllegalStateException("ampapi: cannot find Apple Music index js bundle")
    }
    for (jsPath in paths) {
        val jsUrl = base + jsPath
        val jsResp = http.executeStream(
            AmRequest(
                method = "GET",
                url = jsUrl,
                headers = mapOf("User-Agent" to userAgent),
                options = opts,
            ),
        )
        val jsBody = try {
            if (!jsResp.isSuccessful) continue
            withContext(Dispatchers.Default) { jsResp.boundedBody(MAX_WEB_PLAYER_JS_BYTES).decodeToString() }
        } finally {
            jsResp.close()
        }
        val jwt = extractWebPlayerJwt(jsBody)
        if (jwt.isNotEmpty()) {
            val exp = parseJwtExpiry(jwt) ?: (Clock.System.now().epochSeconds + ttlSeconds)
            return DeveloperTokenResult(token = jwt, expiresAtEpochSeconds = exp)
        }
    }
    throw IllegalStateException("ampapi: no valid developer JWT found in web player bundles")
}
