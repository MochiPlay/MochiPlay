package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.fairplay.AndroidClientInfo
import dev.mochiplay.applemusic.fairplay.AndroidUserAgent
import dev.mochiplay.applemusic.fairplay.DeviceIDFromAndroidID
import dev.mochiplay.applemusic.fairplay.DeviceIdentity
import dev.mochiplay.applemusic.fairplay.StoreGUIDFromAndroidID
import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.HttpUrlConnectionClient
import java.net.URI
import java.util.Locale
import kotlinx.coroutines.CancellationException

/** Go `account/profile.go` store ADI provisioning constants. */
const val STORE_PROVISIONING_CONTROL_UA: String = "AppleMusic/6.0"

private fun requireAppleHttps(raw: String, label: String): String {
    val uri = try {
        URI(raw)
    } catch (e: Exception) {
        throw WindowsAuthException("auth: unexpected $label URL \"$raw\"", cause = e)
    }
    val host = uri.host.orEmpty().lowercase(Locale.ROOT)
    if (!uri.scheme.equals("https", ignoreCase = true) || (host != "apple.com" && !host.endsWith(".apple.com"))) {
        throw WindowsAuthException("auth: unexpected $label URL \"$raw\"")
    }
    return raw
}

@Suppress("UNCHECKED_CAST")
private fun asMap(value: Any?): Map<String, Any?>? =
    (value as? Map<*, *>)?.entries?.associate { (k, v) -> k.toString() to v }

private fun firstMessage(doc: Map<String, Any?>, label: String): Map<String, Any?> =
    asMap(doc["Response"]) ?: throw WindowsAuthException("auth: $label missing Response")

private fun checkProvisioningStatus(started: Map<String, Any?>, label: String) {
    val status = asMap(started["Status"]) ?: return
    val ec = WindowsSupport.cleanCode(status["ec"])
    if (ec.isNotEmpty() && ec != "0") throw WindowsAuthException("auth: $label rejected (ec=$ec)")
}

/**
 * Go `ProvisionStoreWithOptions`: provisions a fresh Store ADI device profile (Android-style
 * metadata, 272-byte secondary block) through the Store URL bag, GSA lookup and the
 * `amd-finish-provisioning` exchange. Returns a ready-to-use profile for
 * [establishWindowsSession].
 */
