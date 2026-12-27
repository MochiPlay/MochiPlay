package dev.mochiplay.applemusic.fairplay

// 00040004 kbsync packet key derivation, pre-hash engine, generation and
// decryption, port of kbsync.go.

internal const val kbsyncLength = 164
internal const val kbsyncContextLength = 12
internal const val kbsyncInnerLength = 128
internal const val kbsyncMACLength = 20
internal val kbsyncFixedMagic: Int = 0x92DA105C.toInt()
private val kbsyncHeader = byteArrayOf(0x00, 0x04, 0x00, 0x04)
private val kbsyncPosthashInputMask = hexDecode("0e14635dc426fcd760c73a14dec416dc")
private val kbsyncPosthashKey = hexDecode("9ea3849961020c95fd51e296fe1b720c")
private val kbsyncPacketIV = hexDecode("934db640fb2035a135f98dd6bbdfb2ab")
private val kbsyncMacKeyMask = hexDecode("02c140a39eafbd1a711dc4a77e3d645d")

private val kbsyncPrehashTemplate = intArrayOf(
    0x18, 0x7c, 0x22, 0x47, 0x32, 0x92, 0xa7, 0x56, 0xc0, 0xe8, 0xe8, 0xd4, 0x96, 0x36, 0x6e, 0xde,
    0x6d, 0x0a, 0x41, 0x88, 0xf6, 0xa0, 0xe4, 0x61, 0xec, 0x3e, 0x03, 0x66, 0x13, 0xa8, 0x91, 0x86,
    0x73, 0xbf, 0x9f, 0xbd, 0x38, 0xa9, 0x86, 0x8c, 0xba, 0x42, 0x5b, 0x4c, 0xf2, 0x3e, 0xc9, 0xe9,
    0x60, 0x75, 0xf8, 0x05, 0x7d, 0xbc, 0xba, 0xff, 0x40, 0x34, 0x4b, 0x48, 0x32, 0xe1, 0x11, 0x89,
    0xad, 0xad, 0x5d, 0x15, 0x2e, 0x4d, 0x46, 0xbe, 0xe0, 0x4e, 0xed, 0x5d, 0x2f, 0x0a, 0xf5, 0xc5,
    0xcf, 0x03, 0x72, 0x59, 0x09, 0xcc, 0x7c, 0xd7, 0x53, 0x5b, 0x28, 0x48, 0xf2, 0xca, 0x28, 0x2a,
    0xdd, 0x00, 0x54, 0x33, 0x41, 0x57, 0xa9, 0xdb, 0x24, 0xbd, 0xde, 0xf3, 0x5a, 0xe1, 0x54, 0xe4,
    0x26, 0xf4, 0xb6, 0x66, 0x5c, 0xcf, 0x28, 0x76, 0x11, 0x72, 0x9c, 0xc5, 0xe5, 0xe0, 0x33, 0x9c,
    0xe5, 0xbe, 0x60, 0x67, 0xec, 0xea, 0x4c, 0x0d, 0xd6, 0x4a, 0x87, 0xbc, 0x0a, 0x94, 0xd3, 0x6a,
    0xa9, 0x95, 0xd3, 0xb8, 0x0c, 0x46, 0x29, 0xc7, 0x89, 0x05, 0x92, 0x74, 0xec, 0x22, 0x7f, 0xce,
    0x20, 0x18, 0x7d, 0xc5, 0xd0, 0xea, 0x92, 0x0c, 0x55, 0xd4, 0xf1, 0xc4, 0x0a, 0xfb, 0x3f, 0xcc,
    0x83, 0x6a, 0xce, 0xe0, 0xa7, 0xb9, 0x7b, 0xe6, 0xb3, 0xdf, 0x72, 0x7c, 0x2c, 0x39, 0xc2, 0x25,
    0x97, 0xdb, 0xb4, 0x90, 0xe1, 0x65, 0xa8, 0x90, 0x76, 0xd7, 0xe2, 0x2d, 0x45, 0x1d, 0x71, 0x1d,
    0x92, 0x5c, 0x46, 0x97, 0xec, 0x24, 0xf2, 0x2f, 0x6d, 0xa9, 0x44, 0x8a, 0xc4, 0x4c, 0x0b, 0x94,
    0x33, 0xde, 0xf6, 0x18, 0x59, 0xcb, 0x6b, 0x15, 0xe0, 0xf8, 0x46, 0xf4, 0x3c, 0xd7, 0x71, 0x85,
    0x79, 0x5d, 0x43, 0x4c, 0x74, 0x4e, 0xf8, 0xbf, 0x82, 0xc9, 0xc7, 0x1b, 0xfa, 0x8f, 0x81,
)

