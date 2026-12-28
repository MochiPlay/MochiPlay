package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amSynchronized
import dev.mochiplay.applemusic.internal.http.createDefaultAmHttpClient
import kotlin.concurrent.Volatile
import dev.mochiplay.applemusic.internal.platform.AmBigInt
import dev.mochiplay.applemusic.internal.platform.amBigIntFromHex
import dev.mochiplay.applemusic.internal.platform.amBigIntModPow
import dev.mochiplay.applemusic.internal.platform.amBigIntPositive
import dev.mochiplay.applemusic.internal.platform.amBigIntToFixed
import dev.mochiplay.applemusic.internal.platform.amBigIntOf

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.CookieJar
import dev.mochiplay.applemusic.internal.plist.PlistCodec
import dev.mochiplay.applemusic.internal.plist.PlistValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// ---- Windows client constants (Go windows_session.go / profile.go) ----

const val windowsBagURL: String = "https://init.itunes.apple.com/bag.xml?ix=6&os=windows"
const val windowsClientApplication: String = "com.apple.AMPLibraryAgent"
const val windowsAMDSyncURL: String = "https://auth.itunes.apple.com/auth/v1/otp/1.5/sync"
const val windowsUserAgent: String =
    "AMPLibraryAgent/1.7 (Windows 10.0.26300 x64; x64) Chromium/158.0.4370.45 build/156 (dt:2)"
const val windowsSAPDeviceType: UInt = 1u
const val windowsSAPPlatform: String = "windows"
const val windowsDefaultTZ: String = "28800"

const val windowsVerifyAutomatic: String = "automatic"
const val windowsVerifyTrustedDevice: String = "trusted_device"
const val windowsVerifySMS: String = "sms"

const val xcodeAppInfo: String = "com.apple.gs.xcode.auth"
const val xcodeUserAgent: String = "Xcode"
const val xcodeVersion: String = "27.2 (27B52)"

const val defaultPlayDispatchURL: String = "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/subPlaybackDispatch"
const val defaultPlayFPSURL: String = "https://play.itunes.apple.com/WebObjects/MZPlay.woa/music/fps"
const val WINDOWS_GSA_LOOKUP_URL: String = "https://gsa.apple.com/grandslam/GsService2/lookup"

val anisetteKeys: List<String> = listOf(
    "X-Apple-I-MD",
    "X-Apple-I-MD-M",
    "X-Apple-I-MD-LU",
    "X-Apple-I-MD-RINFO",
    "X-Mme-Device-Id",
    "X-MMe-Client-Info",
)
val cpdKeys: List<String> = anisetteKeys + listOf("X-Apple-I-Client-Time", "X-Apple-I-TimeZone", "X-Apple-Locale")
val windowsStoreAnisetteKeys: List<String> = listOf("X-Apple-I-MD", "X-Apple-I-MD-M", "X-Apple-I-MD-RINFO")
val windowsFastAnisetteKeys: List<String> = windowsStoreAnisetteKeys + listOf(
    "X-Apple-I-MD-LU",
    "X-Apple-I-Client-Time",
    "X-Apple-I-TimeZone",
    "X-Apple-Locale",
)
val windowsAuthAnisetteKeys: List<String> = windowsFastAnisetteKeys + listOf("X-Mme-Device-Id", "X-MMe-Client-Info")

// ---- Public data carriers ----

/** Go `trustedPhoneNumber`. */
data class TrustedPhoneNumber(val id: Int, val number: String)

/** Go `windowsTwoFactorChallenge` (thrown when GrandSlam requires interactive 2FA and no callback was provided). */
class WindowsTwoFactorChallenge(
    val channel: String,
    val alreadySent: Boolean,
    val adsid: String,
    val status: Map<String, Any?>?,
    val session: Map<String, Any?>,
    val urls: Map<String, String>,
    val trustedPhones: List<TrustedPhoneNumber> = emptyList(),
) : RuntimeException("auth: windows two-factor verification required ($channel)")

/** Go `windowsGSALoginResult`. */
data class WindowsGSALoginResult(
    val session: Map<String, Any?>,
    val adsid: String,
    val dsid: String,
    val pet: String,
) {
    override fun toString(): String = "WindowsGSALoginResult(adsid=$adsid, dsid=$dsid, pet=<redacted>)"
}

/** Go `windowsSessionBundle`. */
data class WindowsSessionBundle(
    val windowsProfile: WindowsAdiProfile,
    val storeProfile: WindowsAdiProfile,
    val storeClient: WindowsStoreRuntime,
    val storeSession: WindowsStoreSession,
    val gsa: WindowsGSALoginResult,
)

/** Go `windowsPETLoginOptions` return values: `(client, session)`. */
data class WindowsPETLoginResult(val storeClient: WindowsStoreRuntime, val storeSession: WindowsStoreSession)

/** Go `windowsPlaybackLease`. */
data class WindowsPlaybackLease(
    val guid: String,
    val active: Boolean,
    val startedAtMs: Long,
    val renewedAtMs: Long,
    val durationSeconds: Int,
    val expiresAtMs: Long,
    val offlineSlotAvailable: Boolean? = null,
    val renewCount: Int = 0,
    val subKeyBag: ByteArray? = null,
    val lastDocument: Map<String, Any?> = emptyMap(),
)

/** Go `windowsPlaybackContext`. */
data class WindowsPlaybackContext(
    val guid: String,
    val adamID: String,
    val lease: WindowsPlaybackLease? = null,
    val hlsPlaylistURL: String = "",
    val keyServerURL: String = "",
    val keyCertURL: String = "",
    val playlistText: String = "",
    val hlsFormat: String = "",
    val keyURIs: List<String> = emptyList(),
    val playbackSessionID: String = "",
    val leaseDocument: Map<String, Any?>? = null,
    val dispatchDocument: Map<String, Any?>? = null,
)

/** Go `requestWindowsFPSLicense` reply tuple `(status, reply, header)`. */
data class WindowsFPSLicenseResult(
    val status: Int,
    val reply: Map<String, Any?>,
    val headers: Map<String, List<String>>,
)

// ---- Profile validation and header construction ----

/** Go `validateWindowsProfile`: requires a GrandSlam profile with a 208-byte secondary block. */
fun validateWindowsProfile(profile: WindowsAdiProfile?) {
    if (profile == null) throw WindowsAuthException("auth: Windows GrandSlam auth requires a non-nil device profile")
    if (profile.profileKind != ADI_PROFILE_GRANDSLAM_KIND) {
        throw WindowsAuthException(
            "auth: Windows GrandSlam auth requires a GrandSlam device profile, got 0x${profile.profileKind.toString(16)}",
        )
    }
    if (profile.secondaryLength != ADI_WINDOWS_SECONDARY_SIZE) {
        throw WindowsAuthException(
            "auth: Windows GrandSlam auth requires a ${ADI_WINDOWS_SECONDARY_SIZE}B secondary profile, got ${profile.secondaryLength}B",
        )
    }
}

/**
 * Go `buildWindowsStoreHeaders`: fresh Windows GrandSlam anisette headers (X-Apple-I-MD*) to overlay
 * on Store/Play requests. [nowMs] null uses the current clock.
 */
fun buildWindowsStoreHeaders(
    profile: WindowsAdiProfile?,
    nowMs: Long? = null,
    includeFullAnisette: Boolean = false,
    tzOffset: String = "",
    acceptLanguage: String = "",
): Map<String, String> {
    validateWindowsProfile(profile)
    val p = profile!!
    val now = nowMs ?: nowMillis()
    val full = p.anisetteHeaders(now.floorDiv(1000L))
    val keys = if (includeFullAnisette) windowsAuthAnisetteKeys else windowsStoreAnisetteKeys
    val out = LinkedHashMap<String, String>()
    for (k in keys) {
        val v = full[k]
        if (!v.isNullOrEmpty()) out[k] = v
    }
    if (tzOffset.isNotEmpty()) out["X-Apple-Tz"] = tzOffset
    if (acceptLanguage.isNotEmpty()) out["Accept-Language"] = acceptLanguage
    return out
}

/** Go `lookupGSAURLs`: fetches the GrandSlam URL bag dictionary once. */
suspend fun lookupGSAURLs(
    http: AmHttpClient?,
    extraHeaders: Map<String, String> = emptyMap(),
): Map<String, String> {
    val client = http ?: createDefaultAmHttpClient()
    val headers = LinkedHashMap<String, String>()
    headers.putAll(extraHeaders)
    if (!headers.containsKey("User-Agent")) {
        val env = clientEnvironmentFor("windows")
        headers["User-Agent"] = env.userAgent
        if (!headers.containsKey("X-MMe-Client-Info")) headers["X-MMe-Client-Info"] = env.clientInfo
        if (!headers.containsKey("X-Apple-Client-App-Name")) headers["X-Apple-Client-App-Name"] = env.appName
    }
    if (!headers.containsKey("Accept")) headers["Accept"] = "*/*"
    val resp = try {
        WindowsSupport.doHttp(client, "GET", WINDOWS_GSA_LOOKUP_URL, headers, null)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw WindowsAuthException("auth: GrandSlam URL bag lookup: ${WindowsSupport.transportMessage(e)}", cause = e)
    }
    if (resp.status != 200) {
        throw WindowsAuthException("auth: GrandSlam URL bag lookup failed (HTTP ${resp.status})", httpStatus = resp.status)
    }
    val doc = try {
        WindowsSupport.decodePlistOrJSON(resp.body)
    } catch (e: Exception) {
        throw WindowsAuthException("auth: decode GrandSlam URL bag: ${e.message}", cause = e)
    }
    val rawUrls = doc["urls"] as? Map<*, *>
    if (rawUrls == null || rawUrls.isEmpty()) throw WindowsAuthException("auth: GrandSlam URL bag has no urls table")
    val out = LinkedHashMap<String, String>()
    for ((k, v) in rawUrls) {
        if (k is String && v is String) out[k] = v
    }
    return out
}

// ---- SRP-6a (RFC 5054 2048-bit) ----

