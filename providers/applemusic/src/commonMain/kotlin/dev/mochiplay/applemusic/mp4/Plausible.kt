package dev.mochiplay.applemusic.mp4

const val DEFAULT_PLAUSIBLE_SAMPLE_COUNT = 8
const val MIN_ENCRYPTED_SAMPLE_LEN = 16

/**
 * Reports whether [sample] begins like a valid ALAC packet:
 * single-channel element (0) or channel-pair element (1), instance 0,
 * followed by twelve zero unused bits.
 */
fun plausibleAlac(sample: ByteArray): Boolean {
    if (sample.size < 3) return false
    val b0 = sample[0].toInt() and 0xFF
    val b1 = sample[1].toInt() and 0xFF
    val b2 = sample[2].toInt() and 0xFF
    val element = b0 ushr 5
    val instance = (b0 ushr 1) and 0xF
    val unused = ((b0 and 1) shl 11) or (b1 shl 3) or (b2 ushr 5)
    return (element == 0 || element == 1) && instance == 0 && unused == 0
}

/**
 * Reports whether [sample] begins like a valid AAC raw data block:
 * single-channel element (0) or channel-pair element (1) with instance 0.
 */
fun plausibleAac(sample: ByteArray): Boolean {
    if (sample.isEmpty()) return false
    val b0 = sample[0].toInt() and 0xFF
    val element = b0 ushr 5
    val instance = (b0 ushr 1) and 0xF
    return (element == 0 || element == 1) && instance == 0
}

fun plausibleSamples(predicate: ((ByteArray) -> Boolean)?): ((List<ByteArray>) -> Boolean)? {
    if (predicate == null) return null
    return { samples ->
        var checked = 0
        var ok = true
        for (s in samples) {
            if (checked >= DEFAULT_PLAUSIBLE_SAMPLE_COUNT) break
            if (s.size < MIN_ENCRYPTED_SAMPLE_LEN) continue
            if (!predicate(s)) {
                ok = false
                break
            }
            checked++
        }
        ok
    }
}

fun plausibilityChecker(codec: String): ((List<ByteArray>) -> Boolean)? = when (codec.trim().lowercase()) {
    "alac" -> plausibleSamples(::plausibleAlac)
    "aac", "mp4a", "aac-lc", "aac-he", "he-aac" -> plausibleSamples(::plausibleAac)
    "ec-3", "ec3", "ac-3", "ac3" -> plausibleSamples(::plausibleDolby)
    else -> null
}
