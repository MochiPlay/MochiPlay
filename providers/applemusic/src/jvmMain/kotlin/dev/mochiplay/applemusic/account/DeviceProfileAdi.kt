package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.crypto.AmEncoding

/**
 * jvmMain bridge between the persisted, JSON-safe [AdiStateRecord] on [DeviceProfile] and
 * the in-memory ADI [StateBody] consumed by the cipher/OTP/FairPlay ports.
 * Hex conventions match `StateBodyJson` / `StateBody.toJson()` (lowercase via AmEncoding.toHex).
 */

/** Encodes a [StateBody] as the serializable record attached to [DeviceProfile.state]. */
fun StateBody.toAdiStateRecord(): AdiStateRecord = AdiStateRecord(
    profile = profile,
    profileData = AmEncoding.toHex(profileData),
    secondary = AmEncoding.toHex(secondary),
    encryptedSeed = AmEncoding.toHex(encryptedSeed),
    extraData = AmEncoding.toHex(extraData),
    option = option,
)

/**
 * Decodes and validates an [AdiStateRecord] into a [StateBody].
 * Throws [IllegalArgumentException] with `auth:`-prefixed messages on bad hex or invariants.
 */
fun AdiStateRecord.toStateBody(): StateBody {
    fun decode(value: String, name: String): ByteArray = try {
        AmEncoding.fromHex(value)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("auth: invalid ADI state $name: ${e.message}", e)
    }
    val body = StateBody(
        profile = profile,
        profileData = decode(profileData, "profile_data"),
        secondary = decode(secondary, "secondary"),
        encryptedSeed = decode(encryptedSeed, "encrypted_seed"),
        extraData = decode(extraData, "extra_data"),
        option = option,
    )
    body.validate()
    return body
}

/** Returns the attached ADI state, or null when this profile carries no ADI state. */
fun DeviceProfile.toStateBody(): StateBody? = state?.toStateBody()

/** Attaches [state] to a metadata profile, replacing any previous record. */
fun DeviceProfile.withStateBody(state: StateBody): DeviceProfile = copy(state = state.toAdiStateRecord())

/** Returns a copy of this metadata profile carrying [state] and its optional identity fields. */
fun StateBody.toDeviceProfile(
    metadata: DeviceProfile = DeviceProfile(),
    localUserHash: String = metadata.localUserHash,
    routingInfo: String = metadata.routingInfo,
): DeviceProfile = metadata.copy(
    localUserHash = localUserHash,
    routingInfo = routingInfo,
    state = toAdiStateRecord(),
)

/** Go `DeviceProfile` counterpart of [AdiWindowsProfile.fromDeviceProfile]. */
fun DeviceProfile.toAdiProfile(): AdiWindowsProfile = AdiWindowsProfile.fromDeviceProfile(this)
