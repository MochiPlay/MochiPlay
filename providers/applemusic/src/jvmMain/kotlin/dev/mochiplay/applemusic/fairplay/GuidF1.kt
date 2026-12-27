package dev.mochiplay.applemusic.fairplay

// Port of guid_f1_gen.go (generated from Kotone _guid_f1.py): the 20-byte f1
// digest for a 16-hex Android ID. All "byte" arrays are stored as IntArray with
// each element kept in 0..255 so Go's uint8 wraparound is reproduced with
// explicit `and 0xFF` masks.

private val f1K1Init = intArrayOf(
    0x9e, 0xfa, 0xd4, 0xbd, 0xc5, 0x0e, 0x2b, 0xf2, 0x73, 0x0d, 0x90, 0x99, 0x7a, 0x60, 0xaa, 0x38,
    0x7d, 0xb9, 0x58, 0xb4, 0x80, 0x71, 0x7c, 0x5e, 0x2d, 0xa8, 0x08, 0x7d, 0x79, 0xf0, 0x3e, 0x8f,
    0xee, 0x7b, 0xf2, 0x09, 0x56, 0xd4, 0xbd, 0xb8, 0x4d, 0xa5, 0x58, 0x4b, 0xbf, 0x38, 0x29, 0xae,
    0xfb, 0xb8, 0xcc, 0xd3, 0x9b, 0x5d, 0xfe, 0x87, 0xf3, 0xb6, 0x50, 0xa7, 0x3c, 0x7d, 0xd5, 0x5e,
)

private val f1Tbl1 = intArrayOf(
    0xaa, 0x55, 0xa0, 0x33, 0xff, 0x98, 0xe7, 0xf1, 0x9a, 0xe0, 0x43, 0x81, 0x62, 0x3b, 0x1c, 0x90,
    0xb2, 0xe9, 0x11, 0xa8, 0xbc, 0x70, 0x5b, 0xe1, 0xae, 0xaf, 0x04, 0x25, 0xd6, 0x2a, 0x7d, 0x3d,
    0x67, 0x42, 0xdf, 0x1c, 0xd8, 0xf8, 0xd1, 0x1e, 0xc9, 0xd1, 0x23, 0xc7, 0xed, 0x0e, 0x18, 0x06,
    0xb6, 0x1d, 0x8b, 0x09, 0x14, 0xa1, 0xe3, 0x28, 0x91, 0x1a, 0x9c, 0xe8, 0x90, 0xe3, 0x71, 0x46,
)

private val f1K2Init = intArrayOf(
    0xb7, 0x69, 0x22, 0x26, 0x93, 0x2f, 0xcb, 0x35, 0xbe, 0x34, 0xd7, 0x2f, 0x2b, 0x54, 0x27, 0x0e,
    0xd1, 0xf2, 0x07, 0xe6, 0x7b, 0x4e, 0xa1, 0x3a, 0xd1, 0x09, 0x79, 0xbc, 0xff, 0x90, 0x58, 0x25,
    0x63, 0x3f, 0xc6, 0xc1, 0x21, 0xe4, 0xd5, 0x9e, 0x81, 0xbb, 0xe5, 0x99, 0x96, 0x53, 0xb2, 0xf9,
    0x95, 0xf8, 0x9c, 0x45, 0xad, 0x5d, 0x2e, 0x99, 0xe5, 0x44, 0x75, 0xd0, 0xee, 0x9a, 0xb1, 0x66,
)

private val f1Tbl2 = intArrayOf(
    0x5c, 0xa3, 0x85, 0xc6, 0x50, 0x29, 0xe7, 0x91, 0x5d, 0x93, 0x3b, 0xce, 0x7d, 0x2a, 0x85, 0x90,
    0xa4, 0xb8, 0x62, 0xa7, 0x3a, 0x54, 0x7d, 0x07, 0x70, 0xe5, 0x41, 0x3f, 0xe4, 0xdf, 0x19, 0xad,
    0xc9, 0xb7, 0xb8, 0x39, 0x74, 0xed, 0xdb, 0xef, 0x28, 0xcb, 0xbb, 0x62, 0xaa, 0xe9, 0x65, 0xe7,
    0x8c, 0x88, 0xb1, 0x7e, 0x8c, 0x7b, 0xde, 0x94, 0xfa, 0x15, 0x56, 0x7f, 0x28, 0x30, 0xe9, 0xf0,
)

