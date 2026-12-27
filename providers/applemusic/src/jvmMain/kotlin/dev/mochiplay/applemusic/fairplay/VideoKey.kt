package dev.mochiplay.applemusic.fairplay

// ExtendedCK video key schedule derivation, port of video_key.go.

const val extendedVideoPayloadLen = 448
const val videoKeyScheduleMod = 444
const val videoKeyScheduleIters = 445
const val videoKeyScheduleRounds = 10
const val videoKeyScheduleWords = 104
const val videoKeyBasisWords = 8

// videoKeyMultiplierBase64 encodes the 890 little-endian uint32 multiplier
// tables (445 forward and 445 backward), packed as <890I.
private const val videoKeyMultiplierBase64: String =
    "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"

private class VideoKeyMultipliers(val fwd: IntArray, val rev: IntArray)

private val videoKeyTables: VideoKeyMultipliers by lazy {
    val raw = try {
        base64StdDecode(videoKeyMultiplierBase64)
    } catch (e: Exception) {
        throw IllegalStateException("fairplay: decode video key multiplier table: ${e.message}", e)
    }
    if (raw.size != 890 * 4) fail("fairplay: decode video key multiplier table: length ${raw.size}")
    val all = IntArray(890) { getU32LE(raw, it * 4) }
    VideoKeyMultipliers(all.copyOfRange(0, 445), all.copyOfRange(445, 890))
}

/** Returns the forward/backward multiplier tables used by [deriveVideoKey]. */
fun videoKeyMultiplierTables(): Pair<IntArray, IntArray> {
    val t = videoKeyTables
    return Pair(t.fwd, t.rev)
}

/**
 * Derives the 16-byte HLS video AES key from a decrypted 448-byte ExtendedCK payload.
 * Failures throw [FairPlayError] with kind [FairPlayErrorKind.EXTENDED_CK_PAYLOAD].
 */
fun deriveVideoKey(extendedPayload: ByteArray): ByteArray {
    if (extendedPayload.size != extendedVideoPayloadLen) {
        throw FairPlayError(
            FairPlayErrorKind.EXTENDED_CK_PAYLOAD,
            "fairplay: invalid ExtendedCK payload: payload length must be $extendedVideoPayloadLen bytes, got ${extendedPayload.size}",
        )
    }
    val (fwd, rev) = videoKeyMultiplierTables()
    val buf = extendedPayload.copyOf()
    // Forward pass mutates overlapping little-endian uint32 words at byte offsets 0..444.
    for (idx in 0 until videoKeyScheduleIters) {
        val word = getU32LE(buf, idx)
        putU32LE(buf, idx, word * fwd[idx])
    }
    // Backward pass mutates overlapping big-endian uint32 words at byte offsets 444..0.
    for (idx in 0 until videoKeyScheduleIters) {
        val pos = videoKeyScheduleIters - 1 - idx
        val word = getU32BE(buf, pos)
        putU32BE(buf, pos, word * rev[idx])
    }
    val v1 = getU16LE(buf, 446) % videoKeyScheduleMod
    val v2 = getU16LE(buf, 444) % videoKeyScheduleMod
    val words = IntArray(videoKeyScheduleWords)
    for (k in 0 until videoKeyScheduleWords) {
        val w0 = u8(buf[modIndex(v1 + (4 * k + 6) * v2)])
        val w1 = u8(buf[modIndex(v1 + (4 * k + 5) * v2)])
        val w2 = u8(buf[modIndex(v1 + (4 * k + 4) * v2)])
        val w3 = u8(buf[modIndex(v1 + (4 * k + 3) * v2)])
        words[k] = (w0 shl 24) or (w1 shl 16) or (w2 shl 8) or w3
    }
    val basis = IntArray(videoKeyBasisWords) { j ->
        u8(buf[modIndex(v1 - (10 + j) * v2)]) xor u8(buf[modIndex(v1 - (18 + j) * v2)])
    }
    val basisLUT = IntArray(256)
    val seen = BooleanArray(256)
    var seenCount = 0
    for (x in 0 until 256) {
        var value = 0
        for (bit in 0 until 8) {
            if ((x ushr (7 - bit)) and 1 != 0) value = value xor basis[bit]
        }
        basisLUT[x] = value
        if (!seen[value]) {
            seen[value] = true
            seenCount++
        }
    }
    if (seenCount != 256) {
        throw FairPlayError(
            FairPlayErrorKind.EXTENDED_CK_PAYLOAD,
            "fairplay: invalid ExtendedCK payload: extended payload basis is singular",
        )
    }
    val key = try {
        extractVideoKey(words, basisLUT)
    } catch (e: IllegalArgumentException) {
        throw FairPlayError(
            FairPlayErrorKind.EXTENDED_CK_PAYLOAD,
            "fairplay: invalid ExtendedCK payload: ${e.message}",
            e,
        )
    }
    return key
}