private val kbsyncPrehashTable = intArrayOf(
    0x20, 0xdd, 0xa3, 0xb8, 0xb9, 0xf8, 0xdc, 0x2a, 0xab, 0xa4, 0x17, 0xdb, 0x86, 0xa8, 0xb7, 0x31,
    0x63, 0xcf, 0xd3, 0xcf, 0xfc, 0x43, 0xa8, 0x55, 0x99, 0x38, 0xdd, 0xa0, 0x47, 0xce, 0x3d, 0x31,
    0x3c, 0x75, 0x53, 0x87, 0x1d, 0x2f, 0x08, 0xc2, 0x40, 0x49, 0x88, 0xa0, 0x88, 0x3a, 0x61, 0xa3,
    0x6b, 0xb3, 0x29, 0xab, 0xc1, 0x6b, 0xfe, 0x68, 0x59, 0x9e, 0x33, 0x28, 0x99, 0x77, 0x9e, 0xbf,
)

private val kbsyncPrehashPad = intArrayOf(
    0xdd, 0x25, 0xbc, 0x38, 0x9d, 0x4f, 0x3e, 0x1e, 0xd4, 0xbc, 0xc4, 0x01, 0x1c, 0x86, 0x66, 0x91,
    0xb6, 0x10, 0x19, 0xb9, 0x72, 0x5f, 0xaf, 0x95, 0xdf, 0x30, 0x7e, 0xc2, 0x1e, 0x3e, 0x35, 0x84,
    0x3d, 0x1d, 0x56, 0x03, 0xc3, 0x0d, 0xa9, 0x89, 0xd1, 0x35, 0x91, 0x41, 0xb1, 0xcc, 0x6d, 0xbd,
    0x24, 0x13, 0x7e, 0x36, 0x53, 0x1a, 0x8b, 0xbe, 0x32, 0x1b, 0x20, 0xe1, 0xac, 0xa2, 0xc0, 0x4c,
)

private val kbsyncKScramble = intArrayOf(
    0x3d, 0x35, 0x39, 0x39, 0x3d, 0x35, 0x39, 0x39, 0x3d, 0x55, 0x59, 0x59, 0x5d, 0x55,
    0x59, 0x59, 0x5d, 0x55, 0x59, 0x59, 0x5d, 0x55, 0x59, 0x59, 0x5d, 0x75, 0x79, 0x79,
)

private val kbsyncPrehashFixedTable = intArrayOf(
    0x99, 0x3a, 0xe5, 0x4f, 0x4b, 0x74, 0xa3, 0xbf, 0xbe, 0x23, 0x75, 0x3b, 0xd5, 0x27, 0xbf, 0xb5,
    0x0a, 0xb4, 0x8f, 0xcb, 0x71, 0x87, 0x5a, 0x3b, 0x6e, 0x7e, 0x91, 0x30, 0x72, 0x91, 0x83, 0xea,
    0x50, 0xd6, 0x4a, 0xde, 0x7f, 0x0f, 0x54, 0x22, 0x43, 0xd7, 0x71, 0x2e, 0xf3, 0x98, 0x46, 0xce,
    0xfb, 0x6f, 0xff, 0xbd, 0xe1, 0xab, 0x34, 0x52, 0x9b, 0xb0, 0xfd, 0x5f, 0x56, 0x8c, 0x53, 0x5d,
)

private fun kbRol8(v: Int, r: Int): Int = kbsyncRol8(v, r)
private fun kbMaj(a: Int, b: Int, c: Int): Int = (a and b) or (c and (a or b)) and 0xFF
private fun kbMux(s: Int, t: Int, f: Int): Int = ((s and t) or (s.inv() and f)) and 0xFF

private fun kbsyncRol8(v: Int, r: Int): Int {
    val rr = r and 7
    val x = v and 0xFF
    return ((x shl rr) or (x ushr ((8 - rr) and 7))) and 0xFF
}

internal fun kbsyncSampleNonzero(n: Int): ByteArray {
    val out = ArrayList<Byte>(n)
    val bufSize = maxOf(n + 8, 16)
    while (out.size < n) {
        val buf = fillRandom(null, bufSize)
        for (b in buf) {
            if (b.toInt() != 0) {
                out.add(b)
                if (out.size == n) break
            }
        }
    }
    return out.toByteArray()
}

/** Extracts raw hardware bytes (6B, 18B, or 20B) from a dotted or hex GUID string. */
fun HardwareFromGUID(guid: String): ByteArray {
    val s = guid.trim()
    if (s.isEmpty()) fail("kbsync: guid must not be empty")
    val head = s.substringBefore('.').trim()
    val raw = try {
        hexDecode(head)
    } catch (e: Exception) {
        throw IllegalArgumentException("kbsync: guid prefix is not valid hex: ${e.message}", e)
    }
    if (raw.size != 6 && raw.size != 18 && raw.size != 20) {
        fail("kbsync: hardware length must be 6, 18, or 20 bytes, got ${raw.size}")
    }
    return raw
}

internal fun hardwareFromGUID(guid: String): ByteArray = HardwareFromGUID(guid)