private val f1S1Plain = intArrayOf(
    0x2a, 0x17, 0x80, 0x0c, 0x06, 0x9b, 0x21, 0x4f, 0x78, 0x17, 0x4e, 0x11, 0x97, 0x99, 0xab, 0x8b,
    0xd0, 0xda, 0x71, 0x80, 0xd2, 0xcf, 0xf7, 0x61, 0xe7, 0xac, 0x6c, 0x3e, 0x6c, 0xfc, 0x96, 0xdd,
    0x0f, 0x96, 0x54, 0xb6, 0x7f, 0x6d, 0x66, 0xd2, 0x67, 0x00, 0x2d, 0x1f, 0x98, 0xda, 0xc2, 0xfd,
    0x60, 0x8e, 0x38, 0xb6, 0x98, 0x65, 0xb9, 0xd2, 0xd4, 0x19, 0x35, 0x08, 0x56, 0xfc, 0x8f, 0x04,
).map { it xor 0x54 }.toIntArray()

private val f1S2Plain = intArrayOf(
    0x13, 0x11, 0x09, 0xfc, 0xd6, 0xee, 0x6e, 0x5a, 0xe5, 0xf8, 0x76, 0xc7, 0xce, 0x37, 0xb6, 0x03,
    0x1a, 0xe5, 0x05, 0x5d, 0xdf, 0xa3, 0x1c, 0xcc, 0xa2, 0xb4, 0x0e, 0x1a, 0xec, 0x33, 0xd6, 0x6a,
    0x40, 0x5e, 0xd5, 0x3f, 0xe9, 0xe8, 0x0d, 0xd0, 0xcd, 0x66, 0x40, 0x8e, 0x91, 0xc7, 0xba, 0x32,
    0x74, 0x7a, 0x0f, 0x44, 0xe9, 0xaf, 0xef, 0xf9, 0xa1, 0x0b, 0x5f, 0xe3, 0xe4, 0xfd, 0x0d, 0xc1,
).map { it xor 0x47 }.toIntArray()

private val f1K1Plain = f1K1Init.map { it xor 0x54 }.toIntArray()
private val f1Tbl1Plain = f1Tbl1.map { it xor 0x54 }.toIntArray()
private val f1K2Plain = f1K2Init.map { it xor 0x47 }.toIntArray()
private val f1Tbl2Plain = f1Tbl2.map { it xor 0x47 }.toIntArray()

private fun f1Rol(x: Int, r: Int): Int {
    val s = r and 7
    return ((x shl s) or (x ushr ((8 - s) and 7))) and 0xFF
}

private fun f1Ror(x: Int, r: Int): Int {
    val s = r and 7
    return ((x ushr s) or (x shl ((8 - s) and 7))) and 0xFF
}

private fun f1RolNZ(x: Int, r: Int): Int {
    val s = r and 7
    if (s == 0) return 0
    return f1Rol(x, s)
}

private fun f1RorNZ(x: Int, r: Int): Int {
    val s = r and 7
    if (s == 0) return 0
    return f1Ror(x, s)
}

private fun f1Maj(a: Int, b: Int, c: Int): Int = (a and b) or (c and (a or b))
private fun f1Mux(sel: Int, a: Int, b: Int): Int = (sel and a) or (sel.inv() and b and 0xFF)
private fun f1Cube(x: Int): Int = x * x * x

private fun f1CalcN(aidBytes: IntArray): Int {
    var total = 0
    for (i in 0 until 371) total += aidBytes[i % aidBytes.size]
    var rem = (5 - total) % 121
    if (rem < 0) rem += 121
    return 80 + rem
}

private fun f1Mix1312(inp: IntArray, xorMask: Int): IntArray {
    val b = IntArray(328)
    val n = inp.size
    for (i in 0 until 328) b[i] = inp[i % n]
    for (i in 0 until 1312) {
        val idx = i % 328
        val a = f1Rol(b[(idx + 315) % 328], 3)
        val c = f1Rol(b[(idx + 271) % 328], 5)
        val d = f1Ror(b[(idx + 173) % 328], 1)
        b[idx] = ((a xor b[idx]) + c - d) and 0xFF
    }
    for (i in b.indices) b[i] = (b[i] xor xorMask) and 0xFF
    return b
}

