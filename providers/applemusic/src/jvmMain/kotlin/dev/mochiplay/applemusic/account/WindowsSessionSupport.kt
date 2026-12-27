package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmHttpException
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.CookieJar
import dev.mochiplay.applemusic.internal.http.RequestOptions
import dev.mochiplay.applemusic.internal.plist.PlistCodec
import dev.mochiplay.applemusic.internal.plist.PlistValue
import java.io.EOFException
import java.io.IOException
import java.math.BigInteger
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.logging.Logger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Coroutine context element enabling HTTP 429 cooldown retries inside the sign-in flow only.
 * Non-sign-in callers (e.g. playback) do not install this element and keep immediate 429 errors.
 */
class SignInRateLimitRetry(
    val maxRetries: Int = DEFAULT_MAX_RETRIES,
    val baseDelayMs: Long = DEFAULT_BASE_DELAY_MS,
    val maxDelayMs: Long = DEFAULT_MAX_DELAY_MS,
    val nowMsFn: () -> Long = { System.currentTimeMillis() },
    val delayFn: suspend (Long) -> Unit = { delay(it) },
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SignInRateLimitRetry> {
        const val DEFAULT_MAX_RETRIES = 5
        const val DEFAULT_BASE_DELAY_MS = 2_000L
        const val DEFAULT_MAX_DELAY_MS = 60_000L
    }

    internal fun retryDelayMs(retryNumber: Int, retryAfterHeader: String?): Long {
        val raw = retryAfterHeader?.trim().orEmpty()
        val serverDelay = if (raw.isNotEmpty()) WindowsSupport.defaultRetryDelayMs(raw, nowMsFn()) else null
        val expShift = (retryNumber - 1).coerceIn(0, 6)
        val backoff = (baseDelayMs shl expShift).coerceAtMost(maxDelayMs)
        return (serverDelay ?: backoff).coerceIn(0L, maxDelayMs)
    }
}

private val rateLimitSignInLog: Logger = Logger.getLogger("dev.mochiplay.applemusic.signin")

/** Raised for Windows Store / GrandSlam authentication and playback failures (Go `windowsStatusError` / `fmt.Errorf`). */
class WindowsAuthException(
    message: String,
    /** True when the failure classifies as an expired Store session (Go `errors.Is(err, ErrSessionExpired)`). */
    val sessionExpired: Boolean = false,
    val httpStatus: Int? = null,
    val retryAfterMs: Long? = null,
    val retryAfterSeconds: Long? = null,
    val failureType: String = "",
    val errorCode: String = "",
    cause: Throwable? = null,
) : RuntimeException(message) {
    init {
        if (cause != null) initCause(cause)
    }
}

/** Kotlin equivalent of `errors.Is(err, ErrSessionExpired)` for both existing and ported errors. */
fun Throwable.isWindowsSessionExpired(): Boolean = this is ErrSessionExpired || (this as? WindowsAuthException)?.sessionExpired == true

// ---- Port interfaces (glue points for the ADI / SAP / FairPlay / provisioning ports) ----

/** ADI profile selector values used by Go `StateBody.Profile` (ProfileStore / profileGrandSlam). */
const val ADI_PROFILE_STORE_KIND: ULong = 0xFFFFFFFFFFFFFFFFuL
const val ADI_PROFILE_GRANDSLAM_KIND: ULong = 0xFFFFFFFFFFFFFFFEuL
const val ADI_WINDOWS_SECONDARY_SIZE: Int = 208
const val ADI_STORE_SECONDARY_SIZE: Int = 272

/**
 * View of a provisioned ADI [DeviceProfile] as consumed by the Windows session flows.
 * The concrete adapter wraps the project's ADI state (`StateBody`) together with [DeviceProfile].
 */
interface WindowsAdiProfile {
    val metadata: DeviceProfile
    val profileKind: ULong
    val profileData: ByteArray
    val secondaryLength: Int
    val localUserHash: String get() = ""
    val routingInfo: String get() = ""
    val deviceId: String get() = metadata.deviceId

    /** Go `DeviceProfile.anisetteHeaders(unixSeconds)` (X-Apple-I-MD*, client info, locale, ...). */
    fun anisetteHeaders(unixSeconds: Long): Map<String, String>