private const val SRP_GROUP_PRIME_HEX =
    "AC6BDB41324A9A9BF166DE5E1389582FAF72B6651987EE07FC3192943DB56050A37329CBB4A099ED8193E0757767A1" +
        "3DD52312AB4B03310DCD7F48A9DA04FD50E8083969EDB767B0CF6095179A163AB3661A05FBD5FAAAE82918A9962F0B" +
        "93B855F97993EC975EEAA80D740ADBF4FF747359D041D5C33EA71D281E446B14773BCA97B43A23FB801676BD207A43" +
        "6C6481F1D2B9078717461A5B9D32E688F87748544523B524B0D57D5EA77A2775D2ECFA032CFBDBF52FB37861602790" +
        "04E57AE6AF874E7303CE53299CCC041C7BC308D82A5698F3A8D0C38271AE35F8E9DBFBB694B5C803D89F7AE435DE23" +
        "6D525F54759B65E372FCD68EF20FA7111F9E4AFF73"

val srpGroupPrime: AmBigInt = amBigIntFromHex(SRP_GROUP_PRIME_HEX)
val srpGenerator: AmBigInt = amBigIntOf(2)

/** Go `srpEncodeBigInt`: unsigned big-endian magnitude, zero encodes as a single 0 byte. */
fun srpEncodeBigInt(v: AmBigInt): ByteArray {
    if (v.signum() == 0) return byteArrayOf(0)
    val raw = v.toByteArray()
    if (raw.size > 1 && raw[0].toInt() == 0) return raw.copyOfRange(1, raw.size)
    return raw
}

/** Go `sha256Concat`. */
fun sha256Concat(vararg parts: ByteArray): ByteArray {
    val digest = AmCrypto.sha256Digest()
    for (p in parts) digest.update(p)
    return digest.digest()
}

/** Go `srpPasswordKey`: SHA-256(password) (raw or lowercase hex) -> PBKDF2-HMAC-SHA256, 32 bytes. */
fun srpPasswordKey(password: String, salt: ByteArray, iterations: Int, hexPassword: Boolean): ByteArray {
    if (password.isEmpty() || password.length > 4096 || salt.isEmpty() || salt.size > 1024) {
        throw IllegalArgumentException("auth: invalid SRP password derivation input")
    }
    if (iterations <= 0 || iterations > 1_000_000) {
        throw IllegalArgumentException("auth: invalid SRP password derivation iterations")
    }
    val hashed = AmCrypto.sha256(password.encodeToByteArray())
    val pwd = if (hexPassword) AccountAesUtil.encodeHex(hashed).encodeToByteArray() else hashed
    return AmCrypto.pbkdf2HmacSha256(pwd, salt, iterations, 32)
}

/** Go `srpClient`. */
class WindowsSRPClient(secret: ByteArray? = null) {
    private val secret: ByteArray
    private val a: AmBigInt
    val pub: AmBigInt

    init {
        val s = if (secret == null || secret.isEmpty()) AmCrypto.secureRandomBytes(32) else secret.copyOf()
        if (s.size > 32) throw IllegalArgumentException("auth: SRP ephemeral must be at most 32 bytes")
        val ephemeral = amBigIntPositive(s)
        if (ephemeral.signum() == 0) throw IllegalArgumentException("auth: invalid SRP ephemeral")
        this.secret = s
        this.a = ephemeral
        this.pub = amBigIntModPow(srpGenerator, ephemeral, srpGroupPrime)
    }

    fun publicBytes(): ByteArray = srpEncodeBigInt(pub)

    data class Proof(val clientProof: ByteArray, val serverProof: ByteArray, val sessionKey: ByteArray)

    fun computeProof(
        serverPublic: ByteArray,
        salt: ByteArray,
        iterations: Int,
        username: String,
        password: String,
        protocol: String,
    ): Proof {
        if (protocol != "s2k" && protocol != "s2k_fo") {
            throw IllegalArgumentException("auth: unsupported SRP protocol \"$protocol\"")
        }
        val b = amBigIntPositive(serverPublic)
        if (b.mod(srpGroupPrime).signum() == 0) throw IllegalArgumentException("auth: invalid SRP server public key")
        val encClient = srpEncodeBigInt(pub)
        val encServer = srpEncodeBigInt(b)
        val encMod = srpEncodeBigInt(srpGroupPrime)
        val paddedGen = ByteArray(encMod.size)
        paddedGen[paddedGen.size - 1] = 2

        val u = amBigIntPositive(sha256Concat(encClient, encServer))
        if (u.signum() == 0) throw IllegalArgumentException("auth: invalid SRP scrambling parameter")
        val k = amBigIntPositive(sha256Concat(encMod, paddedGen))

        val derived = srpPasswordKey(password, salt, iterations, protocol == "s2k_fo")
        val passHash = sha256Concat(":".encodeToByteArray(), derived)
        val x = amBigIntPositive(sha256Concat(salt, passHash))

        val v = amBigIntModPow(srpGenerator, x, srpGroupPrime)
        val kv = k.multiply(v)
        var base = b.subtract(kv)
        base = base.mod(srpGroupPrime)
        if (base.signum() < 0) base = base.add(srpGroupPrime)
        val exp = a.add(u.multiply(x))
        val premaster = amBigIntModPow(base, exp, srpGroupPrime)
        val sessionKey = sha256Concat(srpEncodeBigInt(premaster))

        val groupHash = sha256Concat(encMod)
        val genHash = sha256Concat(paddedGen)
        val mixed = ByteArray(groupHash.size) { i -> (groupHash[i].toInt() xor genHash[i].toInt()).toByte() }
        val userHash = sha256Concat(username.encodeToByteArray())
        val clientProof = sha256Concat(mixed, userHash, salt, encClient, encServer, sessionKey)
        val serverProof = sha256Concat(encClient, clientProof, sessionKey)
        return Proof(clientProof, serverProof, sessionKey)
    }
}

/** Go `newSRPClient`. */
fun newSRPClient(secret: ByteArray? = null): WindowsSRPClient = WindowsSRPClient(secret)

// ---- GrandSlam session blob ----

fun hmacSHA256Bytes(key: ByteArray, msg: ByteArray): ByteArray = AmCrypto.hmacSha256(key, msg)

/** Go `decryptGSASessionBlob`: HMAC-derived key/IV, AES-128-CBC with strict PKCS7 padding. */
fun decryptGSASessionBlob(blob: ByteArray, sessionKey: ByteArray): ByteArray {
    if (blob.isEmpty() || blob.size % 16 != 0) {
        throw IllegalArgumentException("auth: invalid encrypted session blob length")
    }
    val cipherKey = hmacSHA256Bytes(sessionKey, "extra data key:".encodeToByteArray())
    val iv = hmacSHA256Bytes(sessionKey, "extra data iv:".encodeToByteArray()).copyOfRange(0, 16)
    val padded = AmCrypto.aesCbcDecrypt(cipherKey, iv, blob, pkcs7Padding = false)
    val pad = padded[padded.size - 1].toInt() and 0xFF
    if (pad < 1 || pad > 16 || pad > padded.size) throw IllegalArgumentException("auth: invalid session blob PKCS7 padding")
    for (i in padded.size - pad until padded.size) {
        if ((padded[i].toInt() and 0xFF) != pad) throw IllegalArgumentException("auth: invalid session blob PKCS7 padding")
    }
    return padded.copyOfRange(0, padded.size - pad)
}

/** Go `parseGSASessionPlist`: accepts a bare `<dict>` or a complete XML plist and returns a Go-like map. */
fun parseGSASessionPlist(clear: ByteArray): Map<String, Any?> {
    val trimmed = WindowsSupport.bytesTrimLeftSpace(clear)
    val xml: ByteArray
    if (trimmed.size >= 6 && trimmed.copyOfRange(0, 6).decodeToString() == "<dict>") {
        val prefix = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><plist version=\"1.0\">".encodeToByteArray()
        val suffix = "</plist>".encodeToByteArray()
        xml = ByteArray(prefix.size + clear.size + suffix.size).also {
            prefix.copyInto(it, 0)
            clear.copyInto(it, prefix.size)
            suffix.copyInto(it, prefix.size + clear.size)
        }
    } else {
        xml = clear
    }
    val value = PlistCodec.decodeXml(xml)
    val dict = value as? PlistValue.Dict ?: throw IllegalArgumentException("auth: GrandSlam session plist root is not a dictionary")
    return dict.toAnyMap()
}

@Suppress("UNCHECKED_CAST")
private fun asStringMap(value: Any?): Map<String, Any?>? = value as? Map<String, Any?>

private fun stringKeyMap(value: Map<*, *>): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    for ((k, v) in value) if (k is String) out[k] = v
    return out
}

// ---- GrandSlam client ----

/** Go `gsaClientData` (the `cpd` dictionary attached to each GrandSlam request). */
fun gsaClientData(headers: Map<String, String>): Map<String, Any?> {
    val data = LinkedHashMap<String, Any?>()
    data["bootstrap"] = true
    data["icscrec"] = true
    data["pbe"] = false
    data["prkgen"] = true
    data["svct"] = "iCloud"
    for (k in cpdKeys) data[k] = headers[k]
    val serial = headers["X-Apple-I-SRL-NO"]
    if (!serial.isNullOrEmpty()) data["X-Apple-I-SRL-NO"] = serial
    return data
}

/** Go `checkGSAStatus`. */
fun checkGSAStatus(resp: Map<String, Any?>) {
    val st = asStringMap(resp["Status"]) ?: return
    val ec = WindowsSupport.cleanCode(st["ec"])
    if (ec.isNotEmpty() && ec != "0") {
        val em = WindowsSupport.stringField(st, "em").trim()
        if (em.isNotEmpty()) throw WindowsAuthException("auth: GrandSlam authentication rejected (code $ec: $em)")
        throw WindowsAuthException("auth: GrandSlam authentication rejected (code $ec)")
    }
}

internal fun gsaIntField(m: Map<String, Any?>?, key: String): Int? = WindowsSupport.gsaIntField(m, key)