private fun f1AbsorbXor(out: IntArray, S: IntArray, K: IntArray, B: IntArray) {
    val n = out.size
    for (arr in arrayOf(S, K, B)) {
        for (i in arr.indices) out[i % n] = (out[i % n] xor arr[i]) and 0xFF
    }
}

private fun f1Diffuse256Stage1(mIn: IntArray): IntArray {
    val n = mIn.size
    val m = mIn.copyOf()
    for (i in 0 until 256) {
        val j = i % n
        val a = f1Rol(m[(i + n - (7 % n)) % n], 1)
        val b = f1Rol(m[(i + n - (37 % n)) % n], 6)
        val c = f1Rol(m[(i + n - (177 % n)) % n], 5)
        m[j] = (m[j] xor a xor b xor c) and 0xFF
    }
    return m
}

private fun f1Diffuse256Stage2(out: IntArray): IntArray {
    for (i in 0 until 256) {
        val j = i % 20
        val c = 20 + i
        val a = f1Rol(out[(((c - 7).toLong() and 0xFFFFFFFFL) % 20).toInt()], 1)
        val b = f1Rol(out[(((c - 37).toLong() and 0xFFFFFFFFL) % 20).toInt()], 6)
        val d = f1Rol(out[(((c - 177).toLong() and 0xFFFFFFFFL) % 20).toInt()], 5)
        out[j] = (out[j] xor a xor b xor d) and 0xFF
    }
    return out
}

private class F1Stage1Result(val B: IntArray, val K: IntArray, val S: IntArray, val M: IntArray)
private class F1Stage2Result(val B: IntArray, val K: IntArray, val S: IntArray, val out: IntArray)