    /** Go `DeviceProfile.OTPHeader(unixSeconds)` (X-Apple-AMD for Store, X-Apple-I-MD for GrandSlam). */
    fun otpHeader(unixSeconds: Long): String

    /** Go `DeviceProfile.MachineIDHeader()`: base64 of the 60-byte profile_data. */
    fun machineIdHeader(): String = AccountAesUtil.encodeBase64(profileData)

    /** Go `DeviceProfile.StoreID()`: 12-char uppercase hex store GUID. */
    fun storeId(): String {
        var value = metadata.storeGuid
        if (value.isEmpty() && metadata.guid.length == 12) value = metadata.guid
        if (value.length == 12) return value.uppercase(Locale.ROOT)
        if (metadata.androidId.isEmpty()) throw WindowsAuthException("auth: store requests need a 12-character store GUID")
        return storeGUIDFromAndroidID(metadata.androidId)
    }

    /** Go `DeviceProfile.StoreDeviceID()`: 36-char UUID-shaped device identifier. */
    fun storeDeviceId(): String {
        if (metadata.deviceId.length == 36) return metadata.deviceId
        if (metadata.androidId.isEmpty()) throw WindowsAuthException("auth: store requests need a 36-character device id")
        return deviceIDFromAndroidID(metadata.androidId)
    }

    /** Go `DeviceProfile.UserAgent()`. */
    fun userAgent(): String {
        val platform = metadata.platformName.trim()
        val isAndroid = platform.isEmpty() || platform.equals("store", true) || platform.equals("android", true)
        val agent = metadata.userAgent.trim()
        if (agent.isNotEmpty()) return if (isAndroid) normalizeAndroidUserAgent(agent) else metadata.userAgent
        if (isAndroid && metadata.androidId.isNotEmpty()) return androidUserAgent(metadata.androidId)
        return clientEnvironmentFor(platform).userAgent
    }
}

/** Go `windowsVerificationOptions.SelectPhone` callback. */
class WindowsVerificationOptions(
    val method: String = "",
    val phoneNumberId: Int = 0,
    val selectPhone: ((List<TrustedPhoneNumber>) -> Int)? = null,
)

/** Go `windowsPETLoginOptions` (nowMsFn returns epoch milliseconds; null means system clock). */
data class WindowsPETLoginOptions(
    val storeProfile: WindowsAdiProfile? = null,
    val windowsProfile: WindowsAdiProfile? = null,
    val email: String = "",
    val dsid: String = "",
    val pet: String = "",
    val sap: WindowsSapSession? = null,
    val bag: Map<String, Any?>? = null,
    val nowMsFn: (() -> Long)? = null,
    val guid: String = "",
    val userAgent: String = "",
    val bagUrl: String = "",
    val tzOffset: String = "",
    /** null defaults to true (Go `*bool`). */
    val fastNative: Boolean? = null,
    val clientApplication: String = "",
    val extraPayload: Map<String, Any?> = emptyMap(),
    val extraHeaders: Map<String, String> = emptyMap(),
)

/** Go `establishWindowsSessionOptions`. */
data class EstablishWindowsSessionOptions(
    val storeProfile: WindowsAdiProfile? = null,
    /** Provisioned automatically through [WindowsSessionDependencies.provisioner] when null. */
    val windowsProfile: WindowsAdiProfile? = null,
    val email: String = "",
    val password: String = "",
    val twoFactorFn: (suspend () -> String)? = null,
    val verification: WindowsVerificationOptions = WindowsVerificationOptions(),
    val nowMsFn: (() -> Long)? = null,
    val guid: String = "",
    val userAgent: String = "",
    val bagUrl: String = "",
    val tzOffset: String = "",
    /** null defaults to true (Go `*bool`). */
    val triggerPushWhenMissingCallback: Boolean? = null,
)

/** Go `windowsPlaybackOptions` (nowMs null or 0 means now; leaseFormat defaults to "json"). */
data class WindowsPlaybackOptions(
    val guid: String = "",
    val spc: String = "",
    val leaseFormat: String = "",
    val dispatchURL: String = "",
    val tzOffset: String = "",
    val acceptLanguage: String = "",
    val cuid: String = "",
    val nowMs: Long? = null,
    val noSign: Boolean = false,
    val skipFetchPlaylist: Boolean = false,
    val disableTrackFallback: Boolean = false,
)