/** Encodes a 1..27-bit unsigned integer into the 32-bit padded kbsync record format. */
fun PaddedInteger(value: Int, randBits: Int): Int {
    val width = if (value != 0) 32 - Integer.numberOfLeadingZeros(value) else 1
    if (width > 27) fail("kbsync: padded integer value 0x${Integer.toHexString(value)} exceeds 27 bits")
    return ((randBits shl width) and 0x07FFFFFF) or (width shl 27) or value
}

data class PaddedIntegerParts(val value: Int, val randBits: Int)

/** Decodes a 32-bit padded kbsync record integer into (value, randBits). */
fun DecodePaddedInteger(word: Int): PaddedIntegerParts {
    val width = (word ushr 27) and 0x1F
    if (width == 0 || width > 27) fail("kbsync: invalid padded integer width $width")
    val mask = (1 shl width) - 1
    return PaddedIntegerParts(word and mask, (word and 0x07FFFFFF) ushr width)
}

private fun kbsyncPrehashMix319(inp: IntArray): IntArray {
    val n = inp.size
    val st = IntArray(319)
    for (i in 0 until 319) st[i] = inp[i % n]
    val addEnd = (-0x41 * 0xA7) and 0xFF
    for (i in 0 until 1276) {
        val u = i
        val a = st[i % 319]
        val b = st[(((u - 13).toLong() and 0xFFFFFFFFL) % 319).toInt()]
        val c = st[(((u - 57).toLong() and 0xFFFFFFFFL) % 319).toInt()]
        val d = st[(((u - 155).toLong() and 0xFFFFFFFFL) % 319).toInt()]
        st[i % 319] = ((a xor kbsyncRol8(b, 3)) + kbsyncRol8(c, 5) + 0x67 - kbsyncRol8(d, 7) + addEnd) and 0xFF
    }
    return st
}

private class KBSyncKernelResult(val st: IntArray, val tab: IntArray, val pad: IntArray, val out: IntArray)