suspend fun provisionStoreDevice(
    http: AmHttpClient? = null,
    identity: DeviceIdentity,
    storefront: String = DEFAULT_STOREFRONT,
    nowMs: Long? = null,
): AdiWindowsProfile {
    val client = http ?: HttpUrlConnectionClient()
    val aid = identity.AndroidID
    if (aid.isEmpty()) throw WindowsAuthException("auth: store provisioning needs an android id")
    val hwHash = try {
        identity.HardwareHash()
    } catch (e: Exception) {
        throw WindowsAuthException("auth: invalid store device identity: ${e.message}", cause = e)
    }
    val storeGUID = StoreGUIDFromAndroidID(aid)
    val deviceID = identity.DeviceID.ifEmpty { DeviceIDFromAndroidID(aid) }
    val effectiveStorefront = storefront.ifEmpty { DEFAULT_STOREFRONT }
    val now = nowMs?.takeIf { it != 0L } ?: nowMillis()
    val storeAgent = AndroidUserAgent(aid)
    val (locale, tzName) = storefrontRegion(effectiveStorefront)
    val localUserHash = AmEncoding.toHex(AmCrypto.sha256(deviceID.encodeToByteArray()))

    val adiHeaders = linkedMapOf(
        "User-Agent" to storeAgent,
        "Content-Type" to "application/x-apple-plist",
        "Accept-Language" to locale.replace('_', '-'),
    )
    val controlHeaders = linkedMapOf(
        "User-Agent" to STORE_PROVISIONING_CONTROL_UA,
        "Content-Type" to "application/x-www-form-urlencoded",
        "X-Mme-Device-Id" to deviceID,
        "X-Apple-I-MD-LU" to localUserHash,
        "X-Apple-Client-App-Name" to "Music",
        "X-Apple-I-Client-Time" to WindowsSupport.formatIsoUtc(now),
        "X-Apple-I-TimeZone" to tzName,
        "X-Apple-Locale" to locale,
        "X-MMe-Client-Info" to AndroidClientInfo(aid),
    )

    val bagResp = try {
        WindowsSupport.doHttp(client, "GET", STORE_BAG_URL, adiHeaders, null)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw WindowsAuthException("auth: bag request: ${WindowsSupport.transportMessage(e)}", cause = e)
    }
    if (bagResp.status != 200) throw WindowsAuthException("auth: bag request failed (HTTP ${bagResp.status})", httpStatus = bagResp.status)
    val rawBag = try {
        WindowsSupport.decodePlistOrJSON(bagResp.body)
    } catch (e: Exception) {
        throw WindowsAuthException("auth: decode bag: ${e.message}", cause = e)
    }
    val bag = asMap(rawBag["urlBag"]) ?: rawBag
    val finishURL = requireAppleHttps((bag["amd-finish-provisioning"] as? String).orEmpty().trim(), "amd-finish-provisioning")

    val lookupResp = try {
        WindowsSupport.doHttp(client, "GET", WINDOWS_GSA_LOOKUP_URL, controlHeaders, null)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw WindowsAuthException("auth: GSA lookup: ${WindowsSupport.transportMessage(e)}", cause = e)
    }
    if (lookupResp.status != 200) throw WindowsAuthException("auth: GSA lookup failed (HTTP ${lookupResp.status})", httpStatus = lookupResp.status)
    val lookup = try {
        WindowsSupport.decodePlistOrJSON(lookupResp.body)
    } catch (e: Exception) {
        throw WindowsAuthException("auth: decode GSA lookup: ${e.message}", cause = e)
    }
    val urls = asMap(lookup["urls"])
    val startURL = requireAppleHttps((urls?.get("midStartProvisioning") as? String).orEmpty().trim(), "midStartProvisioning")

    val emptyReq = WindowsSupport.encodePlistXml(
        linkedMapOf("Header" to emptyMap<String, Any?>(), "Request" to emptyMap<String, Any?>()),
    )
    val startResp = try {
        WindowsSupport.doHttp(client, "POST", startURL, controlHeaders, emptyReq)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw WindowsAuthException("auth: start provisioning: ${WindowsSupport.transportMessage(e)}", cause = e)
    }
    if (startResp.status != 200) throw WindowsAuthException("auth: start provisioning failed (HTTP ${startResp.status})", httpStatus = startResp.status)
    val startDoc = try {
        WindowsSupport.decodePlistOrJSON(startResp.body)
    } catch (e: Exception) {
        throw WindowsAuthException("auth: decode start provisioning: ${e.message}", cause = e)
    }
    val started = firstMessage(startDoc, "start provisioning")
    checkProvisioningStatus(started, "start provisioning")
    val spim = try {
        WindowsSupport.extractBytesField(started, "spim")
    } catch (e: WindowsAuthException) {
        throw e
    } catch (e: Exception) {
        throw WindowsAuthException(e.message ?: "auth: invalid spim", cause = e)
    }

    val session = try {
        newStoreProvisioningSession(
            spim,
            AmCrypto.secureRandomBytes(64),
            hwHash,
            BodyEntropy(
                sessionRandom = AmCrypto.secureRandomBytes(32),
                firstNonce = AmCrypto.secureRandomBytes(20),
                secondNonce = AmCrypto.secureRandomBytes(20),
                padding = AmCrypto.secureRandomBytes(12),
            ),
            AmCrypto.secureRandomBytes(16),
            Math.floorDiv(now, 1000L).toUInt(),
        )
    } catch (e: Exception) {
        throw WindowsAuthException(e.message ?: "auth: invalid provisioning start reply", cause = e)
    }

    val finishReq = WindowsSupport.encodePlistXml(
        linkedMapOf(
            "clientData" to AmEncoding.base64Encode(session.request()),
            "guid" to storeGUID,
        ),
    )
    val finishResp = try {
        WindowsSupport.doHttp(client, "POST", finishURL, adiHeaders, finishReq)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw WindowsAuthException("auth: finish provisioning: ${WindowsSupport.transportMessage(e)}", cause = e)
    }
    if (finishResp.status != 200) throw WindowsAuthException("auth: finish provisioning failed (HTTP ${finishResp.status})", httpStatus = finishResp.status)
    val finished = try {
        WindowsSupport.decodePlistOrJSON(finishResp.body)
    } catch (e: Exception) {
        throw WindowsAuthException("auth: decode finish provisioning: ${e.message}", cause = e)
    }
    val trustKey: ByteArray
    val settingInfo: ByteArray
    try {
        trustKey = WindowsSupport.extractBytesField(finished, "transportKey")
        settingInfo = WindowsSupport.extractBytesField(finished, "settingInfo")
    } catch (e: WindowsAuthException) {
        throw e
    } catch (e: Exception) {
        throw WindowsAuthException(e.message ?: "auth: invalid finish provisioning reply", cause = e)
    }
    val state = try {
        session.finish(settingInfo, trustKey)
    } catch (e: Exception) {
        throw WindowsAuthException(e.message ?: "auth: invalid store provisioning state", cause = e)
    }
    val metadata = DeviceProfile(
        storefront = effectiveStorefront,
        platformName = "store",
        deviceId = deviceID,
        androidId = aid,
        guid = identity.GUID,
        storeGuid = storeGUID,
        userAgent = storeAgent,
        localUserHash = localUserHash,
        routingInfo = "",
        state = state.toAdiStateRecord(),
    )
    return AdiWindowsProfile(metadata, state, localUserHash = localUserHash, routingInfo = "")
}