/** SAP session used by the Windows store flows (Go `SAPSession.Ready` / `Base64Sign`). */
interface WindowsSapSession {
    fun isReady(): Boolean
    suspend fun base64Sign(body: ByteArray): String
}

/** Simple adapter for tests or for wrapping an existing SAP port. */
class CallbackSapSession(
    private val ready: () -> Boolean = { true },
    private val signer: suspend (ByteArray) -> String,
) : WindowsSapSession {
    override fun isReady(): Boolean = ready()
    override suspend fun base64Sign(body: ByteArray): String = signer(body)
}

/** Arguments for opening a SAP session (Go `openSAPSessionWithDeviceType`). */
data class WindowsSapOpenRequest(
    val bag: PlistValue.Dict,
    val headers: Map<String, String>,
    val platform: String,
    val deviceType: UInt,
)

fun interface WindowsSapOpener {
    suspend fun open(request: WindowsSapOpenRequest): WindowsSapSession
}

/** Go `fairplay.GenerateSBSync` (708-byte packet). */
fun interface WindowsSbsyncGenerator {
    fun generate(dsid: ULong, syncType: UInt, profileData: ByteArray, machineId18: ByteArray): ByteArray
}

/** Go `windowsProvisionOptions` subset used by establishWindowsSession when windowsProfile is null. */
data class WindowsProvisioningRequest(
    val nowMs: Long,
    val startUrl: String,
    val finishUrl: String,
)

fun interface WindowsProfileProvisioner {
    suspend fun provision(request: WindowsProvisioningRequest): WindowsAdiProfile
}

/**
 * Optional overrides for the concrete SAP / FairPlay sbsync / ADI provisioning ports.
 * Null entries are filled by `withDefaultPorts` / `defaultWindowsSessionDependencies(http)`
 * inside the session flows, so callers normally do not need to inject anything.
 */
data class WindowsSessionDependencies(
    val sapOpener: WindowsSapOpener? = null,
    val fairplay: WindowsSbsyncGenerator? = null,
    val provisioner: WindowsProfileProvisioner? = null,
)

/** Optional capability for transports that can drop idle keep-alive sockets like Go `http.Client.CloseIdleConnections`. */
interface IdleConnectionCloser {
    fun closeIdleConnections()
}

/** Captured HTTP response used by the Windows flows. */
class WindowsHttpResponse(
    val status: Int,
    val headers: Map<String, List<String>> = emptyMap(),
    val body: ByteArray = ByteArray(0),
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()

    fun headerValues(name: String): List<String> =
        headers.entries.firstOrNull { it.key.equals(name, true) }?.value.orEmpty()
}