private fun getU16LE(b: ByteArray, off: Int): Int =
    (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

fun modIndex(x: Int): Int {
    var r = x % videoKeyScheduleMod
    if (r < 0) r += videoKeyScheduleMod
    return r
}

fun extractVideoKey(words: IntArray, basisLUT: IntArray): ByteArray {
    val inv = IntArray(256)
    for (idx in 0 until 256) inv[basisLUT[idx]] = idx
    fun decode(word: Int): Int =
        inv[word and 0xFF] or
            (inv[(word ushr 8) and 0xFF] shl 8) or
            (inv[(word ushr 16) and 0xFF] shl 16) or
            (inv[(word ushr 24) and 0xFF] shl 24)
    val first = IntArray(4) { decode(words[it] xor words[44 + it]) }
    val last = IntArray(4) { decode(words[40 + it] xor words[84 + it]) }
    for (rot in 0 until 4) {
        val key = ByteArray(16)
        for (idx in 0 until 4) {
            putU32BE(key, idx * 4, first[(idx - rot + 4) % 4])
        }
        val expected = IntArray(4) { last[(it - rot + 4) % 4] }
        if (aes128LastRoundKey(key).contentEquals(expected)) return key
    }
    throw IllegalArgumentException("extended payload does not contain a valid AES-128 key schedule")
}

fun aes128LastRoundKey(key: ByteArray): IntArray {
    val rk = ByteArray(176)
    key.copyInto(rk, 0, 0, 16)
    var n = 16
    var rc = 1
    repeat(videoKeyScheduleRounds) {
        var temp = intArrayOf(
            aesSbox[u8(rk[n - 3])] xor rc,
            aesSbox[u8(rk[n - 2])],
            aesSbox[u8(rk[n - 1])],
            aesSbox[u8(rk[n - 4])],
        )
        rc = gfMulByte(rc, 2, 0x1B)
        repeat(4) {
            val next = IntArray(4)
            for (k in 0 until 4) next[k] = u8(rk[n - 16 + k]) xor temp[k]
            for (k in 0 until 4) rk[n + k] = next[k].toByte()
            n += 4
            temp = next
        }
    }
    return IntArray(4) { getU32BE(rk, 160 + it * 4) }
}

fun gfMulByte(a0: Int, b0: Int, poly: Int): Int {
    var a = a0 and 0xFF
    var b = b0 and 0xFF
    var result = 0
    repeat(8) {
        if (b and 1 != 0) result = result xor a
        val hi = a and 0x80
        a = (a shl 1) and 0xFF
        if (hi != 0) a = a xor poly
        b = b ushr 1
    }
    return result
}

fun buildAESSBox(): IntArray {
    val exp = IntArray(512)
    val log = IntArray(256)
    var value = 1
    for (idx in 0 until 255) {
        exp[idx] = value
        exp[idx + 255] = value
        log[value] = idx
        value = gfMulByte(value, 3, 0x1B)
    }
    val sbox = IntArray(256)
    for (idx in 0 until 256) {
        var inv = 0
        if (idx != 0) inv = exp[255 - log[idx]]
        sbox[idx] = (inv xor
            ((inv shl 1) or (inv ushr 7)) xor
            ((inv shl 2) or (inv ushr 6)) xor
            ((inv shl 3) or (inv ushr 5)) xor
            ((inv shl 4) or (inv ushr 4)) xor
            0x63) and 0xFF
    }
    return sbox
}

val aesSBox: IntArray = buildAESSBox()
