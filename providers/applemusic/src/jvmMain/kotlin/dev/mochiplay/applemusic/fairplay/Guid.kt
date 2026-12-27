package dev.mochiplay.applemusic.fairplay

/** Default F2 segment used by [BuildGUID] when not overridden. */
const val DefaultF2 = "00000000000000"

/** F2 value observed on the verified device/library. */
const val ObservedF2 = "97cccc9966e22c"

private const val zeroSeg14 = "00000000000000"
private val segmentLengths = intArrayOf(36, 14, 14, 14, 14, 14)

/** Validates that androidID is exactly 16 hex characters (case is preserved because it is hashed verbatim). */
fun normalizeAndroidID(androidID: String): String {
    if (androidID.length != 16) {
        fail("kotone: android_id must be exactly 16 hex characters, got \"$androidID\"")
    }
    for (i in 0 until 16) {
        val c = androidID[i]
        val ok = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
        if (!ok) fail("kotone: android_id must be exactly 16 hex characters, got \"$androidID\"")
    }
    return androidID
}

/** Segment f4 = sha1(androidID ASCII)[-14:] as 14 lowercase hex chars. */
fun f4(androidID: String): String {
    normalizeAndroidID(androidID)
    val sum = sha1(androidID.toByteArray(Charsets.UTF_8))
    val hx = hexEncode(sum)
    return hx.substring(hx.length - 14)
}

private fun checkSegment14(value: String, name: String): String {
    if (value.length != 14) {
        fail("kotone: $name must be exactly 14 printable ASCII characters other than '.', got \"$value\"")
    }
    for (i in 0 until 14) {
        val c = value[i].code
        if (c < 0x21 || c > 0x7e || value[i] == '.') {
            fail("kotone: $name must be exactly 14 printable ASCII characters other than '.', got \"$value\"")
        }
    }
    return value
}

/**
 * Builds the full 111-character GUID for [androidID].
 * When [f2] or [conf2] is empty, all-zero 14-char segments are used.
 */
fun BuildGUID(androidID: String, f2: String = "", conf2: String = ""): String {
    val aid = normalizeAndroidID(androidID)
    val f2Norm = checkSegment14(if (f2.isEmpty()) DefaultF2 else f2, "f2")
    val f3 = checkSegment14(if (conf2.isEmpty()) zeroSeg14 else conf2, "conf2")
    val f1Bytes = f1(aid)
    val f4Str = f4(aid)
    return listOf(hexEncode(f1Bytes), f2Norm, f3, f4Str, zeroSeg14, zeroSeg14).joinToString(".")
}

/** Holds the 6 dot-separated segments of a 111-character GUID. */
data class GUIDSegments(
    val f1: String,
    val F2: String,
    val F3: String,
    val f4: String,
    val F5: String,
    val F6: String,
)

/** Splits a 111-character GUID into its six segments and validates lengths. */
fun ParseGUID(guid: String): GUIDSegments {
    val parts = guid.split(".")
    if (parts.size != 6) fail("kotone: a GUID has 6 dot-separated segments, got ${parts.size}")
    for (i in parts.indices) {
        if (parts[i].length != segmentLengths[i]) {
            fail("kotone: GUID segment ${i + 1} has length ${parts[i].length}, want ${segmentLengths[i]}")
        }
    }
    return GUIDSegments(parts[0], parts[1], parts[2], parts[3], parts[4], parts[5])
}

/** Checks that guid's f1 and f4 match androidID; returns false on mismatch. */
fun VerifyGUID(guid: String, androidID: String): Boolean {
    val aid = normalizeAndroidID(androidID)
    val seg = ParseGUID(guid)
    val expF1 = hexEncode(f1(aid))
    val expF4 = f4(aid)
    if (!seg.f1.equals(expF1, ignoreCase = true)) return false
    if (!seg.f4.equals(expF4, ignoreCase = true)) return false
    return true
}
