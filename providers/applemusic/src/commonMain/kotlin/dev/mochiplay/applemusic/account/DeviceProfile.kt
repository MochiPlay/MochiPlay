package dev.mochiplay.applemusic.account

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Persisted ADI state carried by a provisioned device profile. Field names and hex encoding
 * match Go `stateBodyJSON` / `StateBodyJson` (profile_data, secondary, encrypted_seed and
 * extra_data are lowercase hex strings; `profile` serializes as a full unsigned decimal).
 * The record is inert data; conversion, validation and OTP derivation live in jvmMain.
 */
@Serializable
data class AdiStateRecord(
    val profile: ULong = 0uL,
    @SerialName("profile_data") val profileData: String = "",
    val secondary: String = "",
    @SerialName("encrypted_seed") val encryptedSeed: String = "",
    @SerialName("extra_data") val extraData: String = "",
    val option: Int? = null,
)

/**
 * Local device metadata plus optional persisted ADI fields (Go `deviceProfileJSON`).
 * Defaults keep existing constructors source-compatible; `state == null` means no ADI
 * state is attached yet. [toString] deliberately prints only non-sensitive metadata.
 */
@Serializable
data class DeviceProfile(
    val storefront: String = "",
    @SerialName("platform_name") val platformName: String = "",
    @SerialName("device_id") val deviceId: String = "",
    @SerialName("android_id") val androidId: String = "",
    val guid: String = "",
    @SerialName("store_guid") val storeGuid: String = "",
    @SerialName("user_agent") val userAgent: String = "",
    @SerialName("local_user_hash") val localUserHash: String = "",
    @SerialName("routing_info") val routingInfo: String = "",
    val state: AdiStateRecord? = null,
) {
    val region: String get() = regionFromStorefront(storefront)

    override fun toString(): String = "DeviceProfile(region=$region)"
}
