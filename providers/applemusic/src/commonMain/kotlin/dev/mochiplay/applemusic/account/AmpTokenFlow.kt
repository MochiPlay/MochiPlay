package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmHttpException
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import dev.mochiplay.applemusic.internal.plist.PlistCodec
import dev.mochiplay.applemusic.internal.plist.PlistValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private val defaultApiTokenSignedHeaders = listOf(
    "x-apple-store-front",
    "x-apple-client-application",
    "x-request-timestamp",
    "x-apple-amd-m",
    "x-dsid",
)

private val defaultApiTokenSignedFields = listOf("clientId")

fun signedActionsSpec(
    bag: PlistValue.Dict?,
    rawUrl: String,
    section: String = "apiToken",
): Pair<List<String>, List<String>> {
    val cleanSection = section.ifBlank { "apiToken" }
    // Go url.Parse(rawURL).Path: strip scheme://authority (and any query/fragment) before the
    // last path segment. A host-only URL has an empty path and keeps the section name.
    val trimmedUrl = rawUrl.trim()
    val schemeEnd = trimmedUrl.indexOf("://")
    val path = if (schemeEnd >= 0) {
        val afterScheme = trimmedUrl.substring(schemeEnd + 3)
        val slash = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
        if (slash < 0 || afterScheme[slash] != '/') "" else afterScheme.substring(slash).substringBefore('?').substringBefore('#')
    } else {
        trimmedUrl.substringBefore('?').substringBefore('#')
    }
    val trimmedPath = path.trimEnd('/')
    val lastComponent = if (trimmedPath.isNotEmpty()) trimmedPath.substringAfterLast('/') else cleanSection
    val sa = bag?.dict("signed-actions")
    val sec = sa?.dict(cleanSection)
    val entry = sec?.dict(lastComponent)
    if (entry != null) {
        val headers = entry.array("headers")?.items.orEmpty()
            .mapNotNull { plistScalarText(it) }
        val fields = entry.array("fields")?.items.orEmpty()
            .mapNotNull { plistScalarText(it) }
        return headers to fields
    }
    return defaultApiTokenSignedHeaders to defaultApiTokenSignedFields
}

/** Go `toStringSlice` uses fmt.Sprint on every array element, not only strings. */
private fun plistScalarText(value: PlistValue): String? = when (value) {
    is PlistValue.Str -> value.value
    is PlistValue.IntVal -> value.value.toString()
    is PlistValue.BoolVal -> value.value.toString()
    is PlistValue.Real -> {
        val d = value.value
        if (d.isFinite() && d == kotlin.math.truncate(d) && d >= Long.MIN_VALUE.toDouble() && d <= Long.MAX_VALUE.toDouble()) {
            d.toLong().toString()
        } else {
            d.toString()
        }
    }
    else -> null
}

private fun parseQueryValues(rawUrl: String): Map<String, List<String>> {
    val q = rawUrl.substringAfter('?', "").substringBefore('#')
    if (q.isEmpty()) return emptyMap()
    val out = linkedMapOf<String, MutableList<String>>()
    for (part in q.split('&')) {
        if (part.isEmpty()) continue
        val eq = part.indexOf('=')
        val k = if (eq < 0) part else part.substring(0, eq)
        val v = if (eq < 0) "" else part.substring(eq + 1)
        out.getOrPut(percentDecode(k)) { mutableListOf() }.add(percentDecode(v))
    }
    return out
}

private fun percentDecode(value: String): String {
    val bytes = mutableListOf<Byte>()
    var i = 0
    while (i < value.length) {
        val c = value[i]
        when {
            c == '+' -> bytes.add(' '.code.toByte())
            c == '%' && i + 2 < value.length -> {
                val hi = value[i + 1].digitToIntOrNull(16)
                val lo = value[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    bytes.add(((hi shl 4) or lo).toByte())
                    i += 2
                } else {
                    bytes.add(c.code.toByte())
                }
            }
            else -> bytes.addAll(c.toString().encodeToByteArray().toList())
        }
        i++
    }
    return bytes.toByteArray().decodeToString()
}

