package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/** Timestamps use Unix seconds, as in JWT NumericDate and the account JSON format. */
@Serializable
data class AMPTokens(
    @SerialName("api_token") val apiToken: String,
    @SerialName("media_user_token") val mediaUserToken: String = "",
    @SerialName("api_token_expires_at") val apiTokenExpiresAt: Double = 0.0,
    @SerialName("media_user_token_acquired_at") val acquiredAt: Double = 0.0,
) {
    override fun toString(): String = "AMPTokens(redacted)"
}

/** Supplied by the application, e.g. a developer token service and MusicKit authorization. */
fun interface AmpTokenProvider {
    suspend fun acquireAmpTokens(): AMPTokens
}

/** Extract an unverified expiry hint. This is not a token authenticity check. */
fun parseJwtExp(token: String): Double? {
    if (token.count { it == '.' } != 2) return null
    val payload = token.substringAfter('.').substringBefore('.').trimEnd('=')
    if (payload.isEmpty() || payload.any { it !in 'a'..'z' && it !in 'A'..'Z' && it !in '0'..'9' && it !in "-_" }) return null
    return try {
        val claims = Json.parseToJsonElement(AmEncoding.base64UrlDecode(payload).decodeToString()) as? JsonObject
        val exp = claims?.get("exp") as? JsonPrimitive ?: return null
        if (exp.isString) null else exp.doubleOrNull?.takeIf { it.isFinite() }
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** Treat the earliest known expiry as authoritative. Opaque tokens have no local expiry hint. */
fun isApiTokenFresh(
    token: String,
    expiresAt: Double = 0.0,
    nowMs: Long = nowMillis(),
    skewMs: Long = DEFAULT_TOKEN_EXPIRY_SKEW_MS,
): Boolean {
    if (token.isBlank() || !expiresAt.isFinite()) return false
    val parsed = parseJwtExp(token)
    val expiry = when {
        expiresAt <= 0 -> parsed ?: return true
        parsed == null -> expiresAt
        else -> minOf(parsed, expiresAt)
    }
    return expiry > nowMs / 1000.0 + skewMs.coerceAtLeast(0) / 1000.0
}