internal object WindowsSupport {
    fun bytesTrimLeftSpace(bytes: ByteArray): ByteArray {
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt()
            if (b == ' '.code || b == '\t'.code || b == '\r'.code || b == '\n'.code) i++ else break
        }
        return if (i == 0) bytes else bytes.copyOfRange(i, bytes.size)
    }

    fun jsonToAny(element: JsonElement): Any? = when (element) {
        is JsonNull -> null
        is JsonObject -> LinkedHashMap<String, Any?>().also { out -> element.forEach { (k, v) -> out[k] = jsonToAny(v) } }
        is JsonArray -> element.map { jsonToAny(it) }
        is JsonPrimitive -> when {
            element.isString -> element.content
            element.booleanOrNull != null -> element.booleanOrNull
            else -> element.doubleOrNull ?: element.content
        }
    }

    /** JSON document to Go-like `map[string]any`; null when the document is JSON null. */
    fun parseJsonMap(raw: ByteArray): Map<String, Any?>? {
        val element = Json.parseToJsonElement(raw.decodeToString().trim())
        if (element is JsonNull) return null
        val obj = element as? JsonObject ?: throw IllegalArgumentException("expected JSON object")
        @Suppress("UNCHECKED_CAST")
        return jsonToAny(obj) as Map<String, Any?>
    }

    /** Go `decodePlistOrJSON`: leading-whitespace tolerant JSON object or XML plist dictionary. */
    fun decodePlistOrJSON(body: ByteArray): Map<String, Any?> {
        val trimmed = bytesTrimLeftSpace(body)
        if (trimmed.isEmpty()) throw IllegalArgumentException("auth: empty response body")
        if (trimmed[0] == '{'.code.toByte()) {
            val element = Json.parseToJsonElement(trimmed.decodeToString())
            val obj = element as? JsonObject ?: throw IllegalArgumentException("auth: invalid JSON document")
            @Suppress("UNCHECKED_CAST")
            return jsonToAny(obj) as Map<String, Any?>
        }
        val value = PlistCodec.decodeXml(trimmed)
        val dict = value as? PlistValue.Dict ?: throw IllegalArgumentException("auth: property list root is not a dictionary")
        return dict.toAnyMap()
    }

    /** XML plist (or binary plist) bytes to a Go-like map; used for canned API replies. */
    fun decodePlist(body: ByteArray): Map<String, Any?> {
        val value = PlistCodec.decode(body)
        val dict = value as? PlistValue.Dict ?: throw IllegalArgumentException("auth: property list root is not a dictionary")
        return dict.toAnyMap()
    }

    fun plistDictOf(map: Map<String, Any?>): PlistValue.Dict =
        PlistValue.fromAny(map) as? PlistValue.Dict ?: throw IllegalArgumentException("auth: bag is not a dictionary")

    fun encodePlistXml(map: Map<String, Any?>): ByteArray = PlistCodec.encodeXml(PlistValue.fromAny(map))

    fun stringField(m: Map<*, *>?, key: String): String {
        if (m == null) return ""
        return when (val v = m[key]) {
            is String -> v
            is Double -> v.toLong().toString()
            is Float -> v.toLong().toString()
            is Long -> v.toString()
            is Int -> v.toString()
            is Short -> v.toString()
            is ULong -> v.toString()
            is BigInteger -> v.toString()
            else -> ""
        }
    }

    fun gsaIntField(m: Map<*, *>?, key: String): Int? {
        if (m == null) return null
        return when (val v = m[key]) {
            is Int -> v
            is Long -> v.toInt()
            is Double -> v.toInt()
            is Float -> v.toInt()
            else -> null
        }
    }

    /** Go `cleanCode`: bool/absent -> "", strings trimmed, numbers canonical decimal. */
    fun cleanCode(v: Any?): String = when (v) {
        null -> ""
        is Boolean -> ""
        is String -> v.trim()
        is Int -> v.toString()
        is Long -> v.toString()
        is ULong -> v.toString()
        is Short -> v.toString()
        is Double -> if (v.isFinite() && v == kotlin.math.truncate(v) &&
            v >= Long.MIN_VALUE.toDouble() && v <= Long.MAX_VALUE.toDouble()
        ) v.toLong().toString() else v.toString().trim()
        is Float -> cleanCode(v.toDouble())
        else -> v.toString().trim()
    }

    /** Go `stringField` equivalent when only a raw field value is at hand. */
    fun cleanTextField(m: Map<*, *>?, key: String): String = cleanCode(m?.get(key))

    fun firstNonEmpty(vararg values: String): String {
        for (v in values) if (v.isNotEmpty()) return v
        return ""
    }

    fun extractBytesField(doc: Map<String, Any?>, key: String): ByteArray {
        if (!doc.containsKey(key)) throw WindowsAuthException("auth: missing binary field \"$key\"")
        return when (val v = doc[key]) {
            is ByteArray -> v
            is String -> {
                val clean = v.filterNot { it.isWhitespace() }
                val padded = clean + "=".repeat((4 - clean.length.mod(4)).mod(4))
                try {
                    AmEncoding.base64Decode(padded)
                } catch (e: Exception) {
                    throw IllegalArgumentException("illegal base64 data for field \"$key\"", e)
                }
            }
            else -> throw IllegalArgumentException("auth: field \"$key\" has unexpected type")
        }
    }

    fun cleanSixDigitCode(raw: String): String {
        val code = buildString {
            for (ch in raw) if (!(ch.isWhitespace() || Character.isSpaceChar(ch))) append(ch)
        }
        var valid = code.length == 6
        for (ch in code) if (ch !in '0'..'9') valid = false
        if (!valid) throw WindowsAuthException("auth: the verification code must contain six digits")
        return code
    }

    private val isoUtc = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
            isLenient = false
        }
    }

    /** Go `time.Format("2006-01-02T15:04:05Z")` in UTC. */
    fun formatIsoUtc(epochMs: Long): String = isoUtc.get()!!.format(Date(epochMs))

    private val httpDatePatterns = listOf(
        "EEE, dd MMM yyyy HH:mm:ss zzz",
        "EEEE, dd-MMM-yy HH:mm:ss zzz",
        "EEE MMM d HH:mm:ss yyyy",
    )

    /** Go `http.ParseTime` (RFC1123/RFC850/ANSIC) -> epoch millis, null on failure. */
    fun parseHttpDateMs(raw: String): Long? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        for (pattern in httpDatePatterns) {
            val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
                isLenient = false
            }
            val pos = ParsePosition(0)
            val date = try { fmt.parse(text, pos) } catch (_: Exception) { null }
            if (date != null && pos.index == text.length) return date.time
        }
        return null
    }

    private val cookieDatePatterns = listOf(
        "EEE, dd MMM yyyy HH:mm:ss zzz",
        "EEEE, dd-MMM-yy HH:mm:ss zzz",
        "EEE MMM d HH:mm:ss yyyy",
        "EEE, dd MMM yyyy HH:mm:ss Z",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "EEE, dd-MMM-yyyy HH:mm:ss zzz",
        "EEEE, dd-MMM-yy HH:mm:ss zzz",
    )

    private fun parseLooseDateMs(raw: String): Long? {
        val text = raw.trim()
        for (pattern in cookieDatePatterns) {
            val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
                isLenient = false
            }
            val pos = ParsePosition(0)
            val date = try { fmt.parse(text, pos) } catch (_: Exception) { null }
            if (date != null && pos.index == text.length) return date.time
        }
        return null
    }

    /** Go `parseCookieTime` -> epoch seconds (null when absent/unparseable). */
    fun parseCookieTime(raw: Any?): Double? = when (raw) {
        null -> null
        is Double -> raw
        is Float -> raw.toDouble()
        is Long -> raw.toDouble()
        is Int -> raw.toDouble()
        is String -> {
            val text = raw.trim()
            if (text.isEmpty()) null
            else {
                val ms = parseLooseDateMs(text)
                if (ms != null) ms / 1000.0 else text.toDoubleOrNull()?.takeIf { it.isFinite() && text.none { c -> c.isLetter() } }
            }
        }
        else -> null
    }

    private val urlHostRegex = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*://([^/?#]+)""")
    private val urlPathRegex = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*://[^/?#]*""")

    /** Go `url.Parse(raw).Hostname()` approximation (userinfo stripped, IPv6 brackets removed). */
    fun hostnameOf(rawUrl: String): String {
        val authority = urlHostRegex.find(rawUrl.trim())?.groupValues?.get(1) ?: return ""
        val hostPort = authority.substringAfterLast('@')
        return if (hostPort.startsWith("[")) hostPort.substringBefore("]").removePrefix("[").removeSuffix("]")
        else hostPort.substringBefore(':')
    }

    /** Path component used by dispatch asset checks (query/fragment stripped). */
    fun urlPathOf(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (urlPathRegex.containsMatchIn(trimmed)) {
            val rest = urlPathRegex.replaceFirst(trimmed, "")
            if (rest.isEmpty() || rest[0] !in "/?#") return ""
            return rest.substringBefore('?').substringBefore('#')
        }
        if (trimmed.contains("://")) return null
        return trimmed.substringBefore('?').substringBefore('#')
    }

    /** Go `url.QueryEscape`. */
    fun queryEscape(value: String): String {
        val out = StringBuilder()
        val hex = "0123456789ABCDEF"
        for (b in value.encodeToByteArray()) {
            val v = b.toInt() and 0xFF
            val c = v.toChar()
            when {
                c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '_' || c == '.' || c == '~' -> out.append(c)
                c == ' ' -> out.append('+')
                else -> { out.append('%'); out.append(hex[v ushr 4]); out.append(hex[v and 0x0F]) }
            }
        }
        return out.toString()
    }

    fun isTransientTransportEof(error: Throwable?): Boolean {
        var current = error
        var depth = 0
        while (current != null && depth < 8) {
            if (current is EOFException) return true
            if (current is IOException) {
                val msg = current.message?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (msg == "unexpected end of file from server" || msg.contains("unexpected end of file") ||
                    msg == "unexpected eof" || msg.contains("unexpected eof")
                ) return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    fun addCookiesFromHeaders(jar: CookieJar, rawUrl: String, headers: Map<String, List<String>>) {
        for ((name, values) in headers) {
            if (!name.equals("Set-Cookie", true)) continue
            for (value in values) {
                try { jar.store(rawUrl, value) } catch (_: IllegalArgumentException) { /* Ignore malformed Set-Cookie like Go. */ }
            }
        }
    }

    /** Go `CookieJar.MergeBodyCookies`: body `cookies: { name: { value, domain, path, expires } }`. */
    fun mergeBodyCookies(jar: CookieJar, rawUrl: String, bodyCookies: Any?) {
        val dict = bodyCookies as? Map<*, *> ?: return
        if (dict.isEmpty()) return
        val fallbackHost = hostnameOf(rawUrl)
        for ((rawName, rawEntry) in dict) {
            val cname = rawName as? String ?: continue
            if (cname.isEmpty()) continue
            val cdata = rawEntry as? Map<*, *> ?: continue
            val cvalue = cdata["value"] as? String ?: continue
            if (cvalue.isEmpty()) continue
            var cdomain = stringField(cdata, "domain").trim()
            if (cdomain.isEmpty()) cdomain = fallbackHost
            var cpath = stringField(cdata, "path").trim()
            if (cpath.isEmpty()) cpath = "/"
            val expSeconds = parseCookieTime(cdata["expires"])
            val domain = cdomain.removePrefix(".").lowercase(Locale.ROOT)
            if (domain.isEmpty()) continue
            val cookie = CookieJar.Cookie(
                name = cname,
                value = cvalue,
                domain = domain,
                path = cpath,
                hostOnly = false,
                secure = true,
                expiresAtMs = expSeconds?.let { (it * 1000.0).toLong() },
            )
            try {
                jar.importCookies(listOf(cookie))
            } catch (_: IllegalArgumentException) {
                // Skip cookies the shared CookieJar rejects instead of failing the login.
            }
        }
    }

    /** Go `ampapi.DefaultRetryDelay` in milliseconds. */
    fun defaultRetryDelayMs(retryAfterHeader: String?, nowMs: Long): Long {
        val raw = retryAfterHeader?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            val seconds = raw.toLongOrNull()
            if (seconds != null && seconds >= 0) {
                if (seconds <= Long.MAX_VALUE / 1000) return seconds * 1000L else return Long.MAX_VALUE
            }
            val at = parseHttpDateMs(raw)
            if (at != null) return maxOf(0L, at - nowMs)
        }
        return 1000L + kotlin.random.Random.nextLong(250L)
    }

    /** Go `strconv.ParseUint(strings.TrimSpace(s), 10, 64)` for DSIDs. */
    fun parseDsid(raw: String, original: String, error: Throwable? = null): ULong {
        val s = raw.trim()
        val parsed = if (s.isNotEmpty() && s.all { it in '0'..'9' }) s.toULongOrNull() else null
        return parsed ?: throw WindowsAuthException("auth: invalid session dsid \"$original\": ${error?.message ?: "invalid syntax"}", cause = error)
    }

    suspend fun doHttpOnce(
        http: AmHttpClient,
        method: String,
        rawUrl: String,
        headers: Map<String, String>,
        body: ByteArray?,
        followRedirects: Boolean = true,
    ): WindowsHttpResponse {
        val upper = method.uppercase(Locale.ROOT)
        val rateLimitRetry = currentCoroutineContext()[SignInRateLimitRetry]
        var rateLimitAttempt = 0
        val hasExplicitCookie = headers.keys.any { it.equals("Cookie", ignoreCase = true) }
        while (true) {
            val req = AmRequest(
                method = upper,
                url = rawUrl,
                headers = headers,
                body = body?.takeIf { it.isNotEmpty() },
                options = RequestOptions(
                    followRedirects = followRedirects,
                    timeoutMs = 30_000L,
                    connectTimeoutMs = 15_000L,
                    sign = false,
                    // Preserve caller-supplied Cookie headers (e.g. Store session cookies) so
                    // HttpUrlConnectionClient does not strip them while keeping Jar off otherwise.
                    includeCookies = hasExplicitCookie,
                    redactLogs = true,
                ),
            )
            val response = http.execute(req)
            val result = try {
                WindowsHttpResponse(response.statusCode, response.headers, response.readAllBytes())
            } finally {
                response.close()
            }
            if (result.status != 429 || rateLimitRetry == null || rateLimitAttempt >= rateLimitRetry.maxRetries || !currentCoroutineContext().isActive) {
                return result
            }
            rateLimitAttempt++
            val waitMs = rateLimitRetry.retryDelayMs(rateLimitAttempt, result.header("Retry-After"))
            rateLimitSignInLog.fine("event=rate_limit_retry attempt=$rateLimitAttempt/${rateLimitRetry.maxRetries} delay_ms=$waitMs")
            rateLimitRetry.delayFn(waitMs)
        }
    }

    /** Go `doHTTP`: retries a body-less GET once on transient transport EOF (mirrors doHTTP/doSessionHTTP). */
    suspend fun doHttp(
        http: AmHttpClient,
        method: String,
        rawUrl: String,
        headers: Map<String, String>,
        body: ByteArray?,
        followRedirects: Boolean = true,
    ): WindowsHttpResponse {
        val maxAttempts = if (method.equals("GET", true) && (body == null || body.isEmpty())) 2 else 1
        var attempt = 0
        while (true) {
            try {
                return doHttpOnce(http, method, rawUrl, headers, body, followRedirects)
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                val retry = attempt + 1 < maxAttempts && isTransientTransportEof(e) && currentCoroutineContext().isActive
                if (!retry) throw e
                if (http is IdleConnectionCloser) {
                    try { http.closeIdleConnections() } catch (_: Exception) { /* best effort, as in Go */ }
                }
                if (!currentCoroutineContext().isActive) throw e
                attempt++
            }
        }
    }

    fun transportMessage(e: Throwable): String = when (e) {
        is AmHttpException -> e.message ?: "HTTP transport failed"
        else -> e.message ?: e.javaClass.simpleName
    }
}

// ---- Client environment and identity helpers (Go profile.go / fairplay/identity.go) ----

data class ClientEnvironment(val userAgent: String, val clientInfo: String, val appName: String)

/** Go `clientEnvironmentFor(platformName)`. */
fun clientEnvironmentFor(platformName: String): ClientEnvironment = when (platformName.trim().lowercase(Locale.ROOT)) {
    "iphone" -> ClientEnvironment(
        userAgent = "akd/1.0",
        clientInfo = "<iPhone15,2> <iPhone OS;17.4;21E219> <com.apple.AuthKit/1 (com.apple.akd/1.0)>",
        appName = "akd",
    )
    "windows" -> ClientEnvironment(
        userAgent = "iCloud/7.4",
        clientInfo = "<PC> <Windows;6.2(0,0);9200> <com.apple.AuthKitWin/1 (com.apple.iCloud/1)>",
        appName = "Setup",
    )
    "android" -> ClientEnvironment(
        userAgent = "AppleMusic/4.9.6",
        clientInfo = "<Pixel 8> <Android;14;UQ1A.240205.004> <com.apple.AuthKit/1 (com.apple.android.music/4.9.6)>",
        appName = "Music",
    )
    else -> ClientEnvironment(
        userAgent = "akd/1.0",
        clientInfo = "<MacBookPro18,3> <macOS;13.1;22C65> <com.apple.AuthKit/1 (com.apple.akd/1.0)>",
        appName = "akd",
    )
}

data class AndroidDeviceModel(val model: String, val osVersion: String, val build: String, val dt: String)

val androidDeviceModels: List<AndroidDeviceModel> = listOf(
    AndroidDeviceModel("Pixel 7", "13", "TQ3A.230805.001", "66"),
    AndroidDeviceModel("Pixel 8", "14", "UQ1A.240205.004", "66"),
    AndroidDeviceModel("Pixel 8 Pro", "14", "UQ1A.240205.004", "66"),
    AndroidDeviceModel("SM-S918B", "14", "UP1A.231005.007", "66"),
    AndroidDeviceModel("SM-G991B", "13", "TP1A.220624.014", "66"),
    AndroidDeviceModel("22081212C", "13", "TP1A.220624.014", "66"),
    AndroidDeviceModel("V2134A", "13", "TP1A.220624.014", "66"),
    AndroidDeviceModel("SM-A536B", "14", "UP1A.231005.007", "66"),
    AndroidDeviceModel("moto g84 5G", "14", "U1SMS34.102-13-6", "66"),
    AndroidDeviceModel("CPH2451", "13", "TP1A.220905.001", "66"),
)

private const val ANDROID_UA_SALT = "hiro:ua-model:v1:"
private val androidUaDtRegex = Regex("""^(Music/\S+\s+Android/.*)\(dt:(\d+)\)$""")

/** Go `fairplay.NormalizeAndroidUserAgent`: rewrites non-(dt:66) legacy persisted Android UAs. */
fun normalizeAndroidUserAgent(ua: String): String {
    val trimmed = ua.trim()
    if (trimmed.isEmpty()) return ua
    val match = androidUaDtRegex.matchEntire(trimmed) ?: return trimmed
    val rest = match.groupValues[1]
    val dt = match.groupValues[2]
    if (dt == "66") return trimmed
    return "${rest}(dt:66)"
}

/** Go `fairplay.AndroidDeviceModelFor`: deterministic model selection (big-endian SHA-1 mod count). */
fun androidDeviceModelFor(androidId: String): AndroidDeviceModel {
    val sum = AmCrypto.sha1((ANDROID_UA_SALT + androidId).encodeToByteArray())
    var mod = 0
    for (b in sum) mod = ((mod * 256) + (b.toInt() and 0xFF)) % androidDeviceModels.size
    return androidDeviceModels[mod]
}

/** Go `fairplay.AndroidUserAgent`. */
fun androidUserAgent(androidId: String): String {
    val m = androidDeviceModelFor(androidId)
    return "Music/6.0 Android/${m.osVersion} model/${m.model} build/${m.build} (dt:${m.dt})"
}

/** Go `fairplay.StoreGUIDFromAndroidID`: 12-char uppercase hex. */
fun storeGUIDFromAndroidID(androidId: String): String =
    AccountAesUtil.encodeHex(AmCrypto.sha1(("hiro:store-guid:v1:" + androidId).encodeToByteArray())).substring(0, 12).uppercase(Locale.ROOT)

/** Go `fairplay.DeviceIDFromAndroidID`: 36-char UUID-shaped identifier. */
fun deviceIDFromAndroidID(androidId: String): String {
    val hex = AccountAesUtil.encodeHex(AmCrypto.sha1(("hiro:device-id:v1:" + androidId).encodeToByteArray())).substring(0, 32)
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20, 32)}"
}

/** Go `fairplay.MachineID18FromGUID`: 18-byte machine ID from the 36-hex first GUID segment. */
fun machineId18FromGUID(guid: String): ByteArray {
    val trimmed = guid.trim()
    if (trimmed.isEmpty()) throw IllegalArgumentException("sbsync: guid must be non-empty")
    val first = trimmed.substringBefore('.')
    if (first.length != 36) throw IllegalArgumentException("sbsync: guid first segment must be 36 hex chars, got ${first.length}")
    val raw = try {
        AmEncoding.fromHex(first)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("sbsync: invalid hex in guid first segment: ${e.message}", e)
    }
    if (raw.size != 18) throw IllegalArgumentException("sbsync: machine_id18 must be 18 bytes, got ${raw.size}")
    return raw
}

/** Go `randomUUIDv4Upper`. */
fun randomUUIDv4Upper(): String {
    val b = AmCrypto.secureRandomBytes(16)
    b[6] = ((b[6].toInt() and 0x0f) or 0x40).toByte()
    b[8] = ((b[8].toInt() and 0x3f) or 0x80).toByte()
    val hex = AccountAesUtil.encodeHex(b).uppercase(Locale.ROOT)
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20, 32)}"
}