private fun percentEncode(value: String): String = buildString {
    for (b in value.encodeToByteArray()) {
        val v = b.toInt() and 0xFF
        val c = v.toChar()
        if (c == ' ') {
            // Go url.QueryEscape encodes spaces as '+'.
            append('+')
        } else if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_' || c == '.' || c == '~') {
            append(c)
        } else {
            append('%')
            append("0123456789ABCDEF"[v ushr 4])
            append("0123456789ABCDEF"[v and 0x0F])
        }
    }
}

fun buildSignedActionsPayload(
    bag: PlistValue.Dict?,
    rawUrl: String,
    headers: Map<String, String>,
    section: String = "apiToken",
): ByteArray {
    val (specHeaders, specFields) = signedActionsSpec(bag, rawUrl, section)
    val lowerHeaders = headers.entries.associate { it.key.lowercase() to it.value }
    val query = parseQueryValues(rawUrl)
    return buildString {
        for (h in specHeaders) {
            lowerHeaders[h.lowercase()]?.let { append(it.trim()) }
        }
        for (f in specFields) {
            query[f]?.firstOrNull()?.let { append(it) }
        }
    }.encodeToByteArray()
}

fun interface SignedActionProvider {
    suspend fun sign(requestUrl: String, headers: Map<String, String>, signPayload: ByteArray): Map<String, String>
}

suspend fun exchangeApiToken(
    http: AmHttpClient,
    session: StoreSession,
    bag: PlistValue.Dict?,
    actionSigner: SignedActionProvider,
    storefront: String = session.storefront.ifBlank { DEFAULT_STOREFRONT },
    dsid: String = "",
    clientId: String = AppleMusicEndpoints.DEFAULT_CLIENT_ID,
    version: Int = 1,
    extraHeaders: Map<String, String> = emptyMap(),
): String {
    val baseUrl = bag?.string("sf-api-token-service-url")
        ?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }
        ?: AppleMusicEndpoints.SF_API_TOKEN_BASE_URL
    val targetUrl = "$baseUrl?clientId=${percentEncode(clientId.ifBlank { AppleMusicEndpoints.DEFAULT_CLIENT_ID })}&version=${version.coerceAtLeast(1)}"
    val baseHeaders = buildMap {
        put("Accept", "*/*")
        if (storefront.isNotBlank()) put(AppleMusicHeaders.STORE_FRONT, storefront)
        if (dsid.isNotBlank()) put(AppleMusicHeaders.DSID, dsid)
        putAll(extraHeaders)
    }
    val payload = buildSignedActionsPayload(bag, targetUrl, baseHeaders, "apiToken")
    val sigHeaders = actionSigner.sign(targetUrl, baseHeaders, payload)
    val req = AmRequest(
        method = "GET",
        url = targetUrl,
        headers = baseHeaders + sigHeaders,
        options = currentRequestOptions().copy(followRedirects = false, includeCookies = false, sign = false, redactLogs = true),
    )
    val resp = http.execute(req)
    try {
        if (resp.statusCode != 200) {
            if (resp.statusCode == 401 || resp.statusCode == 403) throw ErrSessionExpired()
            throw AmHttpException(resp.statusCode, targetUrl, "auth: apiToken HTTP ${resp.statusCode}")
        }
        val doc = Json.parseToJsonElement(resp.readAllBytes().decodeToString()) as? JsonObject
            ?: throw ErrInvalidStoreResponse()
        val token = (doc["token"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        if (token.isEmpty()) throw ErrInvalidStoreResponse()
        return token
    } finally {
        resp.close()
    }
}

suspend fun exchangeMediaUserToken(
    http: AmHttpClient,
    session: StoreSession,
    assertion: String,
    guid: String = session.profile.guid,
    bag: PlistValue.Dict? = null,
    nowMs: Long = nowMillis(),
    bundleId: String = AppleMusicEndpoints.DEFAULT_BUNDLE_ID,
    bundleVersion: String = AppleMusicEndpoints.DEFAULT_BUNDLE_VERSION,
): String {
    require(assertion.isNotBlank()) { "auth: empty assertion token" }
    val targetUrl = bag?.string("createMusicToken")
        ?.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }
        ?: AppleMusicEndpoints.CREATE_MUSIC_TOKEN_URL
    val body = buildJsonObject {
        put("guid", guid)
        put("assertion", assertion)
        put("tcc-acceptance-date", nowMs.toString())
    }.toString().encodeToByteArray()
    val headers = mapOf(
        "Content-Type" to "application/json; charset=UTF-8",
        "Accept" to "application/json",
        AppleMusicHeaders.REQUESTING_BUNDLE_ID to bundleId.ifBlank { AppleMusicEndpoints.DEFAULT_BUNDLE_ID },
        AppleMusicHeaders.REQUESTING_BUNDLE_VERSION to bundleVersion.ifBlank { AppleMusicEndpoints.DEFAULT_BUNDLE_VERSION },
    )
    val req = AmRequest(
        method = "POST",
        url = targetUrl,
        headers = headers,
        body = body,
        options = currentRequestOptions().copy(followRedirects = false, includeCookies = false, sign = false, redactLogs = true),
    )
    val resp = http.execute(req)
    try {
        if (resp.statusCode != 200) {
            if (resp.statusCode == 401 || resp.statusCode == 403) throw ErrSessionExpired()
            throw AmHttpException(resp.statusCode, targetUrl, "auth: createMusicToken HTTP ${resp.statusCode}")
        }
        return extractMediaToken(resp.statusCode, resp.readAllBytes())
    } finally {
        resp.close()
    }
}

