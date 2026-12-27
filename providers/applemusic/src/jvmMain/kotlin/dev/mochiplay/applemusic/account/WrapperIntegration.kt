package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.fairplay.AndroidUserAgent
import dev.mochiplay.applemusic.fairplay.BuildGUID
import dev.mochiplay.applemusic.fairplay.DefaultF2
import dev.mochiplay.applemusic.fairplay.DeviceIDFromAndroidID
import dev.mochiplay.applemusic.fairplay.StoreGUIDFromAndroidID
import dev.mochiplay.applemusic.fairplay.VerifyGUID
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

// Integration port of account/wrapper_migrate.go. The three low-level wrapper
// files preserve the external packet, VM, and SQLite formats. This file turns
// their validated output into both the reference JSON documents and the
// currently available MochiPlay DeviceProfile/StoreSession metadata.

class WrapperMigrationException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class WrapperCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String,
    val expires: Double?,
)

data class WrapperProfileState(
    val profile: ULong,
    val profileData: ByteArray,
    val secondary: ByteArray,
    val encryptedSeed: ByteArray,
    val extraData: ByteArray,
)

data class WrapperData(
    val androidId: String,
    val storefront: String,
    val dsid: String,
    val apiToken: String,
    val apiTokenIat: Double,
    val apiTokenExp: Double,
    val mediaToken: String,
    val passwordToken: String,
    val accountFlags: Map<String, Any?>,
    val cookies: List<WrapperCookie>,
    val container: ByteArray,
    val sids: ByteArray,
    val warnings: List<String>,
)

data class WrapperBundle(
    /** DeviceProfile shape currently consumed by MochiPlay. */
    val profile: DeviceProfile,
    /** Coarse session shape currently consumed by MochiPlay. */
    val session: StoreSession,
    /** Raw ADI state needed by full Store/FairPlay implementations. */
    val profileState: WrapperProfileState,
    /** Raw Hiro/amcore device.json contents (without trailing newline). */
    val deviceJson: ByteArray,
    /** Raw identity.json contents (without trailing newline). */
    val identityJson: ByteArray,
    /** Raw flat session.json contents (without trailing newline). */
    val sessionJson: ByteArray,
    /** Raw nested store.json contents (without trailing newline). */
    val storeJson: ByteArray,
    val sids: ByteArray,
    val cookieCount: Int,
    val warnings: List<String>,
    val sanitizedAccountFlags: Map<String, Boolean>,
)

data class WrapperPrecheckResult(val state: String, val source: String)

data class WrapperMigrateOptions(
    /** Replace an existing target state directory atomically. */
    val overwrite: Boolean = false,
    /** Optional codec sealing device.json/session.json/store.json. */
    val storageCodec: StorageCodec? = null,
    /** Optional Unix-seconds wall clock; null means now. */
    val nowSeconds: Double? = null,
)

data class WrapperMigrateResult(
    val state: String,
    val verified: Boolean,
    val files: List<String>,
    val profile: String,
    val guidF2: String,
    val subscriptionStatusInferred: Boolean,
    val precheck: WrapperPrecheckResult,
    val cookieCount: Int,
    val warnings: List<String>,
)

private const val APPLE_CORE_DATA_EPOCH_OFFSET = 978307200.0
private const val DEFAULT_COOKIE_DOMAIN = ".apple.com"
private const val PURPOSE_DEVICE = "amcore:device"
private const val PURPOSE_SESSION = "amcore:session"

private val wrapperRequiredFiles = listOf(
    "ANDROID_ID",
    "STOREFRONT_ID",
    "DEV_TOKEN",
    "adi.pb",
    "IC-Info.sids",
    "mpl_db/accounts.sqlitedb",
    "mpl_db/cookies.sqlitedb",
    "mpl_db/kvs.sqlitedb",
)

private val wrapperAidPattern = Regex("^[0-9a-f]{16}$")
private val wrapperStorefrontPattern = Regex("^[0-9]{6}(?:-[0-9]+(?:,[0-9]+)*)?$")
private val wrapperDigitsPattern = Regex("^[0-9]+$")

private val wrapperSafeAccountFlagKeys = listOf(
    "isDisabledAccount",
    "isRestrictedAccount",
    "isInBadCredit",
    "isInRestrictedRegion",
    "isManagedAccount",
    "underThirteen",
    "hasAgreedToTerms",
    "isInFamily",
    "hasSubscriptionFamilySharingEnabled",
)

// Package-internal test hooks (the reference keeps the equivalent hooks unexported).
internal var wrapperDecodeFlow: (ByteArray, String) -> WrapperFields = { bytes, aid -> wrapperRunFlow(bytes, aid) }
internal var wrapperRenamePath: (File, File) -> Boolean = { oldPath, newPath -> oldPath.renameTo(newPath) }

private data class WrapperJWTClaims(val dsid: String, val iat: Double, val exp: Double)

/** Ordered fields are used where Go encodes a struct; plain maps are key-sorted like encoding/json. */
private class WrapperOrderedObject(val fields: List<Pair<String, Any?>>)

private fun wrapperNowSeconds(): Double = System.currentTimeMillis() / 1000.0

private fun wrapperReadNow(nowSeconds: Double?): Double = nowSeconds ?: wrapperNowSeconds()

private fun wrapperFailure(message: String, cause: Throwable? = null): Nothing =
    throw WrapperMigrationException(message, cause)

private fun wrapperCorrupt(cause: Throwable? = null): Nothing =
    wrapperFailure("account: could not read wrapper data: invalid file, SQLite schema, or account metadata", cause)

