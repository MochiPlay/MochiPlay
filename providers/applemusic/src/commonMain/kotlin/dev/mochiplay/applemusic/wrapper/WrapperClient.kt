package dev.mochiplay.applemusic.wrapper

import dev.mochiplay.applemusic.ampapi.*
import dev.mochiplay.applemusic.internal.http.*
import dev.mochiplay.applemusic.schedule.Semaphore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers

private const val MAX_REPLY = 16 * 1024 * 1024
private const val USER_AGENT = "MochiPlay/1.0"
private val loopback = setOf("127.0.0.1", "localhost", "::1")

fun validateConnectServer(raw: String): String {
    val base = raw.trim().trimEnd('/')
    require('?' !in base && '#' !in base) { "Unexpected wrapper query or fragment" }
    val host = UrlValidator.host(base)
    require(base.startsWith("https://", true) || host in loopback) { "HTTPS required" }
    return UrlValidator.validate(base, allowLoopback = true)
}

private class Region(val code: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<Region>
}

suspend fun <T> withRegion(region: String, block: suspend () -> T): T =
    withContext(Region(storefrontCode(region))) { block() }

suspend fun regionFromContext(): String = coroutineContext[Region]?.code.orEmpty()

class WrapperConfig(
    val http: AmHttpClient, val address: String, val token: suspend () -> String = { "" },
    val userAgent: String = USER_AGENT, val maxConcurrency: Int = 4, val requestsPerSecond: Double = 0.0,
    val retryDelaysMs: List<Long> = listOf(1000, 2000, 4000),
)

data class Limits(val maxConcurrency: Int, val maxRequestsPerSecond: Double, val maxRequestsPerMinute: Int, val tier: String) {
    internal companion object {
        fun from(raw: JsonObject) = Limits(
            raw.str("maxConcurrency").toIntOrNull()?.coerceAtLeast(0) ?: 0,
            raw.str("maxRequestsPerSecond").toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: 0.0,
            raw.str("maxRequestsPerMinute").toIntOrNull()?.coerceAtLeast(0) ?: 0, raw.str("tier").trim(),
        )
    }
}

data class Capabilities(val raw: JsonObject) {
    fun supports(feature: String) = raw.str(feature) == "true"
}

data class Status(
    val ready: Boolean, val regions: List<String>, val capabilities: Capabilities, val limits: Limits,
    val instances: List<JsonObject>, val clientCount: Int, val degraded: Int, val name: String,
) {
    val loggedIn get() = regions.isNotEmpty()
}

data class LyricsRequestOptions(val language: String = "", val syllable: Boolean = false, val script: String = "")
class ReplyError(val endpoint: String, val httpStatus: Int, val code: Int, val msg: String) :
    RuntimeException("Wrapper $endpoint: HTTP $httpStatus, code $code") {
    val notFound get() = httpStatus == 404 || code == 404
}


private suspend fun call(
    http: AmHttpClient, base: String, endpoint: String, userAgent: String, token: String = "",
    query: Map<String, String> = emptyMap(), body: JsonObject? = null,
): JsonObject {
    val headers = buildMap {
        require(token.all { it.code in 33..126 }) { "Invalid wrapper token" }
        if (token.isNotEmpty()) put("Authorization", "Bearer $token")
        put("User-Agent", userAgent.filter { it.code in 32..126 }.trim().ifBlank { USER_AGENT })
        put("Accept", "application/json")
        if (body != null) put("Content-Type", "application/json")
    }
    val request = AmRequest(
        if (body == null) "GET" else "POST", continueNextUrl(base + endpoint, query), headers, body?.toString()?.encodeToByteArray(),
        currentRequestOptions().copy(maxRetries = 0, followRedirects = false, sign = false, includeCookies = false),
    )
    val response = http.executeStream(request)
    try {
        val raw = withContext(Dispatchers.Default) { response.boundedBody(MAX_REPLY) }
        val envelope = try { Json.parseToJsonElement(raw.decodeToString()) as? JsonObject } catch (_: IllegalArgumentException) { null }
        val code = envelope?.str("code")?.toIntOrNull() ?: -1
        if (response.statusCode != 200 || code != 0 || envelope == null) {
            throw ReplyError(endpoint, response.statusCode, code, envelope?.str("msg").orEmpty())
        }
        return envelope["data"] as? JsonObject ?: throw ReplyError(endpoint, response.statusCode, code, "Missing data")
    } finally { response.close() }
}

/** Metadata-only client. Wrapper credentials are never forwarded to returned URLs. */
class WrapperClient(private val config: WrapperConfig) {
    val address = validateConnectServer(config.address)
    private val slots = Semaphore(config.maxConcurrency)
    private val pacer = RequestPacer(1, config.requestsPerSecond)
    private val statusLock = Mutex()
    private val caps = MutableStateFlow(Capabilities(emptyObject))
    val capabilities get() = caps.value
    private val credential = MutableStateFlow(config.token)