private fun kbsyncPrehashByteKernel(state319: IntArray, table64: IntArray, pad64: IntArray): KBSyncKernelResult {
    val st = state319.copyOf()
    val tab = table64.copyOf()
    val pad = pad64.copyOf()
    val out = IntArray(16) { 0xED }

    tab[15] = (((pad64[12] and 0x90) + (0x2D - kbMux(pad64[4], table64[20], state319[7]))) and 0xFF)
    val lk0 = kbsyncPrehashFixedTable[state319[43] and 0x3F]
    pad[41] = (0x11 - ((lk0 shl 2) and 0xE0)) and 0xFF
    pad[14] = (pad64[14] - (((((state319[56] xor 0x87) and (table64[62] xor 0xFF)) xor 0x87) / 3))) and 0xFF
    val lk1 = kbsyncPrehashFixedTable[state319[48] and 0x3F]
    pad[43] = (pad64[43] + 0xF4) and 0xFF
    val lk2 = pad[state319[148] and 0x3F]
    pad[3] = (lk2 xor pad64[3]) and 0xFF
    st[123] = (state319[123] + 0xBD) and 0xFF
    val sc0 = (((state319[75] * state319[75] * state319[75]) * 3 + 0x7F) and 0xFF)
    pad[23] = (pad64[23] + 0xEA) and 0xFF
    val lk3 = pad[state319[212] and 0x3F]
    val lk4 = pad[state319[108] and 0x3F]
    st[66] = (state319[66] + ((((table64[20] and 0x9D) + (((lk3 or lk4) and 0x62) xor 0x63))) and 0xFF)) and 0xFF
    val lk5 = pad[state319[247] and 0x3F]
    val lk6 = pad[state319[221] and 0x3F]
    pad[19] = (((lk6 / 5) * lk5) and 0xFF)
    val sc1 = (0x24 - state319[232]) and 0xFF
    val lk7 = kbsyncPrehashFixedTable[state319[35] and 0x3F]
    pad[55] = (lk7 xor pad64[55]) and 0xFF
    val lk1Prod: Long = lk1.toLong() * state319[146].toLong()
    val lk8 = pad[(((lk1Prod * lk1Prod * lk1Prod) + 7) and 0x3FL).toInt()]
    tab[50] = (table64[50] + (((((lk8 and table64[47]) and 0x0C) xor 0xB3) xor (lk8 and 0x0C)) xor (table64[47] and 0x91))) and 0xFF
    tab[13] = (state319[133] + table64[13] + 0x0A) and 0xFF
    val lk9 = pad[state319[69] and 0x3F]
    val lk10 = pad[state319[144] and 0x3F]
    val rotSc2 = if ((lk10 and 7) != 0) kbsyncRol8(0x91, lk10 and 7) else 0
    val sc2 = (0x81 - kbMux(pad64[36], kbMaj(pad64[53], state319[82], 0x54), rotSc2)) and 0xFF
    tab[40] = pad64[12]
    val lk11 = kbsyncPrehashFixedTable[state319[144] and 0x3F]
    val lk12 = kbsyncPrehashFixedTable[state319[149] and 0x3F]
    st[253] = (state319[253] - ((((lk11 ushr 1) and 0x55) xor ((lk12 * lk12) and 0x28)))) and 0xFF
    val lk13 = pad[(sc0 + 0x0D) and 0x3F]
    val u13 = (lk13 + 0x38) and 0xFF
    tab[30] = (((table64[7] and u13) and 0x8E) or (u13 and 0x70) or (table64[7] and 0x40)) and 0xFF
    val lk14 = pad[state319[55] and 0x3F]
    tab[11] = (table64[11] + (((((lk14 xor 0x0C) and (pad64[12] xor 0x0C)) xor 0x0C) / 5) and 0xFF)) and 0xFF
    tab[28] = (table64[28] + 0x5E) and 0xFF
    val lk15 = kbsyncPrehashFixedTable[state319[177] and 0x3F]
    tab[62] = (((lk13 and lk15) and 0x4C) xor 0x22) and 0xFF
    val lk16 = kbsyncPrehashFixedTable[state319[100] and 0x3F]
    tab[55] = (table64[55] - (lk16 / 5)) and 0xFF
    val lk17 = tab[state319[31] and 0x3F]
    val lk18 = kbsyncPrehashFixedTable[(sc2 + 0x0B) and 0x3F]
    pad[23] = (((lk17 and 0x43) xor 0x47) xor (lk18 and 0xBC)) and 0xFF
    tab[30] = ((state319[75] * state319[75] * state319[75]) * 3 + 0x0C) and 0xFF
    pad[0] = (pad64[0] + 0xEF) and 0xFF
    val lk19 = kbsyncPrehashFixedTable[(sc1 + 0x0B) and 0x3F]
    val lk20 = pad[state319[80] and 0x3F]
    st[182] = ((lk19 ushr (lk20 and 7)) xor ((((lk19 shl ((-lk20) and 7)) and 0xFF) xor 0x44))) and 0xFF
    val lk21 = pad[state319[110] and 0x3F]
    val lk22 = kbsyncPrehashFixedTable[lk21 and 0x3F]
    pad[16] = (pad64[16] + (((lk22 xor 0x56) and (pad64[32] xor 0x56)) xor 0x56)) and 0xFF
    val lk23 = tab[state319[6] and 0x3F]
    pad[53] = ((((pad64[47] * pad64[47]) and 0xFF) xor pad64[53]) xor kbMaj(lk23, tab[11], 0xAA)) and 0xFF
    val lk24 = pad[state319[38] and 0x3F]
    pad[20] = (pad64[20] - kbMaj(table64[12], kbMaj(lk24, table64[20], 0xA2), pad64[33])) and 0xFF
    st[30] = (state319[60] + 0x7F) and 0xFF
    val lk25 = tab[state319[145] and 0x3F]
    val lk26 = tab[state319[119] and 0x3F]
    st[36] = (state319[36] + (lk26 and 2) + ((lk25 * 0x31) and 0xFD)) and 0xFF
    val sc3 = ((((((sc0 + 0x8D) and 0x8A) or 0x54) / 3) xor 0x16)) and 0xFF
    val lk27 = tab[(sc3 xor 0x16) and 0x3F]
    val sc4 = ((((kbMux(table64[29], lk27, state319[244]) and pad[0]) or
        ((pad[0].inv() and 0xFF) and ((state319[12] + 2) and 0xFF))) + 0xD7)) and 0xFF
    val lk28 = pad[(sc1 + 0x0B) and 0x3F]
    val lk29 = tab[state319[142] and 0x3F]
    val lk30 = kbsyncPrehashFixedTable[lk29 and 0x3F]
    pad[47] = (pad64[47] - kbMaj(kbMux(pad64[47], table64[7], lk28), lk30, table64[4])) and 0xFF
    val lk31 = tab[state319[155] and 0x3F]
    val lk32 = tab[(sc0 + 0x0D) and 0x3F]
    val lk33 = tab[state319[127] and 0x3F]
    pad[38] = (pad64[38] - lk33) and 0xFF
    val cube64: Long = lk1Prod * lk1Prod * lk1Prod
    val v200 = ((table64[10] and ((state319[248] - lk9) and 0xFF)) xor
        ((((cube64 + 7).toInt() and 0xFF)) xor 7)) and 0xFF
    st[200] = (state319[200] + (((v200 and 0x91) xor 0x5E)) + 0xDB) and 0xFF
    val maj31 = kbMaj(lk31, lk32, table64[51])
    val idx34 = (state319[125] + maj31) and 0x3F
    val lk34 = tab[idx34]
    tab[5] = (lk34 xor table64[5]) and 0xFF
    val lk35 = kbsyncPrehashFixedTable[idx34]
    val rot67 = ((((0x67 shl (lk35 and 7)) and 0xFF)) xor (0x67 ushr ((-lk35) and 7))) and 0xFF
    pad[20] = (pad[20] xor ((((table64[0].inv() and 0xFF) and kbMux(table64[37], state319[72], table64[47])) or
        (table64[0] and rot67)))) and 0xFF
    val lk36 = pad[(sc4 + 0x29) and 0x3F]
    tab[3] = (table64[3] - lk36) and 0xFF
    val lk37 = kbsyncPrehashFixedTable[state319[210] and 0x3F]
    st[173] = lk37
    val lk38 = kbsyncPrehashFixedTable[state319[168] and 0x3F]
    pad[43] = ((((lk38 * 0x33) and 0xFF) xor (pad[43] xor state319[219]))) and 0xFF
    st[28] = (state319[28] + ((((((sc3 and table64[51]) and 0x15) xor 4) xor (sc3 and 5)) xor (table64[51] and 0x11)))) and 0xFF
    val lk39 = kbsyncPrehashFixedTable[state319[165] and 0x3F]
    val lk40 = kbsyncPrehashFixedTable[(((lk39 ushr ((sc0 and 7) xor 3)) or
        ((lk39 shl ((sc0 + 5) and 7)) and 0xFF)) and 0x3F)]
    val sc5 = ((lk40 * 0x17 + 0x62)) and 0xFF
    val sc6 = (((((state319[116] and 0x8B) or 4) / 3) xor 0xFA)) and 0xFF
    val sc7 = ((((((state319[116] and 0x8B) or 4) / 3) shl 1)) and 0x0A)
    val lk41 = kbsyncPrehashFixedTable[state319[120] and 0x3F]
    val lk42 = pad[state319[8] and 0x3F]
    val sc8 = ((lk41 or lk42) + 0x85) and 0xFF
    val lk43 = pad[(sc1 + 0x0B) and 0x3F]
    pad[34] = (pad64[34] xor kbMaj(lk43 / 3, pad64[49], state319[27])) and 0xFF
    tab[7] = 0
    val lk44 = pad[((((((lk19 and 0xAF) or 0x10) * ((lk19 and 0xAF) or 0x10)) and 0x3F) xor 0x2F))]
    st[221] = ((lk44 and 0xEB) * kbMux((state319[125] + maj31) and 0xFF, pad[20], st[253])) and 0xFF
    val lk45 = pad[state319[70] and 0x3F]
    val sc9 = (state319[125] + maj31 + (0x7E - kbMaj((state319[139] * state319[139] * state319[139]) and 0xFF, lk45, 0x54))) and 0xFF
    tab[12] = (table64[12] + table64[20] * table64[20]) and 0xFF
    tab[37] = state319[20]
    pad[6] = (pad64[6] + ((state319[183] and 0x25) or 0x50)) and 0xFF
    val lk46 = kbsyncPrehashFixedTable[state319[128] and 0x3F]
    val sc10 = ((pad64[47] xor 0x6F) + 0x92) and 0xFF
    val sc11Inner = ((((pad64[47] xor 0x6F) + 0x91) and 0xFF) + (state319[119] + 0xEF)) and 0xFF
    val sc11 = (((lk46 xor 0xEF) and sc11Inner) xor 0xDF) and 0xFF
    val sc12Inner = ((lk46 xor 0xEF) and sc11Inner) and 0xFF
    val sc12 = ((sc12Inner shl 1) and 0xBE)
    val lk47 = kbsyncPrehashFixedTable[(sc4 + 0x29) and 0x3F]
    st[244] = ((lk47 * lk47) / 3) and 0xFF
    val lk48 = kbsyncPrehashFixedTable[(sc8 + 0x3B) and 0x3F]
    val lk49 = pad[state319[226] and 0x3F]
    tab[45] = (table64[45] + kbMaj((lk49 * lk49) and 0xFF, lk48, pad64[22])) and 0xFF
    val lk50 = kbsyncPrehashFixedTable[state319[76] and 0x3F]
    val sc13 = (lk50 / 5) and 0xFF
    val sc14 = ((lk50 / 5) * 0xFE) and 0xFF
    val sc15 = (((((((pad[20] xor 0xF6) and (pad[41] xor 0xFF)) shl 1) and 0xEE)) xor 0xEC)) and 0xFF
    val lk51 = tab[state319[164] and 0x3F]
    val lk52 = tab[state319[186] and 0x3F]
    val lk53 = tab[(sc1 + 0x0B) and 0x3F]
    val sc16 = (((pad[20] xor 0xF6) and (pad[41] xor 0xFF)) xor 1) and 0xFF
    pad[29] = ((lk51 and 0x25) xor
        (((lk52 ushr (lk53 and 7)) and 0xDA) xor
            (((lk52 shl ((-lk53) and 7)) and 0xFF) and 0xDA) xor 5)) and 0xFF
    val lk54 = kbsyncPrehashFixedTable[state319[111] and 0x3F]
    val sc17 = (((lk54 xor 0xC0) and (tab[7] xor 0xC0)) xor 0xC4) and 0xFF
    val sc18 = (((((lk54 xor 0xC0) and (tab[7] xor 0xC0)) shl 1) and 0xF6) xor 0x7F) and 0xFF
    val lk19sq = ((lk19 and 0xAF) or 0x10) * ((lk19 and 0xAF) or 0x10)
    out[0] = (out[0] + (lk19 * lk19 * 0x58 + ((lk19sq xor 0x6F) * 0x59) + 0x58)) and 0xFF
    out[1] = (out[1] + (sc8 + 0x7B)) and 0xFF
    out[2] = (out[2] + (sc10 + 0xEE)) and 0xFF
    out[3] = (out[3] + 0xEF) and 0xFF
    out[4] = (out[4] + ((sc5 * 0xA7 + 0x12))) and 0xFF
    out[5] = (out[5] + (sc1 + 0xCB)) and 0xFF
    out[6] = (out[6] + 0xEF) and 0xFF
    out[7] = (out[7] + (sc9 + 0x82)) and 0xFF
    out[8] = (out[8] + 0x54) and 0xFF
    out[9] = (out[9] + (sc6 + (0x5A - sc7))) and 0xFF
    out[10] = (out[10] + 0x54) and 0xFF
    out[11] = (out[11] + 0x54) and 0xFF
    out[12] = (out[12] + 0x54) and 0xFF
    out[13] = (out[13] + 0x54) and 0xFF
    out[14] = (out[14] + 0x54) and 0xFF
    out[15] = (out[15] + 0x54) and 0xFF
    out[0] = (out[0] + 0x0C) and 0xFF
    out[1] = (out[1] + (sc3 xor 0x16)) and 0xFF
    out[2] = (out[2] + (sc2 + 0x8B)) and 0xFF
    out[3] = (out[3] + 0x0C) and 0xFF
    out[4] = (out[4] + (sc0 + 0x8D)) and 0xFF
    out[5] = (out[5] + (sc13 + (sc14 + (sc15 + (sc16 + 0x15))))) and 0xFF
    out[6] = (out[6] + 0x0C) and 0xFF
    out[7] = (out[7] + (sc4 + 0x29)) and 0xFF
    out[8] = (out[8] + 0x87) and 0xFF
    out[9] = (out[9] + 0x87) and 0xFF
    out[10] = (out[10] + 0x87) and 0xFF
    out[11] = (out[11] + 0x87) and 0xFF
    out[12] = (out[12] + (sc11 + (sc12 + (sc17 + (sc18 + 0x1E))))) and 0xFF
    out[13] = (out[13] + 0x87) and 0xFF
    out[14] = (out[14] + 0x87) and 0xFF
    out[15] = (out[15] + 0x87) and 0xFF
    return KBSyncKernelResult(st, tab, pad, out)
}