private fun wrapperExpandPath(path: File): File {
    val raw = path.path
    if (raw == "~" || raw.startsWith("~/") || raw.startsWith("~\\")) {
        val home = System.getProperty("user.home")
        if (!home.isNullOrEmpty()) {
            return if (raw == "~") File(home) else File(home, raw.substring(2))
        }
    }
    return path
}

private fun wrapperGoTrim(value: String): String {
    var start = 0
    var end = value.length
    fun isSpace(c: Char): Boolean = c.isWhitespace() || Character.isSpaceChar(c) || c == '\u0085'
    while (start < end && isSpace(value[start])) start++
    while (end > start && isSpace(value[end - 1])) end--
    return value.substring(start, end)
}

private fun wrapperReadText(path: File, displayName: String): String {
    val raw = try {
        path.readBytes()
    } catch (e: IOException) {
        wrapperCorrupt(e)
    }
    val text = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(raw)).toString()
    } catch (e: CharacterCodingException) {
        wrapperCorrupt(e)
    }
    val value = wrapperGoTrim(text)
    if (value.isEmpty()) wrapperFailure("account: wrapper file is empty: $displayName")
    return value
}

private fun wrapperReadJwtClaims(token: String): WrapperJWTClaims {
    val bad = "account: DEV_TOKEN must be a JWT with dsid, iat and exp claims"
    val parts = token.split('.')
    if (parts.size != 3) wrapperFailure(bad)
    var seg = parts[1]
    val rem = seg.length % 4
    if (rem != 0) seg += "=".repeat(4 - rem)
    if (seg.any { !(it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' || it == '=') }) {
        wrapperFailure(bad)
    }
    val raw = try {
        AmEncoding.base64UrlDecode(seg)
    } catch (_: IllegalArgumentException) {
        wrapperFailure(bad)
    }
    val doc = try {
        Json.parseToJsonElement(raw.decodeToString()) as? JsonObject ?: wrapperFailure(bad)
    } catch (_: IllegalArgumentException) {
        wrapperFailure(bad)
    }
    val dsid = wrapperFormatDsid(doc["dsid"]) ?: wrapperFailure(bad)
    if (!wrapperDigitsPattern.matches(dsid)) wrapperFailure(bad)
    val iat = wrapperFiniteNumber(doc["iat"]) ?: wrapperFailure(bad)
    val exp = wrapperFiniteNumber(doc["exp"]) ?: wrapperFailure(bad)
    return WrapperJWTClaims(dsid, iat, exp)
}

private fun wrapperFormatDsid(value: Any?): String? = when (value) {
    null -> null
    is String -> value.ifEmpty { null }
    is JsonNull -> null
    is JsonPrimitive -> {
        if (value.isString) value.content.ifEmpty { null }
        else value.contentOrNull?.takeUnless { it == "true" || it == "false" || it == "null" }?.ifEmpty { null }
    }
    is Long -> value.toString()
    is Int -> value.toString()
    is Double -> if (!value.isFinite() || value % 1.0 != 0.0) null else value.toLong().toString()
    else -> null
}

private fun wrapperFiniteNumber(value: Any?): Double? = when (value) {
    is JsonPrimitive -> if (value.isString || value is JsonNull) null
        else value.doubleOrNull?.takeIf { it.isFinite() }
    is Double -> value.takeIf { it.isFinite() }
    is Long -> value.toDouble()
    is Int -> value.toDouble()
    else -> null
}

private fun wrapperJsonToNative(element: JsonElement): Any? = when (element) {
    JsonNull -> null
    is JsonObject -> LinkedHashMap<String, Any?>().also { out ->
        for ((key, value) in element) out[key] = wrapperJsonToNative(value)
    }
    is JsonArray -> element.map(::wrapperJsonToNative)
    is JsonPrimitive -> when {
        element.isString -> element.content
        element.booleanOrNull != null -> element.booleanOrNull
        else -> element.content.toDoubleOrNull() ?: wrapperCorrupt()
    }
    else -> null
}

private fun wrapperParseAccountFlags(raw: Any?): Map<String, Any?> {
    if (raw == null) return emptyMap()
    if (raw !is String) wrapperCorrupt()
    if (raw.isEmpty()) return emptyMap()
    val parsed = try {
        Json.parseToJsonElement(raw)
    } catch (_: IllegalArgumentException) {
        wrapperCorrupt()
    }
    val obj = parsed as? JsonObject ?: wrapperFailure("account: wrapper accountFlags must be a JSON object")
    @Suppress("UNCHECKED_CAST")
    return wrapperJsonToNative(obj) as Map<String, Any?>
}

private fun wrapperSanitizeAccountFlags(flags: Map<String, Any?>): Map<String, Boolean> {
    val out = LinkedHashMap<String, Boolean>()
    for (key in wrapperSafeAccountFlagKeys) {
        val value = flags[key]
        if (value is Boolean) out[key] = value
    }
    return out
}

private fun wrapperParseGoFloat(text: String): Double? {
    val trimmed = wrapperGoTrim(text)
    val normalized = when (trimmed) {
        "Inf", "+Inf", "Infinity", "+Infinity" -> "Infinity"
        "-Inf", "-Infinity" -> "-Infinity"
        else -> trimmed
    }
    return try {
        java.lang.Double.parseDouble(normalized)
    } catch (_: NumberFormatException) {
        null
    }
}

private fun wrapperParseCookieExpiry(raw: Any?): Double? {
    if (raw == null) return null
    var seconds = when (raw) {
        is Double -> raw
        is Long -> raw.toDouble()
        is Int -> raw.toDouble()
        is String -> wrapperParseGoFloat(raw) ?: wrapperCorrupt()
        else -> wrapperCorrupt()
    }
    if (!seconds.isFinite()) wrapperFailure("account: invalid wrapper cookie expiry")
    if (seconds <= 0.0) return null
    if (seconds <= 1e10) seconds += APPLE_CORE_DATA_EPOCH_OFFSET
    return seconds
}

private fun wrapperFormatFloatG(value: Double): String {
    if (!value.isFinite()) return value.toString()
    if (value == 0.0) return if (1.0 / value < 0.0) "-0" else "0"
    val abs = kotlin.math.abs(value)
    if (abs >= 1e-4 && abs < 1e6 && value % 1.0 == 0.0) return value.toLong().toString()
    return value.toString().replace("E", "e").replace("e+0", "e+").replace("e-0", "e-")
}

private fun wrapperAnyToString(value: Any?): String = when (value) {
    null -> "None"
    is String -> value
    is ByteArray -> value.toString(Charsets.UTF_8)
    is Long -> value.toString()
    is Int -> value.toString()
    is Double -> wrapperFormatFloatG(value)
    else -> value.toString()
}

private fun wrapperNormalizeCookies(cookies: List<WrapperCookie>): List<WrapperCookie> = cookies.mapNotNull { c ->
    if (c.name.isEmpty()) null
    else c.copy(
        domain = c.domain.ifEmpty { DEFAULT_COOKIE_DOMAIN },
        path = c.path.ifEmpty { "/" },
        expires = c.expires,
    )
}

/** Read and validate a complete legacy wrapper directory without modifying it. */
fun ReadWrapperDir(dir: File, nowSeconds: Double = wrapperNowSeconds()): WrapperData =
    wrapperReadDirAt(wrapperExpandPath(dir), nowSeconds)

fun ReadWrapperDir(dir: String, nowSeconds: Double = wrapperNowSeconds()): WrapperData =
    ReadWrapperDir(File(dir), nowSeconds)

private fun wrapperReadDirAt(root: File, nowSeconds: Double): WrapperData {
    val missing = wrapperRequiredFiles.filter { rel -> !File(root, rel.replace('/', File.separatorChar)).isFile }
    if (missing.isNotEmpty()) {
        wrapperFailure("account: incomplete wrapper data directory; missing: ${missing.joinToString(", ")}")
    }

    val mediaPath = wrapperFindMediaTokenFile(root)
    val aid = wrapperReadText(File(root, "ANDROID_ID"), "ANDROID_ID")
    if (!wrapperAidPattern.matches(aid)) wrapperFailure("account: ANDROID_ID must contain 16 lowercase hex characters")
    val storefront = wrapperReadText(File(root, "STOREFRONT_ID"), "STOREFRONT_ID")
    if (!wrapperStorefrontPattern.matches(storefront)) wrapperFailure("account: invalid STOREFRONT_ID")
    val apiToken = wrapperReadText(File(root, "DEV_TOKEN"), "DEV_TOKEN")
    val claims = wrapperReadJwtClaims(apiToken)
    val mediaToken = wrapperReadText(mediaPath, mediaPath.name)

    val accountsDb = try {
        openSQLiteReadOnly(File(root, "mpl_db/accounts.sqlitedb"))
    } catch (e: WrapperSqliteException) {
        wrapperCorrupt(e)
    }
    val accountTable = try {
        accountsDb.readTableRowsWithColumns("account")
    } catch (e: WrapperSqliteException) {
        wrapperCorrupt(e)
    }
    if (!sqliteHasColumns(accountTable.columns, "dsid", "storeFront", "accountFlags", "id", "active")) wrapperCorrupt()
    val activeRows = accountTable.rows.filter { row ->
        sqliteAsInt64(sqliteRowField(row, "active").first) == 1L
    }
    val candidates = if (activeRows.isNotEmpty()) activeRows else accountTable.rows
    if (candidates.size != 1) wrapperFailure("account: wrapper accounts must identify exactly one active account")
    val acctRow = candidates[0]
    val dsid = wrapperFormatDsid(sqliteRowField(acctRow, "dsid").first) ?: wrapperCorrupt()
    if (dsid != claims.dsid) wrapperFailure("account: DEV_TOKEN dsid does not match wrapper account dsid")
    val flags = wrapperParseAccountFlags(sqliteRowField(acctRow, "accountFlags").first)

    val kvsDb = try {
        openSQLiteReadOnly(File(root, "mpl_db/kvs.sqlitedb"))
    } catch (e: WrapperSqliteException) {
        wrapperCorrupt(e)
    }
    val kvsTable = try {
        kvsDb.readTableRowsWithColumns("value")
    } catch (e: WrapperSqliteException) {
        wrapperCorrupt(e)
    }
    if (!sqliteHasColumns(kvsTable.columns, "key", "value")) wrapperCorrupt()
    val xtokenRows = ArrayList<Map<String, Any?>>()
    val matchingRows = ArrayList<Map<String, Any?>>()
    val wantedKey = "Account.XToken:$dsid"
    for (row in kvsTable.rows) {
        val (keyRaw, hasKey) = sqliteRowField(row, "key")
        val (_, hasValue) = sqliteRowField(row, "value")
        if (!hasKey || !hasValue) wrapperCorrupt()
        val keyString = keyRaw as? String ?: continue
        if (!keyString.startsWith("Account.XToken:")) continue
        xtokenRows.add(row)
        if (keyString == wantedKey) matchingRows.add(row)
    }
    if (matchingRows.isEmpty() && xtokenRows.size == 1) {
        matchingRows.add(xtokenRows[0])
    }
    if (matchingRows.size != 1) wrapperFailure("account: wrapper account requires one 52-character Account.XToken password token")
    val passwordToken = sqliteRowField(matchingRows[0], "value").first as? String
    if (passwordToken == null || passwordToken.toByteArray(Charsets.UTF_8).size != 52) {
        wrapperFailure("account: wrapper account requires one 52-character Account.XToken password token")
    }

    val cookiesDb = try {
        openSQLiteReadOnly(File(root, "mpl_db/cookies.sqlitedb"))
    } catch (e: WrapperSqliteException) {
        wrapperCorrupt(e)
    }
    val cookieTable = try {
        cookiesDb.readTableRowsWithColumns("cookies")
    } catch (e: WrapperSqliteException) {
        wrapperCorrupt(e)
    }
    if (!sqliteHasColumns(cookieTable.columns, "name", "value", "domain", "path", "expire_time")) wrapperCorrupt()
    val cookies = ArrayList<WrapperCookie>(cookieTable.rows.size)
    for (row in cookieTable.rows) {
        val nameLookup = sqliteRowField(row, "name")
        val valueLookup = sqliteRowField(row, "value")
        val domainLookup = sqliteRowField(row, "domain")
        val pathLookup = sqliteRowField(row, "path")
        val expiryLookup = sqliteRowField(row, "expire_time")
        if (!nameLookup.second || !valueLookup.second || !domainLookup.second || !pathLookup.second || !expiryLookup.second) {
            wrapperCorrupt()
        }
        val expires = wrapperParseCookieExpiry(expiryLookup.first)
        cookies.add(
            WrapperCookie(
                name = wrapperAnyToString(nameLookup.first),
                value = wrapperAnyToString(valueLookup.first),
                domain = domainLookup.first as? String ?: "",
                path = pathLookup.first as? String ?: "",
                expires = expires,
            )
        )
    }

    val container = try {
        File(root, "adi.pb").readBytes()
    } catch (e: IOException) {
        wrapperCorrupt(e)
    }
    val sids = try {
        File(root, "IC-Info.sids").readBytes()
    } catch (e: IOException) {
        wrapperCorrupt(e)
    }
    val warnings = ArrayList<String>()
    if (claims.exp <= nowSeconds) warnings.add("DEV_TOKEN has expired; migrated credentials may require refresh")
    return WrapperData(
        androidId = aid,
        storefront = storefront,
        dsid = dsid,
        apiToken = apiToken,
        apiTokenIat = claims.iat,
        apiTokenExp = claims.exp,
        mediaToken = mediaToken,
        passwordToken = passwordToken,
        accountFlags = flags,
        cookies = cookies,
        container = container,
        sids = sids,
        warnings = warnings,
    )
}

private fun wrapperFindMediaTokenFile(root: File): File {
    val error = "account: wrapper data directory must contain exactly one media *_TOKEN file besides DEV_TOKEN"
    val entries = root.listFiles() ?: wrapperFailure(error)
    val matches = entries.filter { entry ->
        entry.name != "DEV_TOKEN" && entry.name.endsWith("_TOKEN") && entry.isFile
    }.sortedBy { it.path }
    if (matches.size != 1) wrapperFailure(error)
    return matches[0]
}

/** Read, authenticate, and convert a wrapper directory without writing to disk. */
fun ConvertWrapperDir(dir: File, nowSeconds: Double = wrapperNowSeconds()): WrapperBundle =
    ConvertWrapperData(wrapperReadDirAt(wrapperExpandPath(dir), nowSeconds))

fun ConvertWrapperDir(dir: String, nowSeconds: Double = wrapperNowSeconds()): WrapperBundle =
    ConvertWrapperDir(File(dir), nowSeconds)

fun ConvertWrapperData(data: WrapperData): WrapperBundle {
    val fields = try {
        wrapperDecodeFlow(data.container, data.androidId)
    } catch (_: Exception) {
        wrapperFailure("account: wrapper container authentication or state decoding failed")
    }
    if (fields.f1 != -1L) wrapperFailure("account: wrapper container must contain a store profile")
    if (fields.f2.size != 60 || fields.f3.size != 272 || fields.f4.size != 32 || fields.f5.size != 8) {
        wrapperFailure("account: wrapper container authentication or state decoding failed")
    }

    val aid = data.androidId
    val guid: String
    val agent: String
    val deviceId: String
    val storeGuid: String
    try {
        guid = BuildGUID(aid, "", "")
        agent = AndroidUserAgent(aid)
        deviceId = DeviceIDFromAndroidID(aid)
        storeGuid = StoreGUIDFromAndroidID(aid)
    } catch (_: Exception) {
        wrapperFailure("account: wrapper container authentication or state decoding failed")
    }

    val state = WrapperProfileState(
        profile = fields.f1.toULong(),
        profileData = fields.f2.copyOf(),
        secondary = fields.f3.copyOf(),
        encryptedSeed = fields.f4.copyOf(),
        extraData = fields.f5.copyOf(),
    )
    val profileData = state.profileData
    val secondary = state.secondary
    val encryptedSeed = state.encryptedSeed
    val extraData = state.extraData
    // The adapted profile carries the migrated Store ADI state so WindowsStoreRuntime,
    // AdiWindowsProfile.fromDeviceProfile and AccountStore/CredentialCodec round-trips
    // can use the wrapper-imported profile without re-reading the raw container.
    val profile = DeviceProfile(
        storefront = data.storefront,
        platformName = "store",
        deviceId = deviceId,
        androidId = aid,
        guid = guid,
        storeGuid = storeGuid,
        userAgent = agent,
        localUserHash = "",
        routingInfo = "",
        state = AdiStateRecord(
            profile = state.profile,
            profileData = AmEncoding.toHex(profileData),
            secondary = AmEncoding.toHex(secondary),
            encryptedSeed = AmEncoding.toHex(encryptedSeed),
            extraData = AmEncoding.toHex(extraData),
            option = null,
        ),
    )
    val deviceDoc = WrapperOrderedObject(
        listOf(
            "android_id" to aid,
            "device_id" to deviceId,
            "store_guid" to storeGuid,
            "guid" to guid,
            "storefront" to data.storefront,
            "local_user_hash" to "",
            "routing_info" to "",
            "platform_name" to "store",
            "user_agent" to agent,
            "state" to WrapperOrderedObject(
                listOf(
                    "profile" to state.profile,
                    "profile_data" to AmEncoding.toHex(profileData),
                    "secondary" to AmEncoding.toHex(secondary),
                    "encrypted_seed" to AmEncoding.toHex(encryptedSeed),
                    "extra_data" to AmEncoding.toHex(extraData),
                    "option" to null,
                )
            ),
        )
    )
    val deviceJson = wrapperJsonIndented(deviceDoc) + "\n"

    val identityDoc = WrapperOrderedObject(
        listOf(
            "username" to "",
            "android_id" to aid,
            "guid" to guid,
            "device_id" to deviceId,
        )
    )
    val identityJson = wrapperJsonIndented(identityDoc) + "\n"

    val normalizedCookies = wrapperNormalizeCookies(data.cookies)
    fun cookieValue(cookie: WrapperCookie): Any = WrapperOrderedObject(
        listOf(
            "name" to cookie.name,
            "value" to cookie.value,
            "domain" to cookie.domain,
            "path" to cookie.path,
            "expires" to cookie.expires,
        )
    )
    val machineId = AmEncoding.base64Encode(profileData)
    val subscription = mapOf("music" to mapOf("status" to "Enabled"))
    val sanitizedFlags = wrapperSanitizeAccountFlags(data.accountFlags)

    val sessionDoc = LinkedHashMap<String, Any?>()
    sessionDoc["dsid"] = data.dsid
    sessionDoc["passwordToken"] = data.passwordToken
    sessionDoc["storefront"] = data.storefront
    sessionDoc["cookies"] = normalizedCookies.map(::cookieValue)
    sessionDoc["userAgent"] = agent
    sessionDoc["guid"] = guid
    sessionDoc["machine_id"] = machineId
    sessionDoc["subscriptionStatus"] = subscription
    sessionDoc["mediaUserToken"] = data.mediaToken
    sessionDoc["apiToken"] = data.apiToken
    sessionDoc["migration"] = mapOf("source" to "wrapper", "subscriptionStatusInferred" to true)
    if (sanitizedFlags.isNotEmpty()) sessionDoc["accountFlags"] = sanitizedFlags
    if (data.apiTokenExp > 0.0) sessionDoc["apiTokenExpiresAt"] = data.apiTokenExp
    if (data.apiTokenIat > 0.0) sessionDoc["mediaUserTokenAcquiredAt"] = data.apiTokenIat
    val sessionJson = wrapperJsonIndented(sessionDoc) + "\n"

    val storeAccount = LinkedHashMap<String, Any?>()
    storeAccount["dsPersonId"] = data.dsid
    storeAccount["passwordToken"] = data.passwordToken
    storeAccount["subscriptionStatus"] = subscription
    if (sanitizedFlags.isNotEmpty()) storeAccount["accountFlags"] = sanitizedFlags
    val storeDoc = LinkedHashMap<String, Any?>()
    storeDoc["guid"] = guid
    storeDoc["user_agent"] = agent
    storeDoc["machine_id"] = machineId
    storeDoc["storefront"] = data.storefront
    storeDoc["cookies"] = normalizedCookies.map(::cookieValue)
    storeDoc["account"] = storeAccount
    val storeJson = wrapperJsonIndented(storeDoc) + "\n"

    val adaptedSession = StoreSession(
        accountId = data.dsid,
        displayName = "",
        storefront = data.storefront,
        profile = profile,
        subscription = SubscriptionStatus(
            active = true,
            state = "active",
            rawStatus = "Enabled",
            source = "wrapper",
        ),
        tokens = AMPTokens(
            apiToken = data.apiToken,
            mediaUserToken = data.mediaToken,
            apiTokenExpiresAt = data.apiTokenExp,
            acquiredAt = data.apiTokenIat,
        ),
    )

    return WrapperBundle(
        profile = profile,
        session = adaptedSession,
        profileState = state,
        deviceJson = deviceJson.encodeToByteArray(),
        identityJson = identityJson.encodeToByteArray(),
        sessionJson = sessionJson.encodeToByteArray(),
        storeJson = storeJson.encodeToByteArray(),
        sids = data.sids.copyOf(),
        cookieCount = data.cookies.size,
        warnings = data.warnings.toList(),
        sanitizedAccountFlags = sanitizedFlags,
    )
}

// ---- Minimal Go-compatible MarshalIndent subset used for the wrapper documents ----

private fun wrapperJsonIndented(value: Any?): String {
    val out = StringBuilder()
    wrapperWriteJson(out, value, 0)
    return out.toString()
}

private fun wrapperWriteIndent(out: StringBuilder, level: Int) {
    repeat(level) { out.append("  ") }
}

private fun wrapperWriteJsonString(out: StringBuilder, value: String) {
    out.append('"')
    var i = 0
    while (i < value.length) {
        val c = value[i]
        when {
            c == '"' -> out.append("\\\"")
            c == '\\' -> out.append("\\\\")
            c == '\n' -> out.append("\\n")
            c == '\r' -> out.append("\\r")
            c == '\t' -> out.append("\\t")
            c == '\b' -> out.append("\\b")
            c == '\u000C' -> out.append("\\f")
            c < ' ' -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            c == '<' || c == '>' || c == '&' -> out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            c == '\u2028' || c == '\u2029' -> out.append("\\u").append(c.code.toString(16))
            Character.isHighSurrogate(c) -> {
                if (i + 1 < value.length && Character.isLowSurrogate(value[i + 1])) {
                    out.append(c).append(value[i + 1])
                    i++
                } else {
                    out.append("\\ufffd")
                }
            }
            Character.isLowSurrogate(c) -> out.append("\\ufffd")
            else -> out.append(c)
        }
        i++
    }
    out.append('"')
}

private fun wrapperGoFloatJson(value: Double): String {
    if (!value.isFinite()) throw WrapperMigrationException("account: non-finite JSON number")
    if (value == 0.0) return if (1.0 / value < 0.0) "-0" else "0"
    val abs = kotlin.math.abs(value)
    if (abs < 1e21) {
        val dec = BigDecimal.valueOf(value).stripTrailingZeros()
        if (dec.scale() <= 0) return dec.toPlainString()
        if (abs >= 1e-6) return dec.toPlainString()
    }
    return value.toString().replace("E", "e").replace("e+0", "e+").replace("e-0", "e-")
}

private fun wrapperWriteJson(out: StringBuilder, value: Any?, level: Int) {
    when (value) {
        null, is JsonNull -> out.append("null")
        is Boolean -> out.append(if (value) "true" else "false")
        is String -> wrapperWriteJsonString(out, value)
        is ULong -> out.append(value.toString())
        is Long, is Int, is Short, is Byte -> out.append(value.toString())
        is Double -> out.append(wrapperGoFloatJson(value))
        is Float -> out.append(wrapperGoFloatJson(value.toDouble()))
        is JsonPrimitive -> {
            if (value.isString) wrapperWriteJsonString(out, value.content) else out.append(value.content)
        }
        is WrapperOrderedObject -> wrapperWriteObject(out, value.fields, level, sortKeys = false)
        is Map<*, *> -> wrapperWriteObject(out, value.entries.map { it.key.toString() to it.value }, level, sortKeys = true)
        is JsonObject -> wrapperWriteObject(out, value.entries.map { it.key to it.value }, level, sortKeys = true)
        is Iterable<*> -> wrapperWriteArray(out, value.toList(), level)
        is JsonArray -> wrapperWriteArray(out, value.toList(), level)
        else -> wrapperWriteJsonString(out, value.toString())
    }
}

private fun wrapperWriteObject(out: StringBuilder, raw: List<Pair<String, Any?>>, level: Int, sortKeys: Boolean) {
    val entries = if (sortKeys) raw.sortedBy { it.first } else raw
    if (entries.isEmpty()) {
        out.append("{}")
        return
    }
    out.append("{\n")
    for ((i, entry) in entries.withIndex()) {
        wrapperWriteIndent(out, level + 1)
        wrapperWriteJsonString(out, entry.first)
        out.append(": ")
        wrapperWriteJson(out, entry.second, level + 1)
        if (i + 1 < entries.size) out.append(',')
        out.append('\n')
    }
    wrapperWriteIndent(out, level)
    out.append('}')
}

private fun wrapperWriteArray(out: StringBuilder, values: List<Any?>, level: Int) {
    if (values.isEmpty()) {
        out.append("[]")
        return
    }
    out.append("[\n")
    for ((i, value) in values.withIndex()) {
        wrapperWriteIndent(out, level + 1)
        wrapperWriteJson(out, value, level + 1)
        if (i + 1 < values.size) out.append(',')
        out.append('\n')
    }
    wrapperWriteIndent(out, level)
    out.append(']')
}

// ---- Atomic migration with verification and rollback ----

private fun wrapperResolveNoSymlink(absPath: File, isDestinationDirectory: Boolean): File {
    if (isDestinationDirectory) {
        val parent = absPath.parentFile
        val expected = if (parent != null) File(parent.canonicalFile, absPath.name) else absPath
        if (absPath.canonicalFile != expected) {
            wrapperFailure("account: target state directory must not be a symbolic link")
        }
    }
    return absPath.canonicalFile
}

private fun wrapperPathOverlap(a: File, b: File): Boolean {
    val ap = a.path
    val bp = b.path
    val ignoreCase = System.getProperty("os.name").lowercase().contains("windows")
    fun equal(x: String, y: String) = if (ignoreCase) x.equals(y, ignoreCase = true) else x == y
    fun within(base: String, target: String): Boolean {
        if (equal(base, target)) return true
        val prefix = if (base.endsWith(File.separator)) base else base + File.separator
        return target.length > prefix.length && (if (ignoreCase) target.startsWith(prefix, ignoreCase = true) else target.startsWith(prefix))
    }
    return within(ap, bp) || within(bp, ap)
}

private fun wrapperCheckNilCodecOverwrite(dir: File) {
    for (name in listOf("device.json", "session.json", "store.json")) {
        val file = File(dir, name)
        if (!file.exists()) continue
        val raw = try {
            file.readBytes()
        } catch (e: IOException) {
            throw e
        }
        if (isEncryptedEnvelope(raw)) throw ErrCredentialLocked()
    }
}

private fun wrapperSeal(purpose: String, plaintext: ByteArray, codec: StorageCodec?): ByteArray {
    if (codec == null) return plaintext
    return codec.seal(purpose, plaintext)
}

private fun wrapperOpen(purpose: String, raw: ByteArray, codec: StorageCodec?): ByteArray {
    if (codec == null) {
        if (isEncryptedEnvelope(raw)) throw ErrCredentialLocked()
        return raw
    }
    return codec.open(purpose, raw)
}

private fun wrapperWritePrivateExclusive(file: File, data: ByteArray) {
    if (file.exists() || !file.createNewFile()) throw IOException("path already exists")
    FileOutputStream(file).use { stream ->
        stream.write(data)
        stream.flush()
        stream.fd.sync()
    }
    wrapperApplyMode(file, directory = false)
}

private fun wrapperApplyMode(file: File, directory: Boolean) {
    // Best effort only: java.io.File exposes no POSIX mode and this also runs on
    // Windows. FileKey/account privacy still relies on the platform app sandbox.
    try {
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
        if (directory) file.setExecutable(true, true)
    } catch (_: SecurityException) {
        // Ignore where the platform disallows chmod-style operations.
    }
}

private fun wrapperDeleteTree(file: File) {
    if (file.isDirectory) {
        file.listFiles()?.forEach(::wrapperDeleteTree)
    }
    file.delete()
}

private fun wrapperCreateTempDirectory(parent: File, prefix: String): File {
    var attempt = 0
    while (attempt < 100) {
        val probe = File.createTempFile(prefix, ".tmp", parent)
        if (!probe.delete()) throw IOException("cannot prepare temporary directory")
        if (probe.mkdir()) return probe
        attempt++
    }
    throw IOException("cannot create temporary directory")
}

private fun wrapperCreateTempPath(parent: File, prefix: String): File {
    val probe = File.createTempFile(prefix, ".tmp", parent)
    if (!probe.delete()) throw IOException("cannot prepare temporary path")
    return probe
}

private fun wrapperReadJsonMap(raw: ByteArray): JsonObject =
    Json.parseToJsonElement(raw.decodeToString()) as? JsonObject ?: throw IllegalArgumentException("not an object")

private fun wrapperJsonStr(obj: JsonObject?, key: String): String? =
    (obj?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun wrapperVerifyStaging(staging: File, codec: StorageCodec?, nowSeconds: Double) {
    val deviceFail = "account: migrated device failed verification"
    val sessionFail = "account: migrated session failed subscription precheck"
    val storeFail = "account: migrated store session failed verification"
    val deviceDoc = try {
        wrapperReadJsonMap(wrapperOpen(PURPOSE_DEVICE, File(staging, "device.json").readBytes(), codec))
    } catch (e: Exception) {
        wrapperFailure(deviceFail, e)
    }
    val aid = wrapperJsonStr(deviceDoc, "android_id") ?: wrapperFailure(deviceFail)
    val guid = wrapperJsonStr(deviceDoc, "guid") ?: wrapperFailure(deviceFail)
    val deviceId = wrapperJsonStr(deviceDoc, "device_id") ?: wrapperFailure(deviceFail)
    val storeGuid = wrapperJsonStr(deviceDoc, "store_guid") ?: wrapperFailure(deviceFail)
    if (!wrapperAidPattern.matches(aid)) wrapperFailure(deviceFail)
    try {
        if (!VerifyGUID(guid, aid)) wrapperFailure(deviceFail)
    } catch (_: Exception) {
        wrapperFailure(deviceFail)
    }
    if (storeGuid.length != 12 || deviceId.length != 36) wrapperFailure(deviceFail)
    val state = deviceDoc["state"] as? JsonObject ?: wrapperFailure(deviceFail)
    if (wrapperJsonStr(state, "profile_data")?.length != 120 ||
        wrapperJsonStr(state, "secondary")?.length != 544 ||
        wrapperJsonStr(state, "encrypted_seed")?.length != 64 ||
        wrapperJsonStr(state, "extra_data")?.length != 16 ||
        state["profile"]?.toString() != "18446744073709551615"
    ) wrapperFailure(deviceFail)

    val identityDoc = try {
        wrapperReadJsonMap(File(staging, "identity.json").readBytes())
    } catch (e: Exception) {
        wrapperFailure(deviceFail, e)
    }
    if (wrapperJsonStr(identityDoc, "android_id") != aid ||
        wrapperJsonStr(identityDoc, "guid") != guid ||
        wrapperJsonStr(identityDoc, "device_id") != deviceId
    ) wrapperFailure(deviceFail)

    val session = try {
        wrapperReadJsonMap(wrapperOpen(PURPOSE_SESSION, File(staging, "session.json").readBytes(), codec))
    } catch (e: Exception) {
        wrapperFailure(sessionFail, e)
    }
    val dsid = wrapperJsonStr(session, "dsid") ?: wrapperFailure(sessionFail)
    val passwordToken = wrapperJsonStr(session, "passwordToken") ?: wrapperFailure(sessionFail)
    val sub = session["subscriptionStatus"] as? JsonObject
    val music = sub?.get("music") as? JsonObject
    val status = wrapperJsonStr(music, "status") ?: ""
    if (!status.equals("Enabled", ignoreCase = true) && !status.equals("active", ignoreCase = true)) {
        wrapperFailure(sessionFail)
    }
    if (dsid.isEmpty() || passwordToken.toByteArray(Charsets.UTF_8).size != 52) wrapperFailure(sessionFail)

    val store = try {
        wrapperReadJsonMap(wrapperOpen(PURPOSE_SESSION, File(staging, "store.json").readBytes(), codec))
    } catch (e: Exception) {
        wrapperFailure(storeFail, e)
    }
    val account = store["account"] as? JsonObject
    if (wrapperJsonStr(account, "dsPersonId") != dsid || wrapperJsonStr(account, "passwordToken") != passwordToken) {
        wrapperFailure(storeFail)
    }
}

/**
 * Atomically publish a verified wrapper-derived state directory. Existing
 * targets are preserved on failure and moved back if the final rename fails.
 */
fun MigrateWrapper(
    srcDir: File,
    dstDir: File,
    options: WrapperMigrateOptions = WrapperMigrateOptions(),
): WrapperMigrateResult {
    val nowSeconds = wrapperReadNow(options.nowSeconds)
    val srcAbs = wrapperExpandPath(srcDir).absoluteFile
    val dstAbs = wrapperExpandPath(dstDir).absoluteFile
    val srcResolved = wrapperResolveNoSymlink(srcAbs, isDestinationDirectory = false)
    val dstResolved = wrapperResolveNoSymlink(dstAbs, isDestinationDirectory = true)
    if (wrapperPathOverlap(srcResolved, dstResolved)) {
        wrapperFailure("account: wrapper source and target state directories must not overlap")
    }

    val existing = dstAbs.exists()
    if (existing) {
        if (!options.overwrite || !dstAbs.isDirectory) {
            wrapperFailure("account: target state directory already exists; choose a new --state or use --overwrite")
        }
        if (options.storageCodec == null) {
            try {
                wrapperCheckNilCodecOverwrite(dstAbs)
            } catch (e: ErrCredentialLocked) {
                throw e
            } catch (e: IOException) {
                wrapperFailure("account: could not publish migrated state directory", e)
            }
        }
    }

    val bundle = ConvertWrapperDir(srcResolved, nowSeconds)
    val devOut = try {
        wrapperSeal(PURPOSE_DEVICE, bundle.deviceJson, options.storageCodec)
    } catch (e: ErrCredentialLocked) {
        throw e
    } catch (e: Exception) {
        wrapperFailure("account: seal device.json: ${e.message}", e)
    }
    val sessOut = try {
        wrapperSeal(PURPOSE_SESSION, bundle.sessionJson, options.storageCodec)
    } catch (e: ErrCredentialLocked) {
        throw e
    } catch (e: Exception) {
        wrapperFailure("account: seal session.json: ${e.message}", e)
    }
    val storeOut = try {
        wrapperSeal(PURPOSE_SESSION, bundle.storeJson, options.storageCodec)
    } catch (e: ErrCredentialLocked) {
        throw e
    } catch (e: Exception) {
        wrapperFailure("account: seal store.json: ${e.message}", e)
    }

    val parentDir = dstAbs.parentFile ?: wrapperFailure("account: could not publish migrated state directory")
    if (!parentDir.isDirectory && !parentDir.mkdirs() && !parentDir.isDirectory) {
        wrapperFailure("account: could not publish migrated state directory")
    }
    val staging = try {
        wrapperCreateTempDirectory(parentDir, ".amcore-migrate-")
    } catch (e: IOException) {
        wrapperFailure("account: could not publish migrated state directory", e)
    }
    wrapperApplyMode(staging, directory = true)
    var cleanupStaging = true
    try {
        val items = listOf(
            "device.json" to devOut,
            "identity.json" to bundle.identityJson,
            "session.json" to sessOut,
            "store.json" to storeOut,
            "IC-Info.sids" to bundle.sids,
        )
        try {
            for ((name, data) in items) wrapperWritePrivateExclusive(File(staging, name), data)
        } catch (e: IOException) {
            wrapperFailure("account: could not publish migrated state directory", e)
        }
        try {
            wrapperVerifyStaging(staging, options.storageCodec, nowSeconds)
        } catch (e: WrapperMigrationException) {
            throw e
        } catch (e: Exception) {
            wrapperFailure("account: migrated device failed verification", e)
        }

        var backup: File? = null
        if (dstAbs.exists()) {
            val currentParent = dstAbs.parentFile
            val expected = if (currentParent != null) File(currentParent.canonicalFile, dstAbs.name) else dstAbs
            if (dstAbs.canonicalFile != expected) {
                wrapperFailure("account: target state directory must not be a symbolic link")
            }
            if (!options.overwrite || !dstAbs.isDirectory) {
                wrapperFailure("account: target state directory appeared during migration; use --overwrite")
            }
            if (options.storageCodec == null) {
                try {
                    wrapperCheckNilCodecOverwrite(dstAbs)
                } catch (e: ErrCredentialLocked) {
                    throw e
                } catch (e: IOException) {
                    wrapperFailure("account: could not publish migrated state directory", e)
                }
            }
            val tmpBackup = try {
                wrapperCreateTempPath(parentDir, ".amcore-migrate-old-")
            } catch (e: IOException) {
                wrapperFailure("account: could not publish migrated state directory", e)
            }
            if (!wrapperRenamePath(dstAbs, tmpBackup)) {
                wrapperFailure("account: could not publish migrated state directory")
            }
            backup = tmpBackup
        }

        if (!wrapperRenamePath(staging, dstAbs)) {
            backup?.let { wrapperRenamePath(it, dstAbs) }
            wrapperFailure("account: could not publish migrated state directory")
        }
        cleanupStaging = false
        backup?.let(::wrapperDeleteTree)
    } finally {
        if (cleanupStaging) wrapperDeleteTree(staging)
    }

    return WrapperMigrateResult(
        state = dstAbs.path,
        verified = true,
        files = listOf("device.json", "identity.json", "session.json", "store.json", "IC-Info.sids"),
        profile = "store",
        guidF2 = DefaultF2,
        subscriptionStatusInferred = true,
        precheck = WrapperPrecheckResult(state = "active", source = "session"),
        cookieCount = bundle.cookieCount,
        warnings = bundle.warnings.toList(),
    )
}

fun MigrateWrapper(
    srcDir: String,
    dstDir: String,
    options: WrapperMigrateOptions = WrapperMigrateOptions(),
): WrapperMigrateResult = MigrateWrapper(File(srcDir), File(dstDir), options)
