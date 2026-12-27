package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.platform.amIdentityHashCode
import dev.mochiplay.applemusic.internal.http.createDefaultAmHttpClient

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import kotlinx.coroutines.CancellationException

/**
 * Concrete [WindowsAdiProfile] backed by the ported ADI state (`StateBody`) and the
 * shared ADI/GrandSlam crypto helpers (adi.go, gsa_adi, windows_adi, tables). Used by
 * [provisionWindowsDevice] and suitable as the adapter type for persisted profiles.
 */
class AdiWindowsProfile(
    override val metadata: DeviceProfile,
    val state: StateBody,
    override val localUserHash: String = metadata.localUserHash,
    override val routingInfo: String = metadata.routingInfo,
) : WindowsAdiProfile {
    override val profileKind: ULong get() = state.profile
    override val profileData: ByteArray get() = state.profileData
    override val secondaryLength: Int get() = state.secondary.size
    override val deviceId: String get() = metadata.deviceId

    override fun machineIdHeader(): String = machineIDHeader(profileData)

    /** Go `DeviceProfile.OTPHeader(unixSeconds)`: Store AMD or Windows GrandSlam I-MD envelope. */
    override fun otpHeader(unixSeconds: Long): String {
        val seed = state.seed()
        val counter = timeCounter(unixSeconds)
        return when (state.profile) {
            ADI_PROFILE_STORE_KIND -> {
                val deviceKey = decodeStoreDeviceKey(decodeStoreSecondary(state.secondary))
                encodeOTPHeader(generateStoreOTP(seed, counter, deviceKey), false, 1)
            }
            ADI_PROFILE_GRANDSLAM_KIND -> when (state.secondary.size) {
                ADI_WINDOWS_SECONDARY_SIZE -> {
                    val deviceKey = decodeWindowsDeviceKey(state.secondary)
                    encodeOTPHeader(generateWindowsOTP(seed, counter, deviceKey), true, platformWindows.toInt())
                }
                else -> throw IllegalArgumentException(
                    "auth: device key decoding is not implemented for a ${state.secondary.size}-byte GSA profile",
                )
            }
            else -> throw IllegalArgumentException("auth: unsupported ADI profile 0x${state.profile.toString(16)}")
        }
    }

    /** Go `DeviceProfile.anisetteHeaders(unixSeconds)`. */
    override fun anisetteHeaders(unixSeconds: Long): Map<String, String> {
        if (state.profile != ADI_PROFILE_GRANDSLAM_KIND) {
            throw WindowsAuthException("auth: AnisetteHeaders requires a GrandSlam ADI profile")
        }
        val otp = otpHeader(unixSeconds)
        val env = clientEnvironmentFor(metadata.platformName)
        val headers = LinkedHashMap<String, String>()
        headers["X-Apple-I-MD"] = otp
        headers["X-Apple-I-MD-M"] = machineIdHeader()
        headers["X-Apple-I-Client-Time"] = WindowsSupport.formatIsoUtc(unixSeconds * 1000L)
        headers["X-Apple-I-TimeZone"] = "UTC"
        headers["X-Apple-Locale"] = "en_US"
        headers["X-MMe-Client-Info"] = env.clientInfo
        headers["X-Apple-Client-App-Name"] = env.appName
        headers["User-Agent"] = env.userAgent
        if (routingInfo.isNotEmpty()) headers["X-Apple-I-MD-RINFO"] = routingInfo
        if (deviceId.isNotEmpty()) headers["X-Mme-Device-Id"] = deviceId
        if (localUserHash.isNotEmpty()) headers["X-Apple-I-MD-LU"] = localUserHash
        return headers
    }

    /** Persists this profile as metadata + ADI state record (Go `DeviceProfile` marshal shape). */
    fun toDeviceProfile(): DeviceProfile = metadata.copy(
        localUserHash = localUserHash,
        routingInfo = routingInfo,
        state = state.toAdiStateRecord(),
    )

    companion object {
        /**
         * Rebuilds a working profile from persisted metadata + ADI state record.
         * Throws [WindowsAuthException] when no state is attached or the state record is invalid.
         */
        fun fromDeviceProfile(profile: DeviceProfile): AdiWindowsProfile {
            val record = profile.state ?: throw WindowsAuthException("auth: device profile has no ADI state")
            val body = try {
                record.toStateBody()
            } catch (e: IllegalArgumentException) {
                throw WindowsAuthException(e.message ?: "auth: invalid ADI state", cause = e)
            }
            return AdiWindowsProfile(
                metadata = profile,
                state = body,
                localUserHash = profile.localUserHash,
                routingInfo = profile.routingInfo,
            )
        }

        /** Wraps an in-memory [StateBody] after validating it; identity fields default to [metadata]'s. */
        fun fromStateBody(
            stateBody: StateBody,
            metadata: DeviceProfile = DeviceProfile(),
            localUserHash: String = metadata.localUserHash,
            routingInfo: String = metadata.routingInfo,
        ): AdiWindowsProfile {
            try {
                stateBody.validate()
            } catch (e: IllegalArgumentException) {
                throw WindowsAuthException(e.message ?: "auth: invalid ADI state", cause = e)
            }
            return AdiWindowsProfile(metadata, stateBody, localUserHash, routingInfo)
        }
    }
}