/** Derives the 255-byte MD5 body from hardware (6/18/20B) and context (12B). */
fun PrepareKBSyncKeyBody(hardware: ByteArray, context: ByteArray): ByteArray {
    val hlen = hardware.size
    if (hlen != 6 && hlen != 18 && hlen != 20) fail("kbsync: hardware must be 6, 18, or 20 bytes, got $hlen")
    if (context.size != kbsyncContextLength) fail("kbsync: context must be $kbsyncContextLength bytes, got ${context.size}")
    val body = kbsyncPrehashTemplate.copyOf()
    for (i in 0 until hlen) body[i] = body[i] xor u8(hardware[i])
    for (i in 0 until kbsyncContextLength) body[hlen + i] = body[hlen + i] xor u8(context[i])
    for (i in 0 until hlen + 8) body[i] = (body[i] + kbsyncKScramble[i]) and 0xFF
    val st = kbsyncPrehashMix319(body.copyOfRange(0, hlen + 20))
    val kernel = kbsyncPrehashByteKernel(st, kbsyncPrehashTable, kbsyncPrehashPad)
    val acc = kernel.out.copyOf()
    for (i in 0 until 64) acc[i and 15] = acc[i and 15] xor kernel.pad[i]
    for (i in 0 until 64) acc[i and 15] = acc[i and 15] xor kernel.tab[i]
    for (i in 0 until 319) acc[i and 15] = acc[i and 15] xor kernel.st[i]
    for (i in 0 until 256) {
        acc[i and 15] = acc[i and 15] xor kbsyncRol8(acc[(i - 7) and 15], 1) xor
            kbsyncRol8(acc[(i - 37) and 15], 6) xor kbsyncRol8(acc[(i - 177) and 15], 5)
    }
    for (i in 0 until 16) body[i] = acc[i] and 0xFF
    return ByteArray(255) { (body[it] and 0xFF).toByte() }
}

