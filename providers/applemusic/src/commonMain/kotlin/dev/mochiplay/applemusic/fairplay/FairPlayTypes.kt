package dev.mochiplay.applemusic.fairplay

import kotlinx.serialization.Serializable

/**
 * Semantic error categories for authorized FairPlay / DRM license operations.
 */
enum class FairPlayErrorCode {
    NOT_CONFIGURED,
    CERTIFICATE_UNAVAILABLE,
    LICENSE_DENIED,
    SESSION_EXPIRED,
    DEVICE_LIMIT_REACHED,
    SUBSCRIPTION_INACTIVE,
    REGIONAL_UNAVAILABLE,
    UNSUPPORTED_KEY_SYSTEM,
    NETWORK_ERROR,
    INVALID_REQUEST,
}

class FairPlayException(
    val code: FairPlayErrorCode,
    override val message: String,
    val serverStatus: Int? = null,
    val retryAfterSeconds: Long? = null,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Capabilities reported by an officially authorized FairPlay / DRM backend adapter.
 */
@Serializable
data class FairPlayCapabilities(
    val streamingLicense: Boolean = false,
    val persistentOfflineLicense: Boolean = false,
    val videoLicense: Boolean = false,
    val keyRotation: Boolean = false,
    val liveRadioKeys: Boolean = false,
    val supportedKeySystems: Set<String> = emptySet(),
)

/**
 * Opaque certificate container supplied by the host or official FPS certificate endpoint.
 */
data class FairPlayCertificate(
    val data: ByteArray,
    val version: Int = 1,
    val expiresAtEpochMs: Long? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FairPlayCertificate) return false
        return data.contentEquals(other.data) && version == other.version && expiresAtEpochMs == other.expiresAtEpochMs
    }

    override fun hashCode(): Int {
        var r = data.contentHashCode()
        r = 31 * r + version
        r = 31 * r + (expiresAtEpochMs?.hashCode() ?: 0)
        return r
    }
}

/**
 * Identifies a content key requested for an authorized stream.
 */
@Serializable
data class ContentKeyDescriptor(
    val keyUri: String,
    val adamId: String = "",
    val keySystem: String = KEY_SYSTEM_FPS,
    val format: String = "",
    val assetId: String = "",
    val isLive: Boolean = false,
    val isVideo: Boolean = false,
    val persistent: Boolean = false,
) {
    companion object {
        const val KEY_SYSTEM_FPS = "com.apple.fps.1_0"
        const val KEY_SYSTEM_FPS_EXT = "com.apple.fps"
        const val KEY_SYSTEM_WIDEVINE = "com.widevine.alpha"
        const val KEY_SYSTEM_PLAYREADY = "com.microsoft.playready"
    }
}

/**
 * Opaque Server Playback Context (SPC) challenge produced by an authorized DRM runtime.
 */
data class SpcChallenge(
    val payload: ByteArray,
    val assetId: String,
    val keyUri: String,
    val certificateVersion: Int = 1,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SpcChallenge) return false
        return payload.contentEquals(other.payload) && assetId == other.assetId &&
            keyUri == other.keyUri && certificateVersion == other.certificateVersion
    }

    override fun hashCode(): Int {
        var r = payload.contentHashCode()
        r = 31 * r + assetId.hashCode()
        r = 31 * r + keyUri.hashCode()
        r = 31 * r + certificateVersion
        return r
    }
}

/**
 * Opaque Content Key Context (CKC) response returned by an authorized license server.
 */
data class CkcResponse(
    val payload: ByteArray,
    val leaseDurationSeconds: Long? = null,
    val renewalIntervalSeconds: Long? = null,
    val expiresAtEpochMs: Long? = null,
    val persistent: Boolean = false,
    val serverStatus: Int = 0,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CkcResponse) return false
        return payload.contentEquals(other.payload) && leaseDurationSeconds == other.leaseDurationSeconds &&
            renewalIntervalSeconds == other.renewalIntervalSeconds && expiresAtEpochMs == other.expiresAtEpochMs &&
            persistent == other.persistent && serverStatus == other.serverStatus
    }

    override fun hashCode(): Int {
        var r = payload.contentHashCode()
        r = 31 * r + (leaseDurationSeconds?.hashCode() ?: 0)
        r = 31 * r + (renewalIntervalSeconds?.hashCode() ?: 0)
        r = 31 * r + (expiresAtEpochMs?.hashCode() ?: 0)
        r = 31 * r + persistent.hashCode()
        r = 31 * r + serverStatus
        return r
    }
}

/**
 * License metadata returned for an authorized playback session.
 * Actual key material remains opaque inside the authorized DRM runtime.
 */
@Serializable
data class FairPlayLicenseInfo(
    val keyUri: String,
    val adamId: String = "",
    val keySystem: String = ContentKeyDescriptor.KEY_SYSTEM_FPS,
    val leaseExpiresAtEpochMs: Long? = null,
    val renewalAfterEpochMs: Long? = null,
    val persistent: Boolean = false,
    val offlineAllowed: Boolean = false,
    val accountId: String = "",
    val storefront: String = "",
)

/**
 * Playback dispatch metadata for an authorized stream resolved via an official backend.
 */
@Serializable
data class FairPlayDispatchRequest(
    val adamId: String,
    val accountId: String = "",
    val storefront: String = "",
    val keySystem: String = ContentKeyDescriptor.KEY_SYSTEM_FPS,
    val isVideo: Boolean = false,
    val isLive: Boolean = false,
    val preferredQuality: String = "lossless",
    val persistent: Boolean = false,
)

@Serializable
data class FairPlayDispatchResult(
    val playlistUrl: String,
    val licenseUrl: String? = null,
    val keySystem: String = ContentKeyDescriptor.KEY_SYSTEM_FPS,
    val codec: String = "",
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val bitrate: Int = 0,
    val spatial: Boolean = false,
    val durationMs: Long = 0L,
    val persistent: Boolean = false,
    val licenseInfo: FairPlayLicenseInfo? = null,
    val headers: Map<String, String> = emptyMap(),
)