/** Go `windowsProvisionOptions` (nowMs returns epoch milliseconds). */
data class WindowsProvisionOptions(
    val deviceId: String = "",
    val localUserHash: String = "",
    val hardware: ByteArray? = null,
    val machineGuid: String = "",
    val storefront: String = "",
    val nowMs: Long? = null,
    val startUrl: String = "",
    val finishUrl: String = "",
    val startHeaders: Map<String, String> = emptyMap(),
) {
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = amIdentityHashCode(this)
}

private fun extractProvisionBytes(doc: Map<String, Any?>, key: String): ByteArray = try {
    WindowsSupport.extractBytesField(doc, key)
} catch (e: WindowsAuthException) {
    throw e
} catch (e: Exception) {
    throw WindowsAuthException(e.message ?: "auth: missing binary field \"$key\"", cause = e)
}

private fun decodeProvisionReply(body: ByteArray, label: String): Map<String, Any?> = try {
    WindowsSupport.decodePlistOrJSON(body)
} catch (e: Exception) {
    throw WindowsAuthException("auth: decode $label: ${e.message}", cause = e)
}

/**
 * Go `provisionWindowsDevice`: provisions a fresh Windows GrandSlam ADI device profile
 * (platform=2, 208-byte secondary) via GSA StartProvisioning/EndProvisioning over [http].
 * Starts with the Windows control headers, converts the signed SPIM/PTM replies through the
 * ported [newGrandSlamProvisioningSession], and returns the resulting [AdiWindowsProfile].
 */