private fun prepareKBSyncKeyBody(hardware: ByteArray, context: ByteArray): ByteArray = PrepareKBSyncKeyBody(hardware, context)

data class KBSyncKeys(val InnerKey: ByteArray, val MACKey: ByteArray)

/** Derives (innerKey, macKey) for a 00040004 kbsync packet. */
fun DeriveKBSyncKeys(dsid: Long, hardware: ByteArray, context: ByteArray): KBSyncKeys {
    if (dsid == 0L) fail("kbsync: dsid must be non-zero")
    val body = prepareKBSyncKeyBody(hardware, context)
    val dsidBE = ByteArray(8).also { putU64BE(it, 0, dsid) }
    val digest = md5(dsidBE + body)
    val masked = ByteArray(16)
    for (i in 0 until 16) masked[i] = (u8(digest[i]) xor u8(kbsyncPosthashInputMask[i])).toByte()
    val innerKey = aesECBEncrypt(kbsyncPosthashKey, masked)
    val macKey = ByteArray(16)
    for (i in 0 until 16) macKey[i] = (u8(innerKey[i]) xor u8(kbsyncMacKeyMask[i])).toByte()
    return KBSyncKeys(innerKey, macKey)
}

internal fun deriveKBSyncKeys(dsid: Long, hardware: ByteArray, context: ByteArray): KBSyncKeys =
    DeriveKBSyncKeys(dsid, hardware, context)