/** Go `trustedDeviceCodeAlreadySent`. */
fun trustedDeviceCodeAlreadySent(resp: Map<String, Any?>, session: Map<String, Any?>): Boolean {
    val status = asStringMap(resp["Status"])
    if (WindowsSupport.stringField(status, "au").isNotEmpty()) return false
    val sessStatus = gsaIntField(session, "status-code") ?: 0
    val hsc = gsaIntField(status, "hsc") ?: 0
    return sessStatus == 409 || ((sessStatus == 0 || sessStatus == 200) && hsc == 409)
}

/** Go `gsaPETFromSession`: PET from `t["com.apple.gs.idms.pet"]["token"]`. */
fun gsaPETFromSession(session: Map<String, Any?>): String {
    val tokens = asStringMap(session["t"])
    val petEntry = asStringMap(tokens?.get("com.apple.gs.idms.pet"))
    return WindowsSupport.stringField(petEntry, "token").trim()
}

/** Go `gsaTwoFactorState`: "sms", "two-factor", or "authenticated"; otherwise throws. */
fun gsaTwoFactorState(resp: Map<String, Any?>, session: Map<String, Any?>): String {
    val status = asStringMap(resp["Status"])
    val mode = WindowsSupport.stringField(status, "au")
    if (mode == "secondaryAuth") return "sms"
    val sessStatus = gsaIntField(session, "status-code") ?: 0
    val hsc = gsaIntField(status, "hsc") ?: 0
    if (mode == "trustedDeviceSecondaryAuth" || sessStatus == 409 || ((sessStatus == 0 || sessStatus == 200) && hsc == 409)) {
        return "two-factor"
    }
    if (sessStatus != 0 && sessStatus != 200) {
        throw WindowsAuthException("auth: GrandSlam session rejected (status $sessStatus)")
    }
    if (gsaPETFromSession(session).isEmpty()) {
        throw WindowsAuthException("auth: GrandSlam session did not return a usable PET token")
    }
    return "authenticated"
}

/** Go `gsaIdentityToken`: base64(adsid + ":" + GsIdmsToken). */
fun gsaIdentityToken(session: Map<String, Any?>): String {
    val adsid = WindowsSupport.stringField(session, "adsid")
    val token = WindowsSupport.stringField(session, "GsIdmsToken")
    return AccountAesUtil.encodeBase64((adsid + ":" + token).encodeToByteArray())
}

/** Go `trustedDeviceHeaders`. */
fun trustedDeviceHeaders(base: Map<String, String>, identityToken: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    var hasXcodeVer = false
    for ((k, v) in base) {
        out[k] = v
        if (k.equals("x-xcode-version", true)) hasXcodeVer = true
    }
    out["X-Apple-Identity-Token"] = identityToken
    out["X-Apple-App-Info"] = xcodeAppInfo
    out["User-Agent"] = xcodeUserAgent
    if (!hasXcodeVer) out["X-Xcode-Version"] = xcodeVersion
    out["Accept"] = "text/x-xml-plist"
    return out
}

/**
 * Go `windowsGrandSlamClient`: GrandSlam SRP-6a and 2FA authentication with a Windows
 * platform=2 Anisette [WindowsAdiProfile] and pluggable HTTP transport.
 */
