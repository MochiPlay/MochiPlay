package dev.mochiplay.applemusic.mp4

import kotlin.text.CharacterCodingException
import kotlin.time.Instant

private const val MAC_EPOCH_UNIX_OFFSET = 2_082_844_800L
private const val MAX_PACKAGE_MOOV_BYTES = 64 * 1024 * 1024

/** Source container creation time and the software named by udta/swre. */
data class PackageInfo(val packagedAt: Instant? = null, val packager: String = "")

/** Read a raw moov box, including its header. An absent or malformed moov yields empty metadata. */
fun extractPackageInfo(moovBytes: ByteArray): PackageInfo {
    return try {
        val moov = scanBoxes(moovBytes).firstOrNull() ?: return PackageInfo()
        if (moov.type != "moov") return PackageInfo()
        requireClearMedia(listOf(moov))
        moov.packageInfo()
    } catch (_: IllegalArgumentException) {
        PackageInfo()
    }
}

/** Find moov without copying any mdat or artwork payloads. */
fun readPackageInfo(bytes: ByteArray): PackageInfo {
    val moov = requireNotNull(scanBoxes(bytes).firstOrNull { it.type == "moov" }) { "mp4: missing moov" }
    require(moov.size <= MAX_PACKAGE_MOOV_BYTES) { "mp4: moov box size ${moov.size} out of bounds" }
    requireClearMedia(listOf(moov))
    return moov.packageInfo()
}

private fun IsoBox.packageInfo(): PackageInfo {
    var created: Instant? = null
    var software = ""
    for (box in children()) {
        when (box.type) {
            "mvhd" -> if (created == null) created = box.creationTime()
            "udta" -> if (software.isEmpty()) {
                for (item in box.children()) {
                    if (item.type != "swre") continue
                    software = item.packagerName()
                    if (software.isNotEmpty()) break
                }
            }
        }
        if (created != null && software.isNotEmpty()) break
    }
    return PackageInfo(created, software)
}

private fun IsoBox.creationTime(): Instant? {
    if (payloadSize < 8) return null
    val macSeconds = when (version) {
        0 -> u32(4)
        1 -> if (payloadSize >= 12) i64(4) else return null
        else -> return null
    }
    if (macSeconds <= 0) return null
    val seconds = macSeconds - MAC_EPOCH_UNIX_OFFSET
    return Instant.fromEpochSeconds(seconds).takeIf { it.epochSeconds == seconds }
}

private fun IsoBox.packagerName(): String {
    val prefix = when {
        payloadSize >= 6 && i32(0) == 0 -> 6 // FullBox header and packed ISO-639 language
        payloadSize >= 2 && packedLanguage(u16(0)) -> 2
        else -> 0
    }
    val start = payloadStart + prefix
    var stop = start
    while (stop < end && bytes[stop].toInt() != 0) stop++
    return try {
        bytes.decodeToString(start, stop, throwOnInvalidSequence = true).trim()
    } catch (_: CharacterCodingException) {
        ""
    }
}

// Don't mistake two printable characters at the start of an unprefixed name for a language.
private fun packedLanguage(code: Int): Boolean {
    if (code ushr 8 in 0x20..0x7e && (code and 255) in 0x20..0x7e) return false
    return code ushr 10 in 1..26 && ((code ushr 5) and 31) in 1..26 && (code and 31) in 1..26
}