/** Customizes [GenerateKBSync]; null fields are randomly generated. */
data class KBSyncOptions(
    val Context: ByteArray? = null,
    val TxType: Int = 0,
    val Rand1: Long? = null,
    val Rand52: Long? = null,
    val Nonce31: Long? = null,
    val Payload48: ByteArray? = null,
    val Trailer16: ByteArray? = null,
)

private fun kbsyncRandomU32(): Int = getU32BE(fillRandom(null, 4), 0)

/** Constructs the 128-byte inner record plaintext for a 00040004 kbsync packet. */
fun BuildKBSyncInnerPlaintext(opts: KBSyncOptions? = null): ByteArray {
    val o = opts ?: KBSyncOptions()
    val txType = if (o.TxType == 0) 1 else o.TxType
    val r1: Int
    val r52: Int
    var u31: Int
    if (o.Rand1 != null) r1 = o.Rand1.toInt() else r1 = kbsyncRandomU32()
    if (o.Rand52 != null) r52 = o.Rand52.toInt() else r52 = kbsyncRandomU32()
    if (o.Nonce31 != null) {
        u31 = o.Nonce31.toInt() and 0x7FFFFFFF
    } else {
        u31 = kbsyncRandomU32() and 0x7FFFFFFF
    }
    var p48 = o.Payload48
    if (p48 == null || p48.isEmpty()) p48 = kbsyncSampleNonzero(48)
    if (p48.size != 48) fail("kbsync: payload48 must be 48 bytes, got ${p48.size}")
    var t16 = o.Trailer16
    if (t16 == null || t16.isEmpty()) t16 = kbsyncSampleNonzero(16)
    if (t16.size != 16) fail("kbsync: trailer16 must be 16 bytes, got ${t16.size}")
    val w1 = PaddedInteger(1, r1)
    val w52 = PaddedInteger(52, r52)
    val buf = ByteArray(kbsyncInnerLength)
    putU32BE(buf, 0, 0x00000069)
    putU16BE(buf, 4, 0x0149)
    putU16BE(buf, 14, 0x0042)
    putU16BE(buf, 16, 0x0006)
    putU16BE(buf, 18, 0x0004)
    putU32BE(buf, 20, txType)
    putU32BE(buf, 24, 0x00000041)
    buf[28] = 0x01
    putU32BE(buf, 29, w1)
    putU32BE(buf, 33, kbsyncFixedMagic)
    putU32BE(buf, 37, w52)
    putU32BE(buf, 41, u31)
    p48.copyInto(buf, 45, 0, 48)
    t16.copyInto(buf, 93, 0, 16)
    return buf
}

internal fun buildKBSyncInnerPlaintext(opts: KBSyncOptions?): ByteArray = BuildKBSyncInnerPlaintext(opts)

/** Encrypts a 128B plaintext and assembles the 164B 00040004 kbsync packet. */
fun AssembleKBSyncPacket(dsid: Long, hardware: ByteArray, context: ByteArray, plaintext128: ByteArray): ByteArray {
    if (plaintext128.size != kbsyncInnerLength) {
        fail("kbsync: plaintext128 must be $kbsyncInnerLength bytes, got ${plaintext128.size}")
    }
    val keys = DeriveKBSyncKeys(dsid, hardware, context)
    val ct = aesCBCEncrypt(keys.InnerKey, kbsyncPacketIV, plaintext128)
    val pkt = ByteArray(kbsyncLength)
    kbsyncHeader.copyInto(pkt, 0, 0, 4)
    context.copyInto(pkt, 4, 0, 12)
    ct.copyInto(pkt, 16, 0, ct.size)
    val mac = hmacSha1(keys.MACKey, pkt.copyOfRange(0, 144))
    mac.copyInto(pkt, 144, 0, 20)
    return pkt
}

/** Generates a fresh 164-byte 00040004 kbsync packet. */
fun GenerateKBSync(dsid: Long, hardware: ByteArray, opts: KBSyncOptions? = null): ByteArray {
    val ctx: ByteArray = if (opts?.Context != null && opts.Context.isNotEmpty()) {
        opts.Context
    } else {
        kbsyncSampleNonzero(kbsyncContextLength)
    }
    val pt = BuildKBSyncInnerPlaintext(opts)
    return AssembleKBSyncPacket(dsid, hardware, ctx, pt)
}