suspend fun provisionWindowsDevice(
    http: AmHttpClient?,
    opts: WindowsProvisionOptions = WindowsProvisionOptions(),
): AdiWindowsProfile {
    val client = http ?: createDefaultAmHttpClient()
    val now = opts.nowMs?.takeIf { it != 0L } ?: nowMillis()
    val storefront = opts.storefront.ifEmpty { DEFAULT_STOREFRONT }
    var deviceId = opts.deviceId.trim().uppercase()
    if (deviceId.isEmpty()) deviceId = randomUUIDv4Upper()
    var luHash = opts.localUserHash.trim().uppercase()
    if (luHash.isEmpty()) luHash = AccountAesUtil.encodeHex(AmCrypto.secureRandomBytes(32)).uppercase()
    val hw = opts.hardware?.takeIf { it.isNotEmpty() }
        ?: AmCrypto.sha1(("hiro:win-hardware:v1:" + deviceId).encodeToByteArray())
    if (hw.size != 20) throw WindowsAuthException("auth: windows hardware hash must be 20 bytes, got ${hw.size}")
    var machineGuid = opts.machineGuid.trim()
    if (machineGuid.isEmpty()) machineGuid = windowsMachineGUID(hw)

    val env = clientEnvironmentFor("windows")
    val control = LinkedHashMap<String, String>()
    control["User-Agent"] = env.userAgent
    control["Content-Type"] = "application/x-www-form-urlencoded"
    control["X-Mme-Device-Id"] = deviceId
    control["X-Apple-I-MD-LU"] = luHash
    control["X-MMe-Client-Info"] = env.clientInfo
    control["X-Apple-Client-App-Name"] = env.appName
    control["X-Apple-I-Client-Time"] = WindowsSupport.formatIsoUtc(now)
    control["X-Apple-I-TimeZone"] = "UTC"
    control["X-Apple-Locale"] = "en_US"
    control.putAll(opts.startHeaders)

    var startUrl = opts.startUrl.trim()
    var finishUrl = opts.finishUrl.trim()
    if (startUrl.isEmpty() || finishUrl.isEmpty()) {
        val lookupResp = try {
            WindowsSupport.doHttp(client, "GET", WINDOWS_GSA_LOOKUP_URL, control, null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw WindowsAuthException("auth: windows GSA lookup: ${WindowsSupport.transportMessage(e)}", cause = e)
        }
        if (lookupResp.status != 200) {
            throw WindowsAuthException("auth: windows GSA lookup failed (HTTP ${lookupResp.status})", httpStatus = lookupResp.status)
        }
        val lookup = decodeProvisionReply(lookupResp.body, "windows GSA lookup")
        val urls = lookup["urls"] as? Map<*, *>
        if (startUrl.isEmpty()) startUrl = (urls?.get("midStartProvisioning") as? String).orEmpty()
        if (finishUrl.isEmpty()) finishUrl = (urls?.get("midFinishProvisioning") as? String).orEmpty()
    }
    if (startUrl.isEmpty() || finishUrl.isEmpty()) {
        throw WindowsAuthException("auth: windows provisioning endpoints are missing")
    }

    val emptyReq = WindowsSupport.encodePlistXml(
        linkedMapOf("Header" to emptyMap<String, Any?>(), "Request" to emptyMap<String, Any?>()),
    )
    val startResp = try {
        WindowsSupport.doHttp(client, "POST", startUrl, control, emptyReq)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw WindowsAuthException("auth: windows start provisioning: ${WindowsSupport.transportMessage(e)}", cause = e)
    }
    if (startResp.status != 200) {
        throw WindowsAuthException("auth: windows start provisioning failed (HTTP ${startResp.status})", httpStatus = startResp.status)
    }
    val startDoc = decodeProvisionReply(startResp.body, "windows start provisioning")
    val started = asMapOrNull(startDoc["Response"]) ?: throw WindowsAuthException("auth: windows start provisioning missing Response")
    val startStatus = asMapOrNull(started["Status"])
    if (startStatus != null) {
        val ec = WindowsSupport.cleanCode(startStatus["ec"])
        if (ec.isNotEmpty() && ec != "0") throw WindowsAuthException("auth: windows start provisioning rejected (ec=$ec)")
    }
    val spim = extractProvisionBytes(started, "spim")

    val selRand = AmCrypto.secureRandomBytes(64)
    val sessRand = AmCrypto.secureRandomBytes(32)
    val n1 = AmCrypto.secureRandomBytes(20)
    val n2 = AmCrypto.secureRandomBytes(20)
    val pad = AmCrypto.secureRandomBytes(12)
    val nonce = AmCrypto.secureRandomBytes(16)
    val sess = try {
        newGrandSlamProvisioningSession(
            spim, selRand, hw,
            BodyEntropy(sessionRandom = sessRand, firstNonce = n1, secondNonce = n2, padding = pad),
            nonce, now.floorDiv(1000L).toUInt(), platformWindows,
        )
    } catch (e: IllegalArgumentException) {
        throw WindowsAuthException(e.message ?: "auth: invalid provisioning start reply", cause = e)
    }

    val finishReq = WindowsSupport.encodePlistXml(
        linkedMapOf(
            "Header" to emptyMap<String, Any?>(),
            "Request" to linkedMapOf<String, Any?>("cpim" to AccountAesUtil.encodeBase64(sess.request())),
        ),
    )
    val finishResp = try {
        WindowsSupport.doHttp(client, "POST", finishUrl, control, finishReq)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw WindowsAuthException("auth: windows finish provisioning: ${WindowsSupport.transportMessage(e)}", cause = e)
    }
    if (finishResp.status != 200) {
        throw WindowsAuthException("auth: windows finish provisioning failed (HTTP ${finishResp.status})", httpStatus = finishResp.status)
    }
    val finishDoc = decodeProvisionReply(finishResp.body, "windows finish provisioning")
    val finished = asMapOrNull(finishDoc["Response"]) ?: throw WindowsAuthException("auth: windows finish provisioning missing Response")
    val finishStatus = asMapOrNull(finished["Status"])
    if (finishStatus != null) {
        val ec = WindowsSupport.cleanCode(finishStatus["ec"])
        if (ec.isNotEmpty() && ec != "0") throw WindowsAuthException("auth: windows finish provisioning rejected (ec=$ec)")
    }
    val trustKey = extractProvisionBytes(finished, "tk")
    val ptm = extractProvisionBytes(finished, "ptm")
    if (trustKey.size != 16) throw WindowsAuthException("auth: trust key must be 16 bytes")
    val routingInfo = WindowsSupport.stringField(finished, "X-Apple-I-MD-RINFO").trim()
    if (routingInfo.isEmpty()) throw WindowsAuthException("auth: windows finish provisioning missing X-Apple-I-MD-RINFO")
    val state = try {
        sess.finish(ptm, trustKey)
    } catch (e: IllegalArgumentException) {
        throw WindowsAuthException(e.message ?: "auth: invalid provisioning finish reply", cause = e)
    }
    val metadata = DeviceProfile(
        androidId = "",
        guid = machineGuid,
        storefront = storefront,
        storeGuid = "",
        deviceId = deviceId,
        userAgent = "",
        platformName = "windows",
        localUserHash = luHash,
        routingInfo = routingInfo,
        state = state.toAdiStateRecord(),
    )
    return AdiWindowsProfile(metadata, state, localUserHash = luHash, routingInfo = routingInfo)
}

private fun asMapOrNull(value: Any?): Map<String, Any?>? {
    if (value !is Map<*, *>) return null
    val out = LinkedHashMap<String, Any?>()
    for ((k, v) in value) if (k is String) out[k] = v
    return out
}