private fun extractMediaToken(status: Int, raw: ByteArray): String {
    val trimmed = raw.decodeToString().trim()
    if (trimmed.isEmpty()) throw ErrInvalidStoreResponse()
    val doc: Map<String, Any?> = if (trimmed.startsWith("{")) {
        val obj = try {
            Json.parseToJsonElement(trimmed) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: throw ErrInvalidStoreResponse()
        obj.entries.associate { (k, v) ->
            val p = v as? JsonPrimitive
            k to when {
                p == null -> ""
                p.isString -> p.content
                else -> p.content.toDoubleOrNull() ?: p.booleanOrNull ?: p.content
            }
        }
    } else {
        val dict = try {
            PlistCodec.decode(raw) as? PlistValue.Dict
        } catch (_: RuntimeException) {
            null
        } ?: throw ErrInvalidStoreResponse()
        dict.toAnyMap()
    }
    val direct = doc["token"] as? String
    if (direct != null && direct.isNotEmpty()) return direct
    for ((k, v) in doc) {
        if (k.endsWith("_token")) {
            val tok = v as? String
            if (!tok.isNullOrEmpty()) return tok
        }
    }
    if (classifySessionFailure(status, doc) != null) throw ErrSessionExpired()
    if (doc.text("customerMessage").isNotEmpty() || doc.text("failureType").isNotEmpty()) {
        // Go surfaces the refusal detail; the shared error model exposes an invalid-response error.
        throw ErrInvalidStoreResponse()
    }
    throw ErrInvalidStoreResponse()
}

suspend fun acquireAmpTokens(
    http: AmHttpClient,
    session: StoreSession,
    bag: PlistValue.Dict?,
    actionSigner: SignedActionProvider,
    guid: String = session.profile.guid,
    dsid: String = "",
    clock: StoreClock = StoreClock(),
): AMPTokens {
    val nowMs = clock.serverNowMs()
    val apiToken = exchangeApiToken(http, session, bag, actionSigner, dsid = dsid)
    val mut = exchangeMediaUserToken(http, session, apiToken, guid = guid, bag = bag, nowMs = nowMs)
    val exp = parseJwtExp(apiToken) ?: 0.0
    return AMPTokens(
        apiToken = apiToken,
        mediaUserToken = mut,
        apiTokenExpiresAt = exp,
        acquiredAt = nowMs / 1000.0,
    )
}