class WindowsGrandSlamClient(
    http: AmHttpClient?,
    profile: WindowsAdiProfile,
    urls: Map<String, String> = emptyMap(),
    nowMsFn: (() -> Long)? = null,
) {
    val http: AmHttpClient = http ?: createDefaultAmHttpClient()
    val profile: WindowsAdiProfile = profile
    private val nowMsFn = nowMsFn

    @Volatile
    private var urls: Map<String, String> = LinkedHashMap(urls)
    private val flightLock = AmLock()
    private var lookupFlight: CompletableDeferred<Map<String, String>>? = null
    private val fetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        validateWindowsProfile(profile)
    }

    private fun nowMs(): Long = nowMsFn?.invoke() ?: nowMillis()

    fun urlFor(key: String): String = urls[key] ?: ""

    fun urlsSnapshot(): Map<String, String> = LinkedHashMap(urls)

    fun hasURLs(): Boolean = urls.isNotEmpty()

    /** Fresh Windows GrandSlam authentication headers for the current clock instant. */
    suspend fun headers(): Map<String, String> {
        val nowMs = nowMs()
        val anisette = profile.anisetteHeaders(nowMs.floorDiv(1000L)).toMutableMap()
        if (anisette["X-Apple-Locale"].isNullOrEmpty()) anisette["X-Apple-Locale"] = "en_US"
        if (anisette["X-Apple-I-TimeZone"].isNullOrEmpty()) anisette["X-Apple-I-TimeZone"] = "UTC"
        anisette["X-Apple-I-Client-Time"] = WindowsSupport.formatIsoUtc(nowMs)
        val missing = anisetteKeys.filter { anisette[it].isNullOrEmpty() }
        if (missing.isNotEmpty()) {
            throw WindowsAuthException("auth: missing fresh anisette headers: ${missing.joinToString(", ")}")
        }
        anisette["Content-Type"] = "text/x-xml-plist"
        anisette["Accept"] = "*/*"
        if (anisette["User-Agent"].isNullOrEmpty()) anisette["User-Agent"] = clientEnvironmentFor("windows").userAgent
        return anisette
    }

    /** Fetches the GrandSlam URL bag, coalescing concurrent lookups into one request and returning a copy. */
    suspend fun lookup(): Map<String, String> {
        val deferred: CompletableDeferred<Map<String, String>> = amSynchronized(flightLock) {
            val existing = lookupFlight
            if (existing != null && !existing.isCompleted) {
                existing
            } else {
                val created = CompletableDeferred<Map<String, String>>()
                lookupFlight = created
                fetchScope.launch {
                    try {
                        val headers = headers()
                        val fetched = lookupGSAURLs(http, headers)
                        urls = LinkedHashMap(fetched)
                        created.complete(fetched)
                    } catch (e: CancellationException) {
                        created.completeExceptionally(e)
                        throw e
                    } catch (t: Throwable) {
                        created.completeExceptionally(t)
                    } finally {
                        amSynchronized(flightLock) { if (lookupFlight === created) lookupFlight = null }
                    }
                }
                created
            }
        }
        return LinkedHashMap(deferred.await())
    }

    private suspend fun postGSA(targetURL: String, req: Map<String, Any?>): Map<String, Any?> {
        val headers = headers()
        val payload = LinkedHashMap<String, Any?>()
        payload.putAll(req)
        payload["cpd"] = gsaClientData(headers)
        val envelope = LinkedHashMap<String, Any?>()
        envelope["Header"] = linkedMapOf<String, Any?>("Version" to "1.0.1")
        envelope["Request"] = payload
        val body = WindowsSupport.encodePlistXml(envelope)
        val resp = try {
            WindowsSupport.doHttp(http, "POST", targetURL, headers, body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw WindowsAuthException("auth: GrandSlam request: ${WindowsSupport.transportMessage(e)}", cause = e)
        }
        if (resp.status != 200) {
            throw WindowsAuthException("auth: GrandSlam request failed (HTTP ${resp.status})", httpStatus = resp.status)
        }
        val doc = try {
            val value = PlistCodec.decodeXml(resp.body)
            (value as? PlistValue.Dict)?.toAnyMap() ?: throw IllegalArgumentException("plist: expected root dict")
        } catch (e: Exception) {
            throw WindowsAuthException("auth: decode GrandSlam response: ${e.message}", cause = e)
        }
        val parsed = asStringMap(doc["Response"])
            ?: throw WindowsAuthException("auth: GrandSlam response missing Response dictionary")
        checkGSAStatus(parsed)
        return parsed
    }

    private suspend fun jsonHeaders(identityToken: String): MutableMap<String, String> {
        val base = headers()
        val hdrs = trustedDeviceHeaders(base, identityToken).toMutableMap()
        hdrs["Content-Type"] = "application/json"
        hdrs["Accept"] = "application/json"
        return hdrs
    }

    private class TrustedPhonesResult(val phoneId: Int, val alreadySent: Boolean, val choices: List<TrustedPhoneNumber>)

    private suspend fun trustedPhones(
        secondaryURL: String,
        headers: Map<String, String>,
        opts: WindowsVerificationOptions,
    ): TrustedPhonesResult {
        val resp = try {
            WindowsSupport.doHttp(http, "GET", secondaryURL, headers, null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw WindowsAuthException(WindowsSupport.transportMessage(e), cause = e)
        }
        if (resp.status != 200 && resp.status != 201) {
            throw WindowsAuthException("auth: cannot read SMS verification configuration (HTTP ${resp.status})", httpStatus = resp.status)
        }
        val doc = try {
            WindowsSupport.parseJsonMap(resp.body)
        } catch (e: Exception) {
            throw WindowsAuthException("auth: SMS verification configuration is not JSON: ${e.message}", cause = e)
        } ?: emptyMap()
        val phoneContainer = asStringMap(doc["phoneNumberVerification"]) ?: doc
        val rawPhones = phoneContainer["trustedPhoneNumbers"] as? List<*> ?: emptyList<Any?>()
        if (rawPhones.isEmpty() || rawPhones.size > 32) {
            throw WindowsAuthException("auth: no trusted SMS phone numbers are available")
        }
        val choices = ArrayList<TrustedPhoneNumber>(rawPhones.size)
        for (item in rawPhones) {
            val pm = asStringMap(item) ?: throw WindowsAuthException("auth: malformed trusted phone number")
            val id = gsaIntField(pm, "id")
            if (id == null || id <= 0) throw WindowsAuthException("auth: invalid trusted phone identifier")
            val number = WindowsSupport.stringField(pm, "numberWithDialCode").ifBlank {
                WindowsSupport.stringField(pm, "obfuscatedNumber")
            }
            choices.add(TrustedPhoneNumber(id, number))
        }
        val phoneId: Int
        val select = opts.selectPhone
        if (select != null) {
            phoneId = select.invoke(choices)
        } else {
            if (choices.size != 1) throw WindowsAuthException("auth: several SMS numbers are available; choose one")
            phoneId = choices[0].id
        }
        if (choices.none { it.id == phoneId }) {
            throw WindowsAuthException("auth: the chosen SMS number is not in the trusted list")
        }
        val alreadySent = resp.status == 201 && phoneId == choices[0].id
        return TrustedPhonesResult(phoneId, alreadySent, choices)
    }

    private suspend fun triggerTrustedDevice(
        complete: Map<String, Any?>,
        session: Map<String, Any?>,
        identityToken: String,
    ): Boolean {
        if (trustedDeviceCodeAlreadySent(complete, session)) return true
        val target = urlFor("trustedDeviceSecondaryAuth")
        if (target.isEmpty()) throw WindowsAuthException("auth: URL bag has no trustedDeviceSecondaryAuth entry")
        val base = headers()
        val resp = try {
            WindowsSupport.doHttp(http, "GET", target, trustedDeviceHeaders(base, identityToken), null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw WindowsAuthException(WindowsSupport.transportMessage(e), cause = e)
        }
        if (resp.status != 200) {
            throw WindowsAuthException("auth: could not request trusted-device verification (HTTP ${resp.status})", httpStatus = resp.status)
        }
        return false
    }

    /** Go `submitTrustedDeviceCode`: submits a 6-digit trusted-device 2FA code to GrandSlam. */
    suspend fun submitTrustedDeviceCode(session: Map<String, Any?>, code: String) {
        val target = urlFor("validateCode")
        if (target.isEmpty()) throw WindowsAuthException("auth: URL bag has no validateCode entry")
        val clean = WindowsSupport.cleanSixDigitCode(code)
        val base = headers()
        val headers = trustedDeviceHeaders(base, gsaIdentityToken(session)).toMutableMap()
        headers["security-code"] = clean
        val resp = try {
            WindowsSupport.doHttp(http, "GET", target, headers, null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw WindowsAuthException(WindowsSupport.transportMessage(e), cause = e)
        }
        if (resp.status != 200) {
            throw WindowsAuthException("auth: two-factor request failed (HTTP ${resp.status})", httpStatus = resp.status)
        }
        val reply = try {
            val value = PlistCodec.decodeXml(resp.body)
            (value as? PlistValue.Dict)?.toAnyMap() ?: throw IllegalArgumentException("plist: expected root dict")
        } catch (e: Exception) {
            throw WindowsAuthException("auth: decode two-factor verification reply: ${e.message}", cause = e)
        }
        val st = asStringMap(reply["Status"]) ?: reply
        if (WindowsSupport.cleanCode(st["ec"]) != "0") {
            throw WindowsAuthException("auth: the verification code was not confirmed")
        }
    }

    private fun smsBody(phoneId: Int, code: String?): ByteArray = buildJsonObject {
        put("mode", "sms")
        put("phoneNumber", buildJsonObject { put("id", phoneId) })
        if (code != null) put("securityCode", buildJsonObject { put("code", code) })
    }.toString().encodeToByteArray()

    private suspend fun verifyTwoFactor(
        complete: Map<String, Any?>,
        session: Map<String, Any?>,
        state: String,
        twoFactorFn: (suspend () -> String)?,
        opts: WindowsVerificationOptions,
        triggerPushWhenMissingCallback: Boolean,
    ) {
        val method = opts.method.ifEmpty { windowsVerifyAutomatic }
        val token = gsaIdentityToken(session)
        val useSMS = method == windowsVerifySMS || (method == windowsVerifyAutomatic && state == "sms")
        if (state == "sms" && !useSMS) {
            throw WindowsAuthException("auth: the account requires SMS verification; choose the SMS method")
        }
        if (useSMS) {
            val secURL = urlFor("secondaryAuth")
            if (secURL.isEmpty()) throw WindowsAuthException("auth: URL bag has no secondaryAuth entry")
            var phoneId = opts.phoneNumberId
            var alreadySent = false
            var choices: List<TrustedPhoneNumber> = emptyList()
            if (phoneId <= 0) {
                val result = trustedPhones(secURL, jsonHeaders(token), opts)
                phoneId = result.phoneId
                alreadySent = result.alreadySent
                choices = result.choices
            }
            if (twoFactorFn == null) {
                throw WindowsTwoFactorChallenge(
                    channel = windowsVerifySMS,
                    alreadySent = alreadySent,
                    adsid = WindowsSupport.stringField(session, "adsid"),
                    status = asStringMap(complete["Status"]),
                    session = session,
                    urls = urlsSnapshot(),
                    trustedPhones = choices,
                )
            }
            if (!alreadySent) {
                val resp = try {
                    WindowsSupport.doHttp(http, "PUT", "$secURL/verify/phone", jsonHeaders(token), smsBody(phoneId, null))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    throw WindowsAuthException(WindowsSupport.transportMessage(e), cause = e)
                }
                if (resp.status != 200 && resp.status != 201) {
                    throw WindowsAuthException("auth: cannot request SMS verification (HTTP ${resp.status})", httpStatus = resp.status)
                }
            }
            val rawCode = twoFactorFn.invoke()
            val code = WindowsSupport.cleanSixDigitCode(rawCode)
            val resp = try {
                WindowsSupport.doHttp(
                    http, "POST", "$secURL/verify/phone/securitycode", jsonHeaders(token), smsBody(phoneId, code),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                throw WindowsAuthException(WindowsSupport.transportMessage(e), cause = e)
            }
            if (resp.status != 200 || resp.header("X-Apple-PE-Token").isNullOrEmpty()) {
                throw WindowsAuthException("auth: the SMS code was not confirmed (HTTP ${resp.status})", httpStatus = resp.status)
            }
            return
        }
        var alreadySent = trustedDeviceCodeAlreadySent(complete, session)
        if (twoFactorFn == null) {
            if (triggerPushWhenMissingCallback && !alreadySent) {
                triggerTrustedDevice(complete, session, token)
                alreadySent = true
            }
            throw WindowsTwoFactorChallenge(
                channel = windowsVerifyTrustedDevice,
                alreadySent = alreadySent,
                adsid = WindowsSupport.stringField(session, "adsid"),
                status = asStringMap(complete["Status"]),
                session = session,
                urls = urlsSnapshot(),
            )
        }
        triggerTrustedDevice(complete, session, token)
        val rawCode = twoFactorFn.invoke()
        submitTrustedDeviceCode(session, rawCode)
    }

    /**
     * Go `windowsGrandSlamClient.Login`: GrandSlam SRP-6a authentication with optional 2FA.
     * Without a [twoFactorFn], interactive verification surfaces as [WindowsTwoFactorChallenge].
     */
    suspend fun login(
        email: String,
        password: String,
        twoFactorFn: (suspend () -> String)? = null,
        verification: WindowsVerificationOptions = WindowsVerificationOptions(),
        triggerPushWhenMissingCallback: Boolean = true,
    ): WindowsGSALoginResult {
        if (email.isEmpty() || password.isEmpty()) {
            throw WindowsAuthException("auth: account name and password are required")
        }
        if (!hasURLs()) lookup()
        val service = urlFor("gsService")
        if (service.isEmpty()) throw WindowsAuthException("auth: URL bag has no gsService entry")

        for (attempt in 0 until 2) {
            val srp = newSRPClient(null)
            val initReq = LinkedHashMap<String, Any?>()
            initReq["A2k"] = srp.publicBytes()
            initReq["o"] = "init"
            initReq["ps"] = listOf("s2k", "s2k_fo")
            initReq["u"] = email
            val initial = postGSA(service, initReq)
            val iterations = gsaIntField(initial, "i")
            if (iterations == null || iterations <= 0 || iterations > 1_000_000) {
                throw WindowsAuthException("auth: missing or invalid SRP iteration count")
            }
            val salt = extractGsaBytes(initial, "s")
            val serverPub = extractGsaBytes(initial, "B")
            val protocol = initial["sp"] as? String ?: ""
            val challenge = initial["c"] as? String ?: ""
            if (protocol.isEmpty()) throw WindowsAuthException("auth: missing SRP protocol name")
            if (challenge.isEmpty()) throw WindowsAuthException("auth: missing SRP challenge identifier")
            val proof = try {
                srp.computeProof(serverPub, salt, iterations, email, password, protocol)
            } catch (e: IllegalArgumentException) {
                throw WindowsAuthException(e.message ?: "auth: SRP proof failed", cause = e)
            }
            val completeReq = LinkedHashMap<String, Any?>()
            completeReq["M1"] = proof.clientProof
            completeReq["c"] = challenge
            completeReq["o"] = "complete"
            completeReq["u"] = email
            val complete = postGSA(service, completeReq)
            val m2Actual = extractGsaBytes(complete, "M2")
            if (!AmCrypto.constantTimeEquals(m2Actual, proof.serverProof)) {
                throw WindowsAuthException("auth: server proof is invalid")
            }
            val spd = extractGsaBytes(complete, "spd")
            val clear = try {
                decryptGSASessionBlob(spd, proof.sessionKey)
            } catch (e: IllegalArgumentException) {
                throw WindowsAuthException(e.message ?: "auth: invalid encrypted session blob", cause = e)
            }
            val session = try {
                parseGSASessionPlist(clear)
            } catch (e: Exception) {
                throw WindowsAuthException("auth: parse GrandSlam session plist: ${e.message}", cause = e)
            }
            val state = gsaTwoFactorState(complete, session)
            if (state == "authenticated") {
                val pet = gsaPETFromSession(session)
                val adsid = WindowsSupport.stringField(session, "adsid")
                var dsid = WindowsSupport.cleanCode(session["DsPrsId"])
                if (dsid.isEmpty()) dsid = adsid
                if (pet.isEmpty() || adsid.isEmpty() || dsid.isEmpty()) {
                    throw WindowsAuthException("auth: session is missing PET token or account identifier")
                }
                return WindowsGSALoginResult(session = session, adsid = adsid, dsid = dsid, pet = pet)
            }
            if (attempt > 0) {
                throw WindowsAuthException("auth: the account requested verification again after two-factor")
            }
            verifyTwoFactor(complete, session, state, twoFactorFn, verification, triggerPushWhenMissingCallback)
        }
        throw WindowsAuthException("auth: GrandSlam authentication did not complete")
    }

    private fun extractGsaBytes(doc: Map<String, Any?>, key: String): ByteArray = try {
        WindowsSupport.extractBytesField(doc, key)
    } catch (e: WindowsAuthException) {
        throw e
    } catch (e: Exception) {
        throw WindowsAuthException(e.message ?: "auth: missing binary field \"$key\"", cause = e)
    }
}

// ---- Windows SAP / bag rewriting ----

/** Go `rewriteWindowsFastBag`: `/v1/signSapSetup` -> `/v1/signSapSetup/legacy`; `/auth/v1/native` -> `/auth/v1/native/fast`. */
fun rewriteWindowsFastBag(bag: Map<String, Any?>): Map<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    out.putAll(bag)
    val sapUrl = out["sign-sap-setup"] as? String
    if (sapUrl != null && sapUrl.endsWith("/v1/signSapSetup")) out["sign-sap-setup"] = "$sapUrl/legacy"
    val authUrl = out["authenticateAccount"] as? String
    if (authUrl != null && authUrl.endsWith("/auth/v1/native")) out["authenticateAccount"] = "$authUrl/fast"
    return out
}

/** Go `openWindowsSAPSession`: desktop Windows SAP session (deviceType=1, application/x-plist). */
suspend fun openWindowsSAPSession(
    bag: Map<String, Any?>,
    userAgent: String = "",
    clientApplication: String = "",
    extraHeaders: Map<String, String> = emptyMap(),
    opener: WindowsSapOpener? = null,
): WindowsSapSession {
    val ua = if (userAgent.trim().isEmpty()) windowsUserAgent else userAgent
    val headers = LinkedHashMap<String, String>()
    headers["User-Agent"] = ua
    if (clientApplication.isNotEmpty()) headers["X-Apple-Client-Application"] = clientApplication
    headers.putAll(extraHeaders)
    val port = opener ?: throw WindowsAuthException("auth: SAP opener port is not configured")
    return port.open(WindowsSapOpenRequest(WindowsSupport.plistDictOf(bag), headers, windowsSAPPlatform, windowsSAPDeviceType))
}

// ---- Store rejection formatting / service hints ----

private val serviceErrorHints: Map<String, Pair<String, String>> = mapOf(
    "-22947" to ("Two-factor authentication (2FA) code required" to
        "check your trusted device for the 6-digit code and submit it to complete sign-in"),
    "-29004" to ("Invalid device state" to "verify or reprovision the store device profile"),
    "3058" to ("Authorized device slot limit reached" to
        "remove an unused device slot to free capacity or reuse an already-enrolled device profile"),
    "AMD-Action:subPlaybackDispatch:SM" to ("AMD device/OTP verification rejected on subPlaybackDispatch" to
        "check system clock synchronization, verify the store device profile, or re-authenticate"),
    "AMD-Action::SM" to ("AMD device/clock sync rejected during sign-in" to
        "check system clock synchronization and retry provisioning"),
    "AMD-Action::RP" to ("AMD device profile mismatch" to "re-provision the device profile and sign in again"),
    "5113" to ("FairPlay subscription keybag/sbsync refresh refused" to
        "verify the store device profile User-Agent carries (dt:66) and the account has an active subscription, then re-authenticate"),
    "3076" to ("Track is currently unavailable in this account's storefront or region" to
        "verify storefront availability for this track"),
    "3077" to ("Playback asset unavailable for this account or storefront" to
        "verify storefront availability for this track"),
    "3046" to ("Item playback not permitted in the current storefront or region" to
        "verify that your account storefront matches the track region"),
    "3006" to ("Account authorization refused for playback" to
        "re-authenticate to refresh account credentials and verify subscription eligibility"),
)

/** Go `ServiceErrorHint`. */
fun serviceErrorHint(vararg codes: Any?): String {
    for (raw in codes) {
        val key = WindowsSupport.cleanCode(raw)
        if (key.isEmpty()) continue
        val entry = serviceErrorHints[key] ?: when {
            key.startsWith("AMD-Action:subPlaybackDispatch") -> serviceErrorHints["AMD-Action:subPlaybackDispatch:SM"]
            key.startsWith("AMD-Action::SM") -> serviceErrorHints["AMD-Action::SM"]
            key.startsWith("AMD-Action::RP") -> serviceErrorHints["AMD-Action::RP"]
            else -> null
        }
        if (entry != null) return "[$key] ${entry.first}. Next: ${entry.second}"
    }
    return ""
}

private fun truncateCodePoints(s: String, max: Int): String {
    if (max <= 0) return ""
    var i = 0
    var count = 0
    while (i < s.length) {
        if (count == max) return s.substring(0, i)
        i += if (s[i].isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) 2 else 1
        count++
    }
    return s
}

/** Go `%q`-style quoting for dialog strings. */
private fun goQuote(value: String): String {
    val out = StringBuilder("\"")
    for (ch in value) {
        when (ch) {
            '\\' -> out.append("\\\\")
            '"' -> out.append("\\\"")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> if (ch.code < 0x20 || ch.code == 0x7f) out.append("\\x").append(ch.code.toString(16).padStart(2, '0')) else out.append(ch)
        }
    }
    return out.append('"').toString()
}

/** Go `formatStoreRejection`: surfaces status, action, dialog and service hints on store refusals. */
fun formatStoreRejection(res: Map<String, Any?>, prefix: String = "auth: store authentication rejected"): String {
    val head = prefix.ifEmpty { "auth: store authentication rejected" }
    val action = asStringMap(res["action"])
    val failure = WindowsSupport.cleanCode(res["failureType"])
    val errCode = WindowsSupport.cleanCode(res["errorCode"])
    val statusStr = WindowsSupport.cleanCode(res["status"])
    val custMsg = WindowsSupport.stringField(res, "customerMessage").trim()
    val actionKind = WindowsSupport.stringField(action, "kind").trim()
    val parts = ArrayList<String>()
    parts.add("failure " + failure.ifEmpty { "unknown" })
    if (errCode.isNotEmpty()) parts.add("errorCode $errCode")
    parts.add("customer " + custMsg.ifEmpty { "-" })
    parts.add("action " + actionKind.ifEmpty { "-" })
    val rawAllowed = res["m-allowed"] as? Boolean
    if (rawAllowed != null && !rawAllowed) {
        parts.add("m-allowed false")
    } else if (actionKind == "SetUserAndReset") {
        val missing = ArrayList<String>()
        if ((res["m-allowed"] as? Boolean) != true) missing.add("m-allowed")
        if (WindowsSupport.stringField(res, "dsPersonId").isEmpty()) missing.add("dsPersonId")
        if (WindowsSupport.stringField(res, "passwordToken").isEmpty()) missing.add("passwordToken")
        if (missing.isNotEmpty()) parts.add("missing " + missing.joinToString("/"))
    }
    if (statusStr.isNotEmpty() && statusStr != "0") parts.add("status $statusStr")
    when (val dialog = res["dialog"]) {
        is Map<*, *> -> {
            val kind = WindowsSupport.firstNonEmpty(
                WindowsSupport.stringField(dialog, "kind"),
                WindowsSupport.stringField(dialog, "type"),
            ).trim()
            if (kind.isNotEmpty()) parts.add("dialog $kind")
            for (key in listOf("message", "explanation", "title")) {
                val txt = dialog[key]
                if (txt is String) {
                    val trimmed = txt.trim()
                    if (trimmed.isNotEmpty()) {
                        parts.add("$key ${goQuote(truncateCodePoints(trimmed, 200))}")
                        break
                    }
                }
            }
        }
        is String -> {
            val trimmed = dialog.trim()
            if (trimmed.isNotEmpty()) parts.add("dialog ${goQuote(truncateCodePoints(trimmed, 200))}")
        }
    }
    var msg = "$head (${parts.joinToString(", ")})"
    val hint = serviceErrorHint(errCode, failure, statusStr, custMsg)
    if (hint.isNotEmpty()) msg += " — $hint"
    return msg
}

// ---- Windows PET store login ----

private val schemeHostRegex = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*://[^/?#]+""")

private fun schemeAndHost(url: String): String = schemeHostRegex.find(url)?.value ?: ""

/**
 * Go `loginWindowsStoreWithPET`: exchanges a GrandSlam PET for a Windows Store session carrying
 * dual AMD + I-MD ADI headers. Transport is [AmHttpClient]; SAP/provisioning ports come from [deps].
 */
suspend fun loginWindowsStoreWithPET(
    http: AmHttpClient?,
    options: WindowsPETLoginOptions,
    deps: WindowsSessionDependencies = WindowsSessionDependencies(),
): WindowsPETLoginResult {
    val email = options.email
    val dsid = options.dsid
    val pet = options.pet
    if (email.isEmpty() || dsid.isEmpty() || pet.isEmpty()) {
        throw WindowsAuthException("auth: Windows store PET login requires email, dsid, and pet")
    }
    val storeProfile = options.storeProfile
    if (storeProfile == null || storeProfile.profileKind != ADI_PROFILE_STORE_KIND) {
        throw WindowsAuthException("auth: Windows store PET login requires a store device profile")
    }
    val windowsProfile = options.windowsProfile
    validateWindowsProfile(windowsProfile)
    val wp = windowsProfile!!

    val clientHttp = http ?: createDefaultAmHttpClient()
    val effectiveDeps = deps.withDefaultPorts(clientHttp)
    val nowFn: () -> Long = options.nowMsFn ?: { nowMillis() }
    val ua = options.userAgent.ifEmpty { windowsUserAgent }
    val bagUrl = options.bagUrl.ifEmpty { windowsBagURL }
    val tzOffset = options.tzOffset.ifEmpty { windowsDefaultTZ }
    val fastNative = options.fastNative ?: true
    var clientApp = options.clientApplication
    if (clientApp.isEmpty() && fastNative) clientApp = windowsClientApplication
    var effectiveGuid = options.guid
    if (effectiveGuid.isEmpty()) effectiveGuid = wp.metadata.guid
    if (effectiveGuid.isEmpty()) effectiveGuid = storeProfile.storeId()

    val client = WindowsStoreRuntime(
        clientHttp, storeProfile,
        WindowsStoreClientOptions(
            userAgent = ua,
            bagUrl = bagUrl,
            sap = options.sap,
            nowMsFn = nowFn,
            protocol = "windows",
            sapOpener = effectiveDeps.sapOpener,
        ),
    )

    val resolvedBag: Map<String, Any?>
    val optionBag = options.bag
    if (optionBag != null) {
        val inner = optionBag["urlBag"]
        resolvedBag = if (inner is Map<*, *>) stringKeyMap(inner) else optionBag
        client.adoptBag(resolvedBag)
    } else {
        val bagHeaders = buildWindowsStoreHeaders(wp, nowFn(), false, tzOffset, "")
        resolvedBag = client.loadBagWithHeaders(bagHeaders)
    }

    val effectiveBag = if (fastNative) rewriteWindowsFastBag(resolvedBag) else resolvedBag
    var authURL = effectiveBag["authenticateAccount"] as? String ?: ""
    if (!authURL.startsWith("https://")) {
        throw WindowsAuthException("auth: Windows bag has no usable authenticateAccount URL")
    }
    var sapSession = client.sap
    if (sapSession == null) {
        val sapApp = if (fastNative) clientApp else ""
        val opened = openWindowsSAPSession(effectiveBag, ua, sapApp, emptyMap(), effectiveDeps.sapOpener)
        client.setSAP(opened)
        sapSession = opened
    }
    val sap = sapSession

    val payload = LinkedHashMap<String, Any?>()
    if (fastNative) {
        payload["appleId"] = email
        payload["createSession"] = true
        payload["credentialSource"] = 5L
        payload["deviceOffersCheck"] = "true"
        payload["guid"] = effectiveGuid
        payload["isSilentAuthentication"] = false
        payload["password"] = pet
        payload["passwordSettings"] = linkedMapOf<String, Any?>("free" to "always", "paid" to "always")
        payload["rmp"] = "0"
    } else {
        payload["attempt"] = "1"
        payload["createSession"] = "true"
        payload["credentialSource"] = 5L
        payload["guid"] = effectiveGuid
        payload["isSilentAuthentication"] = false
        payload["password"] = pet
        payload["passwordSettings"] = linkedMapOf<String, Any?>("free" to "always", "paid" to "always")
        payload["rmp"] = "0"
        payload["appleId"] = email
        payload["why"] = "signIn"
    }
    for ((k, v) in options.extraPayload) payload[k] = v
    val body = WindowsSupport.encodePlistXml(payload)

    val jar = CookieJar()
    var redirects = 0
    while (true) {
        val headers = client.baseHeaders().toMutableMap()
        if (fastNative) {
            headers.keys.removeAll { it == "X-Apple-Store-Front" }
            val fullAnisette = wp.anisetteHeaders(nowFn().floorDiv(1000L))
            for (k in windowsFastAnisetteKeys) {
                val v = fullAnisette[k]
                if (!v.isNullOrEmpty()) headers[k] = v
            }
            if (tzOffset.isNotEmpty()) headers["X-Apple-Tz"] = tzOffset
            if (clientApp.isNotEmpty()) headers["X-Apple-Client-Application"] = clientApp
        } else {
            val winHeaders = buildWindowsStoreHeaders(wp, nowFn(), true, tzOffset, "")
            headers.putAll(winHeaders)
        }
        headers["X-DSID"] = dsid
        headers["Accept"] = "*/*"
        headers.putAll(options.extraHeaders)
        val cookieHeader = jar.header(authURL)
        if (cookieHeader.isNotEmpty()) headers["Cookie"] = cookieHeader
        headers["X-Apple-ActionSignature"] = sap.base64Sign(body)

        val resp = try {
            WindowsSupport.doHttp(clientHttp, "POST", authURL, headers, body, followRedirects = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw WindowsAuthException("auth: Windows store PET login request: ${WindowsSupport.transportMessage(e)}", cause = e)
        }
        client.syncClockFromResponse(authURL, resp.headers)
        WindowsSupport.addCookiesFromHeaders(jar, authURL, resp.headers)

        if (resp.status == 302 || resp.status == 307) {
            val rawLocation = resp.header("Location") ?: ""
            redirects++
            if (rawLocation.isEmpty() || redirects > 3) {
                throw WindowsAuthException("auth: invalid Windows store authentication redirect")
            }
            authURL = if (rawLocation.startsWith("/")) schemeAndHost(authURL) + rawLocation else rawLocation
            continue
        }
        if (resp.status != 200) {
            throw WindowsAuthException("auth: Windows store authentication HTTP ${resp.status}", httpStatus = resp.status)
        }
        val res = try {
            WindowsSupport.decodePlistOrJSON(resp.body)
        } catch (e: Exception) {
            throw WindowsAuthException("auth: decode Windows store login reply: ${e.message}", cause = e)
        }
        val rawStatus = res["status"]
        val isBoolStatus = rawStatus is Boolean
        val statusOK = !isBoolStatus && WindowsSupport.cleanCode(rawStatus) == "0"
        val action = asStringMap(res["action"])
        val mAllowed = res["m-allowed"] as? Boolean ?: false
        val nativeOK = mAllowed && (WindowsSupport.stringField(action, "kind") == "SetUserAndReset" || action.isNullOrEmpty())
        val resDsid = WindowsSupport.stringField(res, "dsPersonId")
        val pwTok = WindowsSupport.stringField(res, "passwordToken")
        if ((statusOK || nativeOK) && resDsid == dsid && pwTok.isNotEmpty()) {
            WindowsSupport.mergeBodyCookies(jar, authURL, res["cookies"])
            val sf = WindowsSupport.firstNonEmpty(
                resp.header("X-Set-Apple-Store-Front") ?: "",
                resp.header("X-Apple-Store-Front") ?: "",
                client.storefront,
            )
            val storeSession = WindowsStoreSession(
                guid = effectiveGuid,
                userAgent = client.userAgent,
                machineId = storeProfile.machineIdHeader(),
                storefront = sf,
                dsid = resDsid,
                passwordToken = pwTok,
                cookies = jar,
                account = res,
            )
            return WindowsPETLoginResult(client, storeSession)
        }
        throw WindowsAuthException(
            formatStoreRejection(res, "auth: Windows store authentication rejected"),
            httpStatus = resp.status,
        )
    }
}

/**
 * Go `establishWindowsSession`: optionally provisions a Windows ADI profile via the provisioner port,
 * runs GrandSlam SRP-6a authentication, and exchanges the PET for a Windows Store session.
 */
suspend fun establishWindowsSession(
    http: AmHttpClient?,
    options: EstablishWindowsSessionOptions,
    deps: WindowsSessionDependencies = WindowsSessionDependencies(),
): WindowsSessionBundle {
    val storeProfile = options.storeProfile
    if (storeProfile == null || storeProfile.profileKind != ADI_PROFILE_STORE_KIND) {
        throw WindowsAuthException("auth: EstablishWindowsSession requires a store device profile")
    }
    val clientHttp = http ?: createDefaultAmHttpClient()
    val effectiveDeps = deps.withDefaultPorts(clientHttp)
    val nowFn: () -> Long = options.nowMsFn ?: { nowMillis() }
    var sharedUrls: Map<String, String> = emptyMap()
    var winProfile = options.windowsProfile
    if (winProfile == null) {
        sharedUrls = lookupGSAURLs(clientHttp, emptyMap())
        val provisioner = effectiveDeps.provisioner ?: defaultWindowsProvisioner(clientHttp)
        winProfile = provisioner.provision(
            WindowsProvisioningRequest(
                nowMs = nowFn(),
                startUrl = sharedUrls["midStartProvisioning"] ?: "",
                finishUrl = sharedUrls["midFinishProvisioning"] ?: "",
            ),
        )
    } else {
        validateWindowsProfile(winProfile)
    }
    val gsaClient = WindowsGrandSlamClient(clientHttp, winProfile, sharedUrls, nowFn)
    val triggerPush = options.triggerPushWhenMissingCallback ?: true
    val gsaRes = gsaClient.login(options.email, options.password, options.twoFactorFn, options.verification, triggerPush)
    val login = loginWindowsStoreWithPET(
        clientHttp,
        WindowsPETLoginOptions(
            storeProfile = storeProfile,
            windowsProfile = winProfile,
            email = options.email,
            dsid = gsaRes.dsid,
            pet = gsaRes.pet,
            nowMsFn = nowFn,
            guid = options.guid,
            userAgent = options.userAgent,
            bagUrl = options.bagUrl,
            tzOffset = options.tzOffset,
        ),
        effectiveDeps,
    )
    return WindowsSessionBundle(
        windowsProfile = winProfile,
        storeProfile = storeProfile,
        storeClient = login.storeClient,
        storeSession = login.storeSession,
        gsa = gsaRes,
    )
}

// ---- Windows Store / Play request helpers ----

/** Go `requestWindowsStore`: authenticated Store/Play request with dual AMD (Store) and I-MD (Windows) headers. */
suspend fun requestWindowsStore(
    storeClient: WindowsStoreRuntime,
    session: WindowsStoreSession,
    windowsProfile: WindowsAdiProfile?,
    method: String,
    rawURL: String,
    body: ByteArray?,
    extraHeaders: Map<String, String> = emptyMap(),
    sign: Boolean = true,
    tzOffset: String = "",
    acceptLanguage: String = "",
    nowMs: Long? = null,
): WindowsHttpResponse {
    val tz = tzOffset.ifEmpty { windowsDefaultTZ }
    val language = acceptLanguage.ifEmpty { "zh-cn" }
    val merged = buildWindowsStoreHeaders(windowsProfile, nowMs, false, tz, language).toMutableMap()
    merged.putAll(extraHeaders)
    return storeClient.requestWithOptions(session, method, rawURL, merged, body, WindowsRequestOptions(noSign = !sign))
}

/** Go `buildWindowsDispatchBody`: AMPLibraryAgent XML plist payload for subPlaybackDispatch. */
fun buildWindowsDispatchBody(
    guid: String,
    adamID: String,
    action: String,
    sbsyncB64: String,
    kbsync: ByteArray? = null,
    spc: String = "",
): ByteArray {
    val rawID = adamID.trim()
    if (rawID.isEmpty()) throw WindowsAuthException("auth: adamID must be non-empty")
    val doc = LinkedHashMap<String, Any?>()
    doc["guid"] = guid
    val numeric = rawID.toLongOrNull()
    if (numeric != null) doc["salableAdamId"] = numeric else doc["salableAdamId"] = rawID
    val a = action.trim()
    if (a.isNotEmpty()) doc["action"] = a
    if (sbsyncB64.isNotEmpty()) doc["sbsync"] = sbsyncB64
    if (kbsync != null && kbsync.isNotEmpty()) doc["kbsync"] = kbsync
    if (spc.isNotEmpty()) doc["spc"] = spc
    return WindowsSupport.encodePlistXml(doc)
}

/** Go `decodeWindowsPlaybackResponse`: JSON object (rejecting null) or XML plist dictionary. */
fun decodeWindowsPlaybackResponse(raw: ByteArray): Map<String, Any?> {
    var start = 0
    var end = raw.size
    while (start < end && raw[start].toInt().toChar().let { it == ' ' || it == '\t' || it == '\r' || it == '\n' || it == '\u000B' || it == '\u000C' }) start++
    while (end > start && raw[end - 1].toInt().toChar().let { it == ' ' || it == '\t' || it == '\r' || it == '\n' || it == '\u000B' || it == '\u000C' }) end--
    if (start < end && raw[start] == '{'.code.toByte()) {
        val doc = try {
            WindowsSupport.parseJsonMap(raw.copyOfRange(start, end))
        } catch (e: Exception) {
            throw WindowsAuthException("auth: decode subPlaybackDispatch reply: ${e.message}", cause = e)
        }
        return doc ?: throw WindowsAuthException("auth: subPlaybackDispatch returned a null document")
    }
    return try {
        WindowsSupport.decodePlistOrJSON(raw)
    } catch (e: WindowsAuthException) {
        throw e
    } catch (e: Exception) {
        throw WindowsAuthException("auth: decode subPlaybackDispatch reply: ${e.message}", cause = e)
    }
}

/**
 * Go `classifyWindowsDispatchDoc`: classifies a decoded subPlaybackDispatch document as an
 * expired session, device-limit refusal, or business rejection; returns null when usable.
 */
fun classifyWindowsDispatchDoc(op: String, status: Int, doc: Map<String, Any?>?): WindowsAuthException? {
    if (doc == null) return null
    val sf = classifySessionFailure(status, doc)
    if (sf != null) {
        return WindowsAuthException(
            "${ErrSessionExpired().message}: $op ${windowsFormatDispatchFailure(doc, sf.reason)}",
            sessionExpired = true,
            httpStatus = status,
            failureType = sf.failureType,
            errorCode = sf.errorCode,
        )
    }
    if (isDeviceLimitDoc(doc)) {
        return WindowsAuthException(
            "auth: $op device limit reached: ${windowsFormatDispatchFailure(doc, "3058")}",
            httpStatus = status,
            failureType = WindowsSupport.cleanCode(doc["failureType"]),
            errorCode = "3058",
        )
    }
    val diag = windowsDiagnoseDispatchDocument(doc)
    if (diag != null) {
        val urlStr = try { windowsDispatchPlaylistURL(doc) } catch (_: Exception) { "" }
        if (urlStr.isEmpty()) {
            return WindowsAuthException(
                "auth: $op rejected: ${windowsFormatDispatchFailure(doc, "rejected")}",
                httpStatus = status,
                failureType = diag.failureType,
                errorCode = diag.errorCode,
            )
        }
    }
    return null
}

/**
 * Go `windowsHTTPStatusError`: structured non-200 error preserving HTTP status, Retry-After cooldown,
 * and session-expiry classification.
 */
fun windowsHTTPStatusError(
    op: String,
    status: Int,
    headers: Map<String, List<String>>?,
    body: ByteArray,
): WindowsAuthException {
    var doc: Map<String, Any?>? = null
    if (body.isNotEmpty()) {
        try { doc = decodeWindowsPlaybackResponse(body) } catch (_: Exception) { /* not a dispatch document */ }
    }
    val retryAfterRaw = headers?.entries?.firstOrNull { it.key.equals("Retry-After", true) }?.value?.firstOrNull()
    val retryMs: Long? = if (status == 429 || !retryAfterRaw.isNullOrEmpty()) {
        WindowsSupport.defaultRetryDelayMs(retryAfterRaw, nowMillis())
    } else null
    val sf = classifySessionFailure(status, doc)
    val message = if (sf != null) "${ErrSessionExpired().message}: $op ${sf.reason}" else "auth: $op HTTP $status"
    return WindowsAuthException(
        message = message,
        sessionExpired = sf != null,
        httpStatus = status,
        retryAfterMs = retryMs,
        retryAfterSeconds = retryMs?.let { it / 1000L },
        failureType = sf?.failureType ?: "",
        errorCode = sf?.errorCode ?: "",
    )
}

/** Go `requestWindowsSubPlaybackDispatch`: dispatch request with a freshly generated sbsync packet. */
suspend fun requestWindowsSubPlaybackDispatch(
    storeClient: WindowsStoreRuntime,
    session: WindowsStoreSession,
    windowsProfile: WindowsAdiProfile?,
    storeProfile: WindowsAdiProfile?,
    adamID: String,
    action: String,
    syncType: UInt,
    guid: String,
    spc: String,
    payloadFormat: String,
    sign: Boolean,
    dispatchURL: String = "",
    tzOffset: String = "",
    acceptLanguage: String = "",
    cuid: String = "",
    nowMs: Long? = null,
    sbsync: WindowsSbsyncGenerator? = null,
): Map<String, Any?> {
    if (storeProfile == null || storeProfile.profileKind != ADI_PROFILE_STORE_KIND) {
        throw WindowsAuthException("auth: Windows dispatch requires a store device profile")
    }
    validateWindowsProfile(windowsProfile)
    var effectiveSyncType = syncType
    if (effectiveSyncType == 0u) {
        effectiveSyncType = if (action.isNotEmpty()) WINDOWS_SYNC_TYPE_LEASE else WINDOWS_SYNC_TYPE_TRACK
    }
    val effectiveGuid = WindowsSupport.firstNonEmpty(guid, storeProfile.metadata.guid, session.guid)
    val dsid = WindowsSupport.parseDsid(session.dsid, session.dsid)
    val mid18 = try {
        machineId18FromGUID(effectiveGuid)
    } catch (e: IllegalArgumentException) {
        throw WindowsAuthException(e.message ?: "sbsync: invalid guid", cause = e)
    }
    // Default to the concrete fairplay.GenerateSBSync adapter; injected test generators still win.
    val generator = sbsync ?: fairplaySbsyncGenerator()
    val pkt = generator.generate(dsid, effectiveSyncType, storeProfile.profileData, mid18)
    val sbsyncB64 = AccountAesUtil.encodeBase64(pkt)

    val body: ByteArray
    val contentType: String
    if (payloadFormat.equals("json", true)) {
        val act = action.ifEmpty { "lease-start" }
        val trimmedId = adamID.trim()
        body = buildJsonObject {
            put("action", act)
            put("guid", effectiveGuid)
            if (trimmedId.isNotEmpty()) {
                val numeric = trimmedId.toLongOrNull()
                if (numeric != null) put("salableAdamId", numeric) else put("salableAdamId", trimmedId)
            }
            put("sbsync", sbsyncB64)
        }.toString().encodeToByteArray()
        contentType = "application/json"
    } else {
        body = buildWindowsDispatchBody(effectiveGuid, adamID, action, sbsyncB64, null, spc)
        contentType = "application/x-apple-plist"
    }
    val extra = LinkedHashMap<String, String>()
    extra["Content-Type"] = contentType
    extra["Cache-Control"] = "no-cache"
    extra["Accept"] = "*/*"
    if (cuid.isNotEmpty()) extra["X-Apple-Cuid"] = cuid
    val target = dispatchURL.ifEmpty { defaultPlayDispatchURL }
    val resp = requestWindowsStore(
        storeClient, session, windowsProfile, "POST", target, body, extra, sign, tzOffset, acceptLanguage, nowMs,
    )
    if (resp.status != 200) throw windowsHTTPStatusError("Windows subPlaybackDispatch", resp.status, resp.headers, resp.body)
    val doc = decodeWindowsPlaybackResponse(resp.body)
    classifyWindowsDispatchDoc("Windows subPlaybackDispatch", resp.status, doc)?.let { throw it }
    return doc
}

/** Go `parseWindowsPlaylistHints`: com.apple.hls.format value and unique skd:// key URIs. */
fun parseWindowsPlaylistHints(text: String): Pair<String, List<String>> {
    var hlsFormat = ""
    val keyURIs = ArrayList<String>()
    val seen = HashSet<String>()
    val formatRegex = Regex("VALUE=\"([^\"]+)\"")
    val keyRegex = Regex("skd://[^\"\\s,]+")
    for (line in text.split("\n")) {
        if (hlsFormat.isEmpty() && line.contains("com.apple.hls.format")) {
            val match = formatRegex.find(line)
            if (match != null) hlsFormat = match.groupValues[1]
        }
        for (m in keyRegex.findAll(line)) {
            val uri = m.value
            if (seen.add(uri)) keyURIs.add(uri)
        }
    }
    return hlsFormat to keyURIs
}

/** Go `fetchWindowsHLSPlaylist`: master playlist GET with AMPLibraryAgent headers and session cookies. */
suspend fun fetchWindowsHLSPlaylist(
    storeClient: WindowsStoreRuntime,
    session: WindowsStoreSession,
    playlistURL: String,
    playbackSessionID: String = "",
): Pair<String, String> {
    var sid = playbackSessionID.trim()
    if (sid.isEmpty()) sid = randomUUIDv4Upper()
    val ua = session.userAgent.ifEmpty { windowsUserAgent }
    val headers = LinkedHashMap<String, String>()
    headers["User-Agent"] = ua
    headers["X-Dsid"] = session.dsid
    headers["X-Playback-Session-Id"] = sid
    headers["Accept"] = "*/*"
    headers["Cache-Control"] = "no-cache"
    val cookies = session.cookies
    if (cookies != null) {
        val ch = cookies.header(playlistURL)
        if (ch.isNotEmpty()) headers["Cookie"] = ch
    }
    val resp = try {
        WindowsSupport.doHttp(storeClient.http, "GET", playlistURL, headers, null)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw WindowsAuthException(WindowsSupport.transportMessage(e), cause = e)
    }
    if (cookies != null) WindowsSupport.addCookiesFromHeaders(cookies, playlistURL, resp.headers)
    if (resp.status != 200) throw windowsHTTPStatusError("Windows HLS playlist", resp.status, resp.headers, resp.body)
    return resp.body.decodeToString() to sid
}

/**
 * Go `establishWindowsPlaybackContext`: lease-start subPlaybackDispatch (with optional track-dispatch
 * fallback) -> HLS playlist URL and key hints.
 */
suspend fun establishWindowsPlaybackContext(
    storeClient: WindowsStoreRuntime,
    session: WindowsStoreSession?,
    windowsProfile: WindowsAdiProfile?,
    storeProfile: WindowsAdiProfile?,
    adamID: String,
    opts: WindowsPlaybackOptions = WindowsPlaybackOptions(),
    deps: WindowsSessionDependencies = WindowsSessionDependencies(),
): WindowsPlaybackContext {
    if (storeProfile == null || storeProfile.profileKind != ADI_PROFILE_STORE_KIND) {
        throw WindowsAuthException("auth: Windows playback context requires a store device profile")
    }
    validateWindowsProfile(windowsProfile)
    if (session == null) throw WindowsAuthException("auth: Windows playback context requires a store session")
    val effectiveDeps = deps.withDefaultPorts(storeClient.http)
    val effectiveGuid = WindowsSupport.firstNonEmpty(opts.guid, storeProfile.metadata.guid, session.guid)
    val nowMs = opts.nowMs?.takeIf { it != 0L } ?: nowMillis()
    val leaseFormat = opts.leaseFormat.trim().ifEmpty { "json" }
    val doc = requestWindowsSubPlaybackDispatch(
        storeClient, session, windowsProfile, storeProfile,
        adamID, "lease-start", WINDOWS_SYNC_TYPE_LEASE, effectiveGuid, opts.spc, leaseFormat,
        !opts.noSign, opts.dispatchURL, opts.tzOffset, opts.acceptLanguage, opts.cuid, nowMs, effectiveDeps.fairplay,
    )

    var lease: WindowsPlaybackLease? = null
    val durationSeconds = when (val raw = doc["leaseDurationInSeconds"]) {
        is Double -> raw.toInt()
        is Float -> raw.toInt()
        is Long -> raw.toInt()
        is Int -> raw
        else -> 0
    }
    if (durationSeconds > 0) {
        val offline = doc["offlineSlotAvailable"] as? Boolean
        lease = WindowsPlaybackLease(
            guid = effectiveGuid,
            active = true,
            startedAtMs = nowMs,
            renewedAtMs = nowMs,
            durationSeconds = durationSeconds,
            expiresAtMs = nowMs + durationSeconds * 1000L,
            offlineSlotAvailable = offline,
            renewCount = 0,
            subKeyBag = windowsDispatchSubKeyBag(doc),
            lastDocument = doc,
        )
    }

    var playlistURL = ""
    var playlistError: String? = null
    try {
        playlistURL = windowsDispatchPlaylistURL(doc)
    } catch (e: WindowsDispatchException) {
        playlistError = e.message
    }
    var activeDoc = doc
    if ((playlistError != null || playlistURL.isEmpty()) && !opts.disableTrackFallback) {
        val dsid = WindowsSupport.parseDsid(session.dsid, session.dsid)
        val mid18 = try {
            machineId18FromGUID(effectiveGuid)
        } catch (e: IllegalArgumentException) {
            throw WindowsAuthException(e.message ?: "sbsync: invalid guid", cause = e)
        }
        val generator = effectiveDeps.fairplay ?: fairplaySbsyncGenerator()
        val pkt = generator.generate(dsid, WINDOWS_SYNC_TYPE_TRACK, storeProfile.profileData, mid18)
        val body = buildFairPlayDispatchBody(effectiveGuid, adamID, pkt, null)
        val trackHeaders = LinkedHashMap<String, String>()
        trackHeaders["Content-Type"] = "application/x-apple-plist"
        trackHeaders["Cache-Control"] = "no-cache"
        trackHeaders["Accept"] = "*/*"
        if (opts.cuid.isNotEmpty()) trackHeaders["X-Apple-Cuid"] = opts.cuid
        val dispatchURL = opts.dispatchURL.ifEmpty { defaultPlayDispatchURL }
        val resp = requestWindowsStore(
            storeClient, session, windowsProfile, "POST", dispatchURL, body, trackHeaders,
            !opts.noSign, opts.tzOffset, opts.acceptLanguage, nowMs,
        )
        if (resp.status != 200) {
            throw windowsHTTPStatusError("Windows subPlaybackDispatch track fallback", resp.status, resp.headers, resp.body)
        }
        val trackDoc = decodeWindowsPlaybackResponse(resp.body)
        classifyWindowsDispatchDoc("Windows subPlaybackDispatch track fallback", resp.status, trackDoc)?.let { throw it }
        activeDoc = trackDoc
        try {
            playlistURL = windowsDispatchPlaylistURL(trackDoc)
        } catch (e: WindowsDispatchException) {
            throw WindowsAuthException(
                "auth: Windows subPlaybackDispatch track fallback: ${windowsFormatDispatchFailure(trackDoc, e.message ?: "")}",
            )
        }
    }

    var keyServerURL = ""
    var keyCertURL = ""
    val songList = activeDoc["songList"] as? List<*>
    if (songList != null && songList.isNotEmpty()) {
        val song0 = asStringMap(songList[0])
        if (song0 != null) {
            keyServerURL = WindowsSupport.firstNonEmpty(
                WindowsSupport.stringField(song0, "hls-key-server-url"),
                WindowsSupport.stringField(song0, "mp-hls-key-server-url"),
            )
            keyCertURL = WindowsSupport.firstNonEmpty(
                WindowsSupport.stringField(song0, "hls-key-cert-url"),
                WindowsSupport.stringField(song0, "mp-hls-key-cert-url"),
            )
        }
    }
    var playlistText = ""
    var playbackSessionID = ""
    var hlsFormat = ""
    var keyURIs: List<String> = emptyList()
    if (!opts.skipFetchPlaylist && playlistURL.isNotEmpty()) {
        val fetched = fetchWindowsHLSPlaylist(storeClient, session, playlistURL, "")
        playlistText = fetched.first
        playbackSessionID = fetched.second
        val hints = parseWindowsPlaylistHints(playlistText)
        hlsFormat = hints.first
        keyURIs = hints.second
    }
    return WindowsPlaybackContext(
        guid = effectiveGuid,
        adamID = adamID.trim(),
        lease = lease,
        hlsPlaylistURL = playlistURL,
        keyServerURL = keyServerURL,
        keyCertURL = keyCertURL,
        playlistText = playlistText,
        hlsFormat = hlsFormat,
        keyURIs = keyURIs,
        playbackSessionID = playbackSessionID,
        leaseDocument = doc,
        dispatchDocument = activeDoc,
    )
}

/** Go `requestWindowsFPSLicense`: FairPlay /fps license request over a Windows Store session. */
suspend fun requestWindowsFPSLicense(
    storeClient: WindowsStoreRuntime,
    session: WindowsStoreSession,
    windowsProfile: WindowsAdiProfile?,
    spcBytes: ByteArray,
    keyURI: String,
    adamID: String,
    guid: String = "",
    offline: Any? = null,
    fpsURL: String = "",
    tzOffset: String = "",
    acceptLanguage: String = "",
    cuid: String = "",
    sign: Boolean = true,
    nowMs: Long? = null,
): WindowsFPSLicenseResult {
    validateWindowsProfile(windowsProfile)
    val effectiveOffline = offline ?: "true"
    val effectiveGuid = guid.ifEmpty { session.guid }
    val target = fpsURL.ifEmpty { defaultPlayFPSURL }
    val offlineElement: JsonElement = when (effectiveOffline) {
        is Boolean -> JsonPrimitive(effectiveOffline)
        is Number -> JsonPrimitive(effectiveOffline)
        is String -> JsonPrimitive(effectiveOffline)
        else -> JsonPrimitive(effectiveOffline.toString())
    }
    val body = buildJsonObject {
        put("adamId", adamID)
        put("guid", effectiveGuid)
        put("keyUri", keyURI)
        put("offline", offlineElement)
        put("spc", AccountAesUtil.encodeBase64(spcBytes))
    }.toString().encodeToByteArray()
    val extra = LinkedHashMap<String, String>()
    extra["Content-Type"] = "application/json; charset=utf-8"
    extra["Cache-Control"] = "no-cache"
    if (cuid.isNotEmpty()) extra["X-Apple-Cuid"] = cuid
    val resp = requestWindowsStore(
        storeClient, session, windowsProfile, "POST", target, body, extra, sign, tzOffset, acceptLanguage, nowMs,
    )
    var reply: Map<String, Any?>? = null
    try {
        reply = WindowsSupport.parseJsonMap(resp.body)
    } catch (_: Exception) {
        reply = null
    }
    if (reply == null) reply = linkedMapOf<String, Any?>("raw_len" to resp.body.size)
    return WindowsFPSLicenseResult(resp.status, reply, resp.headers)
}