internal fun generateKBSync(dsid: Long, hardware: ByteArray, opts: KBSyncOptions?): ByteArray =
    GenerateKBSync(dsid, hardware, opts)

/** Extracts hardware bytes from guid and generates a 164B kbsync packet. */
fun GenerateKBSyncForGUID(dsid: Long, guid: String, opts: KBSyncOptions? = null): ByteArray =
    GenerateKBSync(dsid, hardwareFromGUID(guid), opts)

internal fun generateKBSyncForGUID(dsid: Long, guid: String, opts: KBSyncOptions?): ByteArray =
    GenerateKBSyncForGUID(dsid, guid, opts)

/** Verifies header, length, and 20-byte HMAC-SHA1 MAC of a 164B kbsync packet. */
fun VerifyKBSync(packet: ByteArray, dsid: Long, hardware: ByteArray): Boolean {
    if (packet.size != kbsyncLength || !packet.copyOfRange(0, 4).contentEquals(kbsyncHeader)) return false
    val keys = try {
        DeriveKBSyncKeys(dsid, hardware, packet.copyOfRange(4, 16))
    } catch (e: Exception) {
        return false
    }
    val mac = hmacSha1(keys.MACKey, packet.copyOfRange(0, 144))
    return constantTimeEquals(packet.copyOfRange(144, 164), mac)
}

internal fun verifyKBSync(packet: ByteArray, dsid: Long, hardware: ByteArray): Boolean =
    VerifyKBSync(packet, dsid, hardware)

data class DecodedKBSync(
    val Header: ByteArray,
    val Context: ByteArray,
    val InnerKey: ByteArray,
    val MACKey: ByteArray,
    val RecordLength: Long,
    val MagicHi: Int,
    val Zero8: ByteArray,
    val Field42: Int,
    val TLVTag: Int,
    val TLVLen: Int,
    val TxType: Long,
    val SubLen: Long,
    val SubVersion: Int,
    val Padded1Val: Int,
    val Padded1Rand: Int,
    val FixedMagic: Long,
    val Padded52Val: Int,
    val Padded52Rand: Int,
    val Nonce31: Long,
    val Payload48: ByteArray,
    val Trailer16: ByteArray,
    val Padding19: ByteArray,
    val Plaintext128: ByteArray,
)

/** Verifies MAC and decrypts a 164B 00040004 kbsync packet. */
fun DecryptKBSync(packet: ByteArray, dsid: Long, hardware: ByteArray): DecodedKBSync {
    if (packet.size != kbsyncLength) fail("kbsync: expected ${kbsyncLength}B packet, got ${packet.size}B")
    if (!packet.copyOfRange(0, 4).contentEquals(kbsyncHeader)) {
        fail("kbsync: unexpected header ${hexEncode(packet.copyOfRange(0, 4))}")
    }
    val ctx = packet.copyOfRange(4, 16)
    val keys = DeriveKBSyncKeys(dsid, hardware, ctx)
    val mac = hmacSha1(keys.MACKey, packet.copyOfRange(0, 144))
    if (!constantTimeEquals(packet.copyOfRange(144, 164), mac)) fail("kbsync: HMAC-SHA1 verification failed")
    val pt = aesCBCDecrypt(keys.InnerKey, kbsyncPacketIV, packet.copyOfRange(16, 144))
    val p1 = DecodePaddedInteger(getU32BE(pt, 29))
    val p52 = DecodePaddedInteger(getU32BE(pt, 37))
    return DecodedKBSync(
        Header = packet.copyOfRange(0, 4),
        Context = ctx,
        InnerKey = keys.InnerKey,
        MACKey = keys.MACKey,
        RecordLength = u32Long(getU32BE(pt, 0)),
        MagicHi = getU16BE(pt, 4),
        Zero8 = pt.copyOfRange(6, 14),
        Field42 = getU16BE(pt, 14),
        TLVTag = getU16BE(pt, 16),
        TLVLen = getU16BE(pt, 18),
        TxType = u32Long(getU32BE(pt, 20)),
        SubLen = u32Long(getU32BE(pt, 24)),
        SubVersion = u8(pt[28]),
        Padded1Val = p1.value,
        Padded1Rand = p1.randBits,
        FixedMagic = u32Long(getU32BE(pt, 33)),
        Padded52Val = p52.value,
        Padded52Rand = p52.randBits,
        Nonce31 = u32Long(getU32BE(pt, 41)),
        Payload48 = pt.copyOfRange(45, 93),
        Trailer16 = pt.copyOfRange(93, 109),
        Padding19 = pt.copyOfRange(109, 128),
        Plaintext128 = pt,
    )
}

internal fun decryptKBSync(packet: ByteArray, dsid: Long, hardware: ByteArray): DecodedKBSync =
    DecryptKBSync(packet, dsid, hardware)
