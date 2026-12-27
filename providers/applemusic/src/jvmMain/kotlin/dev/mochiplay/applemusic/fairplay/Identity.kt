package dev.mochiplay.applemusic.fairplay

// FNV-1a 64 offset basis matching wrapper/Hiro verbatim (not standard 14695981039346656037).
private const val fnv1a64OffsetBasis: Long = 1469598103934665603L
private const val fnv1a64Prime: Long = 1099511628211L

/** The Android Music deviceInfo prefix. */
const val DeviceInfoPrefix = "amp/5.0.2/Android/10/Pixel 8/7663314/en-US/en-US"

private const val androidUASalt = "hiro:ua-model:v1:"
private val androidUADTRe = Regex("^(Music/\\S+\\s+Android/.*)\\(dt:(\\d+)\\)$")

/** Holds derived or imported Android device identifiers. */
data class DeviceIdentity(
    val AndroidID: String,
    val GUID: String,
    val DeviceID: String,
    val Origin: String = "",
) {
    /** Returns the 36-hex first segment of the GUID. */
    fun F1Segment(): String = GUID.substringBefore(".")

    /** Returns the slash-separated amp device info string. */
    fun DeviceInfo(): String = DeviceInfoPrefix + "/" + AndroidID

    /** Returns the 20-byte hardware hash derived from AndroidID. */
    fun HardwareHash(): ByteArray = HardwareHashFromAndroidID(AndroidID)
}

/** Derives a 16-char lowercase hex android_id from username. */
fun AndroidIDFromUsername(username: String): String {
    if (username.isEmpty()) fail("kotone: username must not be empty")
    var h = fnv1a64OffsetBasis
    val bytes = username.toByteArray(Charsets.UTF_8)
    for (b in bytes) {
        h = h xor (b.toLong() and 0xFFL)
        h *= fnv1a64Prime
    }
    return String.format("%016x", h)
}

/** Derives the 12-char uppercase hex Android store GUID. */
fun StoreGUIDFromAndroidID(androidID: String): String {
    val sum = sha1("hiro:store-guid:v1:$androidID".toByteArray(Charsets.UTF_8))
    return hexEncode(sum).substring(0, 12).uppercase()
}

/** Derives the 36-char UUID-shaped store device ID. */
fun DeviceIDFromAndroidID(androidID: String): String {
    val sum = sha1("hiro:device-id:v1:$androidID".toByteArray(Charsets.UTF_8))
    val hx = hexEncode(sum).substring(0, 32)
    return hx.substring(0, 8) + "-" + hx.substring(8, 12) + "-" + hx.substring(12, 16) + "-" +
        hx.substring(16, 20) + "-" + hx.substring(20, 32)
}

/** Describes one realistic Android handset entry used to derive deterministic per-device headers. */
data class AndroidDeviceModel(
    val Model: String,
    val OSVersion: String,
    val Build: String,
    val DT: String,
)

/** Rotating table of real Android handsets aligned with Hiro's identity.ANDROID_DEVICE_MODELS (all dt:66). */
val AndroidDeviceModels: List<AndroidDeviceModel> = listOf(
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

/**
 * Rewrites legacy persisted Android Music UAs carrying a non-66 dt token back to (dt:66).
 */
fun NormalizeAndroidUserAgent(ua: String): String {
    val trimmed = ua.trim()
    if (trimmed.isEmpty()) return ua
    val m = androidUADTRe.find(trimmed) ?: return trimmed
    if (m.groupValues.size != 3 || m.groupValues[2] == "66") return trimmed
    return m.groupValues[1] + "(dt:66)"
}

/**
 * Deterministically selects an Android handset profile for androidID using
 * the exact big-endian SHA-1 modulo used by Hiro.
 */
fun AndroidDeviceModelFor(androidID: String): AndroidDeviceModel {
    val sum = sha1((androidUASalt + androidID).toByteArray(Charsets.UTF_8))
    var mod = 0
    val n = AndroidDeviceModels.size
    for (b in sum) mod = (mod * 256 + (b.toInt() and 0xFF)) % n
    return AndroidDeviceModels[mod]
}

/** Builds the per-device AMS Store User-Agent for androidID. */
fun AndroidUserAgent(androidID: String): String {
    val m = AndroidDeviceModelFor(androidID)
    return "Music/6.0 Android/" + m.OSVersion + " model/" + m.Model + " build/" + m.Build + " (dt:" + m.DT + ")"
}

/** Builds the per-device AuthKit X-MMe-Client-Info string for androidID. */
fun AndroidClientInfo(androidID: String): String {
    val m = AndroidDeviceModelFor(androidID)
    return "<" + m.Model + "> <Android;" + m.OSVersion + ";" + m.Build + "> <com.apple.AuthKit/1 (com.apple.android.music/6.0)>"
}

/** Derives a deterministic per-device 14-char lowercase hex F2 GUID segment from androidID. */
fun F2FromAndroidID(androidID: String): String {
    if (androidID.isEmpty()) fail("kotone: android_id must not be empty")
    val sum = sha1("hiro:guid-f2:v1:$androidID".toByteArray(Charsets.UTF_8))
    return hexEncode(sum).substring(0, 14)
}

/** Extracts the 14-character F2 segment from a valid 111-character GUID, or null when invalid. */
fun GUIDF2(guid: String): String? {
    if (guid.length != 111) return null
    if (guid.count { it == '.' } != 5) return null
    val parts = guid.split(".")
    if (parts.size != 6 || parts[1].length != 14) return null
    return parts[1]
}

/** Derives the 20-byte SHA-1 hardware hash. */
fun HardwareHashFromAndroidID(androidID: String): ByteArray {
    if (androidID.isEmpty()) fail("kotone: android_id must not be empty")
    return sha1("hiro:hardware:v1:$androidID".toByteArray(Charsets.UTF_8))
}

/** Constructs a [DeviceIdentity] from a 16-char lowercase hex androidID. */
fun BuildIdentity(androidID: String, f2: String = "", origin: String = ""): DeviceIdentity {
    val aid = androidID.trim()
    if (aid.length != 16) fail("kotone: android_id must be 16 lowercase hex chars, got \"$aid\"")
    for (i in 0 until 16) {
        val c = aid[i]
        if (!(c in '0'..'9' || c in 'a'..'f')) {
            fail("kotone: android_id must be 16 lowercase hex chars, got \"$aid\"")
        }
    }
    val useF2 = if (f2.isEmpty()) DefaultF2 else f2
    val useOrigin = if (origin.isEmpty()) "derived" else origin
    val guid = BuildGUID(aid, useF2, "")
    if (guid.length != 111) fail("kotone: unexpected GUID length ${guid.length}")
    return DeviceIdentity(
        AndroidID = aid,
        GUID = guid,
        DeviceID = DeviceIDFromAndroidID(aid),
        Origin = useOrigin,
    )
}

/** Derives a full [DeviceIdentity] from an Apple ID username. */
fun IdentityFromUsername(username: String): DeviceIdentity = IdentityFromUsernameWithF2(username, "")

/**
 * Derives a full [DeviceIdentity] from username, using f2 when non-empty or
 * deriving a deterministic per-device F2 otherwise.
 */
fun IdentityFromUsernameWithF2(username: String, f2: String = ""): DeviceIdentity {
    val aid = AndroidIDFromUsername(username)
    val useF2 = if (f2.isEmpty()) F2FromAndroidID(aid) else f2
    return BuildIdentity(aid, useF2, "username")
}