private fun f1Stage1Core(b328: IntArray, nOut: Int, k64: IntArray): F1Stage1Result {
    val B = b328.copyOf()
    val K = k64.copyOf()
    val S = f1S1Plain.copyOf()
    val M = IntArray(nOut) { 0x35 }

    val lk0 = S[b328[63] and 0x3F]
    B[69] = 0xB4
    val lk1 = K[b328[114] and 0x3F]
    S[58] = ((b328[92] ushr 1) xor ((lk1 * 3) and 0xFF) xor 0x61) and 0xFF
    val lk2 = S[b328[247] and 0x3F]
    K[30] = (k64[30] xor ((f1Cube(lk2) * k64[40]) and 0xFF)) and 0xFF
    val lk3 = f1Tbl1Plain[b328[17] and 0x3F]
    val t18 = ((k64[34] and 0xCF) * (k64[34] and 0xCF)) and 0xFF
    val sc0 = (0x36 - t18) and 0xFF
    val lk4 = f1Tbl1Plain[b328[235] and 0x3F]
    K[4] = (k64[4] + f1Mux((t18 + 0xC9) and 0xFF, k64[20] / 3, 0xAC)) and 0xFF
    val t25 = ((lk4 / 5) + ((((k64[3] xor 0x0C) and (k64[6] xor 0x60)) xor 0x0C) xor
        (((k64[3] xor k64[6]) and lk3) and 3))) and 0xFF
    val lk5 = S[t25 and 0x3F]
    val lk6 = S[b328[78] and 0x3F]
    val v15 = (0xB7 - f1Maj((k64[3] and 0xB3) or 4, k64[42], f1Rol(b328[106], 6))) and 0xFF
    val lk7 = f1Tbl1Plain[v15 and 0x3F]
    val lk8 = K[b328[147] and 0x3F]
    val lk9 = f1Tbl1Plain[b328[138] and 0x3F]
    K[21] = ((lk8 and 0x42) xor ((lk9 * 0x67) and 0xB1)) and 0xFF
    val lk10 = S[b328[92] and 0x3F]
    val lk11 = f1Tbl1Plain[b328[208] and 0x3F]
    S[60] = (f1RolNZ(f1RorNZ(0xCE, lk10), lk11) xor 2) and 0xFF
    val lk12 = K[b328[43] and 0x3F]
    val lk13 = S[b328[59] and 0x3F]
    val lk14 = f1Tbl1Plain[b328[176] and 0x3F]
    S[26] = ((((f1Mux(0x8E, lk13, lk14) xor 0xD4) and ((k64[43] and (lk12 xor 0x42)) xor 0x96)) xor 0x2B) + 0x39) and 0xFF
    B[105] = (b328[105] + 0xC0 - (b328[44] and 0x0B)) and 0xFF
    B[109] = (b328[109] - b328[160]) and 0xFF
    S[48] = 0x00
    val lk15 = K[b328[247] and 0x3F]
    B[119] = (b328[119] + f1Cube(b328[223] or lk15)) and 0xFF
    val lk16 = K[b328[219] and 0x3F]
    S[21] = (f1Tbl1Plain[lk16 and 0x17] xor 0x9B) and 0xFF
    val lk18 = K[v15 and 0x3F]
    S[25] = ((b328[176] and 0xF4) - lk18 + 2) and 0xFF
    B[248] = 0x49
    val lk19 = f1Tbl1Plain[sc0 and 0x3F]
    B[149] = (b328[149] + lk19 + 1) and 0xFF
    val lk20 = f1Tbl1Plain[b328[158] and 0x3F]
    S[18] = f1Maj(lk20, K[21] ushr 1, v15)
    val lk21 = K[b328[120] and 0x3F]
    B[108] = (b328[108] xor f1Rol(f1Maj(k64[43], lk21, 0x26), 1)) and 0xFF
    val lk22 = S[b328[168] and 0x3F]
    val lk23 = S[v15 and 0x3F]
    val sc4 = (0xBC - f1Maj(k64[32] xor 0x8D, f1Maj(k64[54], lk0, 0xB8), 0x72)) and 0xFF
    val lk24 = K[b328[184] and 0x3F]
    B[180] = (b328[180] - f1Mux(v15, 0xC2, lk23 ushr 1)) and 0xFF
    K[45] = (k64[45] xor f1Tbl1Plain[b328[32] and 0x3F]) and 0xFF
    B[222] = f1Tbl1Plain[b328[187] and 0x2B]
    S[63] = 0xD6
    val lk27 = f1Tbl1Plain[b328[63] and 0x3F]
    val cube64 = sc4.toLong() * sc4 * sc4
    val c9 = (0x62 - (cube64 ushr 1).toInt()) and 0xFF
    K[10] = (k64[10] + (f1Mux(0xC4, lk19, lk27) xor (c9 xor 0xFF)) + 1) and 0xFF
    B[177] = S[b328[130] and 0x3F]
    val u29 = (f1Maj(k64[17], (lk5 and 0x8E) or 0x11, (lk7 * lk6) and 0xFF) xor 0x75) and 0xFF
    val lk29 = f1Tbl1Plain[u29 and 0x3F]
    K[36] = (lk29 xor 0xFF) and 0xFF
    val lk30 = f1Tbl1Plain[b328[73] and 0x3F]
    val lk31 = K[b328[147] and 0x3F]
    S[53] = (((lk31 / 5) and 0x0C) + (lk30 and 0x33) + 0x31) and 0xFF
    val lk32 = K[b328[241] and 0x3F]
    val lk33 = f1Tbl1Plain[f1Maj(lk32, sc4, 3) and 0x3F]
    K[0] = (k64[0] xor (k64[56] and 0xC8) xor (lk7 and 0x37)) and 0xFF
    K[62] = lk29
    K[20] = (B[109] xor k64[20]) and 0xFF
    val lk34 = K[b328[94] and 0x3F]
    B[238] = f1Cube(f1Rol(lk34, 6)) and 0xFF
    val lk35 = K[b328[192] and 0x3F]
    val lk36 = S[sc0 and 0x3F]
    S[21] = (S[21] + f1Maj(B[149], k64[57], lk36)) and 0xFF
    B[234] = (b328[234] xor S[b328[46] and 0x3F]) and 0xFF
    K[27] = (k64[27] + f1Maj((lk35 shl 1) and 0xFF, k64[55], 0x42)) and 0xFF
    val lk39 = S[b328[221] and 0x3F]
    val lk40 = K[b328[224] and 0x3F]
    val lk41 = f1Tbl1Plain[b328[104] and 0x3F]
    val sc12 = lk24 xor 0x0D
    val t24 = f1Mux(k64[63], (b328[41] + lk41) and 0xFF, sc12)
    val lk42 = f1Tbl1Plain[b328[113] and 0x3F]
    S[31] = (0x89 - f1Ror(lk42 xor sc0, 4 + (b328[103] and 3))) and 0xFF
    val lk43 = f1Tbl1Plain[b328[12] and 0x3F]
    val lk44 = K[b328[33] and 0x3F]
    val lk45 = f1Tbl1Plain[b328[162] and 0x3F]
    val lk46 = K[(lk24 and 0x3F) xor 0x0D]
    val sc15 = (lk43 + 0x8C) and 0xFF
    K[31] = (k64[31] + (f1Maj(sc15, t25, 0x70) xor 0x50) + 1) and 0xFF
    B[115] = (k64[60] and 0xC8) or 0x17
    val lk47 = K[b328[171] and 0x3F]
    K[26] = (4 * K[31] * K[31]) and 0xFF
    val lk48 = K[(lk24 and 0x3F) xor 0x0D]
    val lk49 = K[b328[23] and 0x3F]
    val t26 = (((lk45 * k64[31]) and 0x33) or ((k64[7] or lk44) and 0xC8) or
        ((((k64[7].inv() and 0xFF) and lk44)) and 4)) and 0xFF
    B[200] = (b328[200] xor f1Mux(k64[17], (lk48 * 0x79) and 0xFF, (lk49 * lk49) and 0xFF)) and 0xFF
    K[5] = (b328[81] + k64[5]) and 0xFF

    M[0] = 0xB8
    M[1] = (sc15 + 0x35) and 0xFF
    M[2] = 0x6C
    M[3] = 0x49
    M[4] = (sc12 + 0x35) and 0xFF
    M[5] = (sc0 + 0x35) and 0xFF
    M[6] = (lk46 + 0x35) and 0xFF
    M[7] = (t25 + 0x35) and 0xFF
    M[8] = ((f1Maj(B[238], k64[16], 0x18) * (lk47 and 0xB3)) + 0x35) and 0xFF
    M[9] = (c9 + 0x35) and 0xFF
    M[10] = 0xA1
    M[11] = 0xED
    M[12] = ((lk33 xor 0x78) + 0x35) and 0xFF
    M[13] = 0xDD
    M[14] = 0xBA
    M[15] = (k64[55] / 15 + 0x35) and 0xFF
    M[16] = 0x57
    M[17] = 0x19
    M[18] = (f1Cube(lk22.inv() and 0xFF) + 0xEE) and 0xFF
    M[19] = ((B[105] xor sc4) - f1Mux(0x39, b328[58], f1Maj(k64[57], lk39, lk40)) + 0x4B) and 0xFF
    M[20] = (t26 + 0x35) and 0xFF
    M[21] = (sc4 + 0x35) and 0xFF
    M[22] = 0x54
    M[23] = 0x98
    M[24] = 0xA6
    M[25] = (v15 + 0x35) and 0xFF
    M[26] = 0x33
    M[27] = 0x4D
    M[28] = 0x05
    M[29] = (((b328[171] ushr 1) xor 0x57) + (b328[171] and 0xAE) + 0xF3) and 0xFF
    M[30] = (0xBB - t24) and 0xFF
    M[31] = (u29 + 0x35) and 0xFF
    return F1Stage1Result(B, K, S, M)
}

