package dev.mochiplay.applemusic.account

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

private val expiredCodes = setOf("2002", "2019", "2034", "2042", "2059", "5000", "5002", "9006", "9610", "-5000", "401")
private val serviceCodes = setOf("3046", "3058", "3076", "3077", "5113", "-1002", "-29004", "-22947")
private val codeFields = listOf("failureType", "errorCode", "status")
private val restrictions = mapOf(
    "isDisabledAccount" to "account disabled",
    "isRestrictedAccount" to "account restricted",
    "isInBadCredit" to "account billing issue",
    "isInRestrictedRegion" to "account in restricted region",
)

/** Accept both decoded plist maps and kotlinx.serialization JSON without coercing quoted booleans. */
internal fun Map<*, *>.flag(key: String): Boolean? = when (val value = get(key)) {
    is Boolean -> value
    is JsonPrimitive -> value.takeUnless { it.isString }?.booleanOrNull
    else -> null
}

internal fun Map<*, *>.text(key: String): String {
    val raw = get(key)
    val value = when {
        raw is JsonNull -> null
        raw is JsonPrimitive && raw.isString -> raw.content
        raw is JsonPrimitive -> raw.content.toDoubleOrNull()
        else -> raw
    }
    return when (value) {
        is String -> value.trim()
        is Double -> if (value % 1 == 0.0) value.toLong().toString() else value.toString()
        is Number -> value.toString()
        else -> ""
    }
}

data class SessionFailure(
    val expired: Boolean,
    val reason: String,
    val httpStatus: Int,
    val failureType: String = "",
    val errorCode: String = "",
)

fun isDeviceLimitDoc(doc: Map<String, *>?): Boolean = codeFields.any { doc?.text(it) == "3058" }

fun classifySessionFailure(httpStatus: Int, doc: Map<String, *>? = null): SessionFailure? {
    if (httpStatus == 401 || httpStatus == 403) return SessionFailure(true, "HTTP $httpStatus", httpStatus)
    if (doc == null) return null
    val codes = codeFields.map { doc.text(it) }
    if (codes.any { it in serviceCodes } || codes.none { it in expiredCodes }) return null
    return SessionFailure(true, "Store rejected session", httpStatus, codes[0], codes[1])
}

@Serializable
data class SubscriptionStatus(
    val active: Boolean? = null,
    val state: String = "unknown",
    @SerialName("raw_status") val rawStatus: String = "",
    @SerialName("expires_at_ms") val expiresAtMs: Long? = null,
    @SerialName("is_family") val isFamily: Boolean = false,
    val reason: String = "",
    val source: String = "",
)

private fun epochMillis(raw: String): Long? {
    val value = raw.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: return null
    return (if (value > 1e11) value else value * 1000).toLong()
}

/** Unknown is distinct from inactive: lack of subscription metadata is not a denial. */
fun evaluateSubscriptionStatus(
    doc: Map<String, *>?,
    nowMs: Long = nowMillis(),
    source: String = "",
): SubscriptionStatus {
    if (doc == null) return SubscriptionStatus(source = source)
    val flags = doc["accountFlags"] as? Map<*, *>
    for ((key, reason) in restrictions) {
        if (flags?.flag(key) == true) {
            return SubscriptionStatus(false, "restricted", "restricted", reason = reason, source = source)
        }
    }
    val sub = doc["subscriptionStatus"] as? Map<*, *> ?: doc
    val blocks = listOfNotNull(sub["music"] as? Map<*, *>, sub)
    val family = blocks.any { it.flag("isFamilySubscription") == true }
    val purchaser = blocks.firstNotNullOfOrNull { it.flag("isPurchaser") }
    val expiry = blocks.firstNotNullOfOrNull { epochMillis(it.text("expirationDate")) }
    var result = SubscriptionStatus(expiresAtMs = expiry, isFamily = family, source = source)

    fun enabled(): SubscriptionStatus {
        val past = expiry != null && expiry <= nowMs
        // Family members can still carry the expiry of an earlier individual subscription.
        if (past && !family && purchaser != false && source != "getSubscriptionStatusSrv") {
            return result.copy(active = false, state = "expired", reason = "subscription expired")
        }
        return result.copy(active = true, state = "active", expiresAtMs = if (past) null else expiry)
    }

    for (block in blocks) {
        val raw = block.text("status")
        if (raw.isNotEmpty()) result = result.copy(rawStatus = raw)
        when (val state = raw.lowercase()) {
            "enabled", "active", "subscribed", "trial", "in_trial", "grace_period" -> return enabled()
            "expired", "lapsed", "billing_retry_expired" ->
                return result.copy(active = false, state = "expired", reason = "subscription $state")
            "disabled", "inactive", "none", "not_subscribed", "notsubscribed", "unsubscribed",
            "canceled", "cancelled", "revoked", "suspended" ->
                return result.copy(active = false, state = "inactive", reason = "subscription $state")
        }
        for (key in listOf("isActive", "isSubscribed", "active", "subscribed")) {
            when (block.flag(key)) {
                true -> return enabled()
                false -> return result.copy(active = false, state = "inactive", reason = "$key=false")
                null -> continue
            }
        }
    }
    return result
}