    fun withToken(token: suspend () -> String): WrapperClient = apply { credential.value = token }

    private suspend fun get(endpoint: String, query: Map<String, String> = emptyMap()): JsonObject {
        val budget = currentRequestOptions().maxRetries ?: config.retryDelaysMs.size
        var retries = 0
        while (true) {
            val release = slots.acquire()
            try {
                pacer.await()
                return call(config.http, address, endpoint, config.userAgent, credential.value.invoke().trim(), query)
            } catch (e: ReplyError) {
                if (e.httpStatus !in setOf(429, 502, 503, 504) || retries >= minOf(budget, config.retryDelaysMs.size)) throw e
                if (e.httpStatus == 429) pacer.cooldown(config.retryDelaysMs[retries])
            } finally { release() }
            delay(config.retryDelaysMs[retries++])
        }
    }

    suspend fun status(): Status = statusLock.withLock {
        val data = get("/status")
        val limits = Limits.from(data.obj("limits"))
        if (limits.maxConcurrency > 0) slots.setLimit(minOf(config.maxConcurrency, limits.maxConcurrency))
        pacer.limit(limits.maxRequestsPerSecond)
        pacer.limit(limits.maxRequestsPerMinute / 60.0)
        caps.value = Capabilities(data.obj("capabilities"))
        Status(data.str("ready") != "false", data.strings("regions"), capabilities, limits,
            data.arr("instances").filterIsInstance<JsonObject>().filter { it.str("id").isNotBlank() },
            data.str("clientCount").toIntOrNull() ?: 0, data.str("degraded").toIntOrNull() ?: 0, data.str("name"))
    }

    suspend fun lyrics(adamId: String, options: LyricsRequestOptions = LyricsRequestOptions()): String {
        require(isCatalogId(adamId))
        val region = regionFromContext()
        val query = buildMap {
            put("adamId", adamId)
            put("syllable", if (options.syllable) "1" else "0")
            if (options.language.isNotBlank()) put("language", options.language)
            if (options.script.isNotBlank()) put("script", options.script)
            if (region.isNotBlank()) put("region", region)
        }
        return get("/lyrics", query).str("lyrics")
    }
}

class ConnectRedeemResult(val address: String, val token: String, val name: String, val tier: String, val limits: Limits)

/** Only redeem a ticket after the user confirms the exact wrapper server. */
suspend fun redeemConnectTicket(http: AmHttpClient, serverUrl: String, ticket: String, userAgent: String = USER_AGENT): ConnectRedeemResult {
    val base = validateConnectServer(serverUrl)
    require(ticket.isNotBlank())
    val result = call(http, base, "/connect/redeem", userAgent, body = buildJsonObject { put("ticket", ticket.trim()) })
    fun origin(url: String) = url.substringBefore("://").lowercase() + "://" + url.substringAfter("://").substringBefore('/').lowercase()
    val address = result.str("address")
    if (address.isNotBlank()) require(origin(validateConnectServer(address)) == origin(base)) { "Wrapper origin mismatch" }
    val token = result.str("token").trim()
    require(token.isNotBlank() && token.all { it.code in 33..126 }) { "Invalid wrapper token" }
    return ConnectRedeemResult(base, token, result.str("name").trim(), result.str("tier").trim(), Limits.from(result.obj("limits")))
}

private class RequestPacer(private val burst: Int, rate: Double) {
    private val start = TimeSource.Monotonic.markNow()
    private val mutex = Mutex()
    private var updated = 0L
    private var blockedUntil = 0L
    private var available = burst.toDouble()
    private var rps = rate

    init { require(burst > 0 && rate.isFinite() && rate >= 0) }

    suspend fun limit(rate: Double) = mutex.withLock {
        if (rate.isFinite() && rate > 0 && (rps == 0.0 || rate < rps)) rps = rate
    }

    suspend fun cooldown(ms: Long) = mutex.withLock {
        blockedUntil = maxOf(blockedUntil, start.elapsedNow().inWholeMilliseconds + ms)
    }

    suspend fun await() {
        while (true) {
            val wait = mutex.withLock {
                val now = start.elapsedNow().inWholeMilliseconds
                available = minOf(burst.toDouble(), available + (now - updated) * rps / 1000)
                updated = now
                when {
                    now < blockedUntil -> blockedUntil - now
                    rps == 0.0 -> 0L
                    available >= 1 -> { available--; 0L }
                    else -> kotlin.math.ceil((1 - available) * 1000 / rps).toLong().coerceAtLeast(1)
                }
            }
            if (wait == 0L) return
            delay(wait)
        }
    }
}