private fun f1Stage2Core(b328: IntArray, k64: IntArray): F1Stage2Result {
    val B = b328.copyOf()
    val K = k64.copyOf()
    val S = f1S2Plain.copyOf()

    val lk0 = f1Tbl2Plain[b328[250] and 0x3F]
    val lk1 = f1Tbl2Plain[lk0 and 0x3F]
    B[233] = (b328[233] + f1Mux(k64[49], lk1, f1Maj(b328[249], k64[0] xor 0x51, 0x51))) and 0xFF
    val lk2 = f1Tbl2Plain[b328[168] and 0x3F]
    val lk3 = f1Tbl2Plain[b328[38] and 0x3F]
    B[103] = (b328[103] xor (((lk2 and 0xBE) + ((lk2 ushr 1) xor 0x5F) - lk3 + 0xA0) and 0xFF)) and 0xFF
    K[58] = (k64[58] + 0x99) and 0xFF
    val lk4 = K[b328[46] and 0x3F]
    val lk5 = S[b328[153] and 0x3F]
    val lk6 = f1Tbl2Plain[b328[151] and 0x3F]
    B[154] = (b328[154] xor f1Tbl2Plain[(b328[251].inv() and 0xFF) and 0x3F]) and 0xFF
    val lk8 = S[b328[114] and 0x3F]
    B[34] = lk8
    K[8] = (k64[8] xor 0x42) and 0xFF
    val lk9 = S[lk8 and 0x3F]
    val lk10 = f1Tbl2Plain[b328[108] and 0x3F]
    K[28] = (k64[28] + (f1Maj(k64[34], lk10, lk9) and 0x10) + 0xAF) and 0xFF
    K[61] = (k64[23] xor k64[61]) and 0xFF
    val sc0 = (((lk5 xor 1) and (lk6 xor 1) and 0x11) xor 0x19) and 0xFF
    S[49] = ((b328[124] and sc0) xor 0x3D) and 0xFF
    val lk11 = f1Tbl2Plain[b328[61] and 0x3F]
    B[3] = (b328[3] - f1Maj(k64[31] and 0xBD, (lk11 * 0xD5) and 0xFF, 0x33)) and 0xFF
    val lk12 = K[b328[164] and 0x3F]
    B[107] = (b328[107] - (f1Mux(k64[31], lk12, b328[71]) and 0x2F) - 0x40) and 0xFF
    B[214] = ((b328[111] and 0x5D) xor 0xA2 xor b328[214]) and 0xFF
    K[16] = (k64[16] + f1Tbl2Plain[sc0]) and 0xFF
    val lk14 = S[b328[70] and 0x3F]
    val lk15 = S[b328[7] and 0x3F]
    K[4] = f1Tbl2Plain[b328[75] and 0x3F]
    K[40] = (k64[40] + f1RorNZ((lk14 and 0xAD) xor 0x42, lk15 and 3)) and 0xFF
    K[35] = (k64[35] - (f1Tbl2Plain[b328[111] and 0x3F] and 0x6B) + 0x80) and 0xFF
    val lk18 = S[b328[202] and 0x3F]
    K[11] = (k64[11] - ((f1Mux(k64[39], lk18 xor 0x2A, 0x67) and k64[54]) xor 0x2A)) and 0xFF
    val sc1 = (((((b328[131] and 0x84) or ((b328[131] ushr 1) and 0x62)) xor 0x24) + 0xE6)) and 0xFF
    val lk19 = S[b328[101] and 0x3F]
    val lk20 = K[b328[164] and 0x3F]
    K[21] = b328[102]
    val lk21 = K[b328[83] and 0x3F]
    S[51] = (0x59 - (lk21 and 0x55)) and 0xFF
    K[12] = (k64[12] + S[b328[188] and 0x3F]) and 0xFF
    B[17] = (b328[148] + b328[17]) and 0xFF
    val lk23 = K[b328[243] and 0x3F]
    S[6] = f1RolNZ(f1Cube(k64[42]) and 0xFF, lk23 / 3)
    B[142] = (b328[142] xor 0xF7) and 0xFF
    val lk24 = K[b328[23] and 0x3F]
    B[176] = (b328[176] + 0xAC - (lk24 and 0x28)) and 0xFF
    B[147] = 0x18
    val lk25 = f1Tbl2Plain[(((((lk19 ushr 1) xor 0x3B) and (lk20 xor 0x3B)) xor 0x24) + 0x36) and 0x3F]
    B[242] = 0x2D
    val lk26 = f1Tbl2Plain[B[103] and 0x3F]
    K[59] = (k64[59] + ((lk25 * 0x6E) and 0x9E) + 0x61) and 0xFF
    K[57] = (k64[57] + f1RorNZ(0xAF, f1RorNZ(lk26, b328[115]) and 7) + 0x10) and 0xFF
    S[15] = (S[b328[151] and 0x3F] xor 0x44) and 0xFF
    K[17] = (k64[17] + 0xD3) and 0xFF
    K[15] = (k64[15] - b328[173] * b328[173]) and 0xFF
    val lk28 = S[b328[67] and 0x3F]
    B[119] = (b328[119] xor f1Tbl2Plain[b328[0] and 0x3F]) and 0xFF
    val sc4 = ((((k64[42] shl 1) and 0x74) or ((lk28 shl 1) and 0x8A)) + 0x3B) and 0xFF
    K[46] = (k64[46] xor f1Maj(b328[125] and 0xF7, k64[54], 0xCE)) and 0xFF
    B[171] = 0xA2
    K[40] = (K[40] xor f1Tbl2Plain[(sc4 + 0x17) and 0x3E]) and 0xFF
    val lk31 = K[(sc1 + 0x3A) and 0x26]
    K[29] = (k64[29] + lk31 * 2) and 0xFF
    val lk32 = f1Tbl2Plain[b328[51] and 0x3F]
    K[15] = (K[15] + ((lk10 / 3) and f1Mux(0x19, b328[61], lk32))) and 0xFF
    K[41] = (k64[41] - k64[23]) and 0xFF
    val lk34 = K[b328[45] and 0x3F]
    val lk35 = K[b328[46] and 0x3F]
    K[5] = (((lk34 + 0xE7) and 0xFF) * (lk35 ushr 1)) and 0xFF
    val lk36 = K[b328[193] and 0x3F]
    val sc5 = (f1Maj((0x19 - lk36) and 0xFF, f1Mux(6, K[40], k64[6]), 0xF6) xor 0x3D) and 0xFF
    K[36] = ((k64[31] and 3) xor (sc5 and 0x78) xor 0xEC) and 0xFF
    B[73] = (-((S[b328[97] and 0x3F] / 3) * 4)) and 0xFF
    S[59] = b328[32]
    val lk38 = f1Tbl2Plain[b328[100] and 0x3F]
    S[50] = (0xC2 - (((b328[248] and 1) xor 0x68) and f1RorNZ(b328[29], lk38))) and 0xFF
    K[39] = (k64[39] xor f1Tbl2Plain[b328[229] and 0x3F]) and 0xFF
    val lk40 = S[b328[237] and 0x3F]
    val lk41 = S[b328[35] and 0x3F]
    B[61] = (b328[61] xor (f1Maj(lk40, lk41 or 6, 0x18) or 0x60)) and 0xFF
    S[8] = 0x6A
    val rotA9 = f1RorNZ(0xA9, lk4 / 5)
    val sc7 = (rotA9 xor 0xDA) and 0xFF
    K[6] = (k64[6] + (((rotA9 and 0x52) xor 0xFF) * 0x91)) and 0xFF
    val lk42 = S[(b328[248] and 0x11) xor 0x0A]
    val lk43 = f1Tbl2Plain[b328[120] and 0x3F]
    S[52] = (0xAE - f1Mux(k64[23], (lk42 - b328[88]) and 0xFF, f1Mux(k64[33], lk43, b328[63]))) and 0xFF
    K[43] = ((b328[27] and 0x10) or 0xC0) and 0xFF

    val out = intArrayOf(
        (f1Cube((sc7 - b328[6]) and 0xFF) + 0x57) and 0xFF,
        0xE0,
        (sc7 + 0x33) and 0xFF,
        0x3F,
        0xC7,
        ((b328[248] and 0x51) + 0x7F) and 0xFF,
        0xD6,
        0xB1,
        (sc1 - (b328[226] and 0x1B) + 0x19) and 0xFF,
        (sc4 + 0xC6) and 0xFF,
        ((sc5 xor 0x6A) - 1) and 0xFF,
        (sc0 + 0x2D) and 0xFF,
        0x98,
        0xDE,
        0xBE,
        0x59,
        0xC1,
        0x08,
        0xB9,
        0x24,
    )
    return F1Stage2Result(B, K, S, out)
}

/** Computes the full 20-byte digest produced by the key engine routine for a non-empty ASCII android_id. */
fun f1Digest20(androidID: String): ByteArray {
    if (androidID.isEmpty()) fail("kotone: android_id must be a non-empty ASCII string")
    val aidBytes = androidID.toByteArray(Charsets.UTF_8).map { it.toInt() and 0xFF }.toIntArray()

    val nOut = f1CalcN(aidBytes)
    val b1In = f1Mix1312(aidBytes, 0)
    val r1 = f1Stage1Core(b1In, nOut, f1K1Plain)
    val m = r1.M.copyOf()
    f1AbsorbXor(m, r1.S, r1.K, r1.B)
    val mPlain = f1Diffuse256Stage1(m)

    val b2In = f1Mix1312(mPlain, 0)
    val r2 = f1Stage2Core(b2In, f1K2Plain)
    val out = r2.out.copyOf()
    f1AbsorbXor(out, r2.S, r2.K, r2.B)
    return f1Diffuse256Stage2(out).map { it.toByte() }.toByteArray()
}

/** Returns the 18-byte f1 (GUID segment 1) for a 16-hex Android ID. */
fun f1(androidID: String): ByteArray = f1Digest20(androidID).copyOfRange(0, 18)
