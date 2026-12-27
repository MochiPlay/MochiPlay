package dev.mochiplay.applemusic.classic

import dev.mochiplay.applemusic.internal.crypto.AmCrypto

fun keybagD(data: ByteArray): ByteArray {
    val out = ByteArray(data.size)
    for (i in data.indices) out[i] = B(0xA7u * U32(data[i]) + 0x12u)
    return out
}

fun keybagE(data: ByteArray): ByteArray {
    val out = ByteArray(data.size)
    for (i in data.indices) out[i] = B(0x17u * U32(data[i]) + 0x62u)
    return out
}

private fun keybagDByte(v: Byte): Byte = B(0xA7u * U32(v) + 0x12u)
private fun keybagEByte(v: Byte): Byte = B(0x17u * U32(v) + 0x62u)

internal fun keybagRol8(x0: UInt, r0: UInt): UInt {
    val x = x0 and 0xFFu
    val r = (r0 and 7u).toInt()
    return ((x shl r) or (x shr ((8 - r) and 7))) and 0xFFu
}

internal fun keybagRor8(x0: UInt, r0: UInt): UInt {
    val x = x0 and 0xFFu
    val r = (r0 and 7u).toInt()
    return ((x shr r) or (x shl ((8 - r) and 7))) and 0xFFu
}

internal fun keybagRol8Z(x: UInt, r0: UInt): UInt {
    val r = r0 and 7u
    if (r == 0u) return 0u
    return keybagRol8(x, r)
}

internal fun keybagRor8Z(x: UInt, r0: UInt): UInt {
    val r = r0 and 7u
    if (r == 0u) return 0u
    return keybagRor8(x, r)
}

internal fun keybagMaj(a: UInt, b: UInt, c: UInt): UInt = (a and b) or (c and (a or b))
internal fun keybagMux(s: UInt, a: UInt, b: UInt): UInt = (s and a) or (s.inv() and b)
internal fun keybagPowU32(x: UInt, e: UInt): UInt = sidsPowU32(x, e)
internal fun keybagPow8(x: UInt, e: UInt): UInt = keybagPowU32(x, e) and 0xFFu

internal fun keybagAES128EncWords(s00: UInt, s11: UInt, s22: UInt, s33: UInt, rk: UIntArray): UIntArray {
    val te0 = KeybagTables.keybagTE[0]
    val te1 = KeybagTables.keybagTE[1]
    val te2 = KeybagTables.keybagTE[2]
    val te3 = KeybagTables.keybagTE[3]
    val sb = KeybagTables.keybagAESSBox
    var s0 = s00 xor rk[0]
    var s1 = s11 xor rk[1]
    var s2 = s22 xor rk[2]
    var s3 = s33 xor rk[3]
    var r = 4
    while (r < 40) {
        val t0 = te0[(s0 shr 24).toInt()] xor te1[((s1 shr 16) and 0xFFu).toInt()] xor
            te2[((s2 shr 8) and 0xFFu).toInt()] xor te3[(s3 and 0xFFu).toInt()] xor rk[r]
        val t1 = te0[(s1 shr 24).toInt()] xor te1[((s2 shr 16) and 0xFFu).toInt()] xor
            te2[((s3 shr 8) and 0xFFu).toInt()] xor te3[(s0 and 0xFFu).toInt()] xor rk[r + 1]
        val t2 = te0[(s2 shr 24).toInt()] xor te1[((s3 shr 16) and 0xFFu).toInt()] xor
            te2[((s0 shr 8) and 0xFFu).toInt()] xor te3[(s1 and 0xFFu).toInt()] xor rk[r + 2]
        val t3 = te0[(s3 shr 24).toInt()] xor te1[((s0 shr 16) and 0xFFu).toInt()] xor
            te2[((s1 shr 8) and 0xFFu).toInt()] xor te3[(s2 and 0xFFu).toInt()] xor rk[r + 3]
        s0 = t0; s1 = t1; s2 = t2; s3 = t3
        r += 4
    }
    fun sbAt(v: UInt): UInt = U32(sb[(v and 0xFFu).toInt()])
    fun byteAt(v: UInt, shift: Int): UInt = U32(sb[((v shr shift) and 0xFFu).toInt()])
    val t0 = (sbAt(s0 shr 24) shl 24) or (byteAt(s1, 16) shl 16) or (byteAt(s2, 8) shl 8) or sbAt(s3)
    val t1 = (sbAt(s1 shr 24) shl 24) or (byteAt(s2, 16) shl 16) or (byteAt(s3, 8) shl 8) or sbAt(s0)
    val t2 = (sbAt(s2 shr 24) shl 24) or (byteAt(s3, 16) shl 16) or (byteAt(s0, 8) shl 8) or sbAt(s1)
    val t3 = (sbAt(s3 shr 24) shl 24) or (byteAt(s0, 16) shl 16) or (byteAt(s1, 8) shl 8) or sbAt(s2)
    return uintArrayOf(t0 xor rk[40], t1 xor rk[41], t2 xor rk[42], t3 xor rk[43])
}

internal fun keybagX408DeriveEffKeyWords(key: ByteArray): UIntArray {
    val h0 = KeybagTables.keybagX408H[0]
    val h1 = KeybagTables.keybagX408H[1]
    val h2 = KeybagTables.keybagX408H[2]
    val h3 = KeybagTables.keybagX408H[3]
    fun kb(i: Int): UInt = U32(key[i])
    val wa = (U32(h0[kb(2).toInt()]) shl 24) or (U32(h1[kb(10).toInt()]) shl 16) or (U32(h2[kb(9).toInt()]) shl 8) or U32(h3[kb(5).toInt()])
    val wb = (U32(h0[kb(15).toInt()]) shl 24) or (U32(h1[kb(8).toInt()]) shl 16) or (U32(h2[kb(3).toInt()]) shl 8) or U32(h3[kb(1).toInt()])
    val wc = (U32(h0[kb(13).toInt()]) shl 24) or (U32(h1[kb(6).toInt()]) shl 16) or (U32(h2[kb(12).toInt()]) shl 8) or U32(h3[kb(7).toInt()])
    val wd = (U32(h0[kb(11).toInt()]) shl 24) or (U32(h1[kb(4).toInt()]) shl 16) or (U32(h2[kb(0).toInt()]) shl 8) or U32(h3[kb(14).toInt()])
    val c = KeybagTables.keybagX408CPre
    var s0 = wa xor wc xor wd xor c[0]
    var s1 = wa xor c[1]
    var s2 = wb xor wc xor wd xor c[2]
    var s3 = wa xor wb xor wc xor c[3]
    val td0 = KeybagTables.keybagTD[0]
    val td1 = KeybagTables.keybagTD[1]
    val td2 = KeybagTables.keybagTD[2]
    val td3 = KeybagTables.keybagTD[3]
    for (r in 0 until 9) {
        val rk = KeybagTables.keybagX408RKB[r]
        val t0 = td0[(s0 shr 24).toInt()] xor td1[((s3 shr 16) and 0xFFu).toInt()] xor
            td2[((s2 shr 8) and 0xFFu).toInt()] xor td3[(s1 and 0xFFu).toInt()] xor rk[0]
        val t1 = td0[(s1 shr 24).toInt()] xor td1[((s0 shr 16) and 0xFFu).toInt()] xor
            td2[((s3 shr 8) and 0xFFu).toInt()] xor td3[(s2 and 0xFFu).toInt()] xor rk[1]
        val t2 = td0[(s2 shr 24).toInt()] xor td1[((s1 shr 16) and 0xFFu).toInt()] xor
            td2[((s0 shr 8) and 0xFFu).toInt()] xor td3[(s3 and 0xFFu).toInt()] xor rk[2]
        val t3 = td0[(s3 shr 24).toInt()] xor td1[((s2 shr 16) and 0xFFu).toInt()] xor
            td2[((s1 shr 8) and 0xFFu).toInt()] xor td3[(s0 and 0xFFu).toInt()] xor rk[3]
        s0 = t0; s1 = t1; s2 = t2; s3 = t3
    }
    val isb = KeybagTables.keybagAESISBox
    val rk = KeybagTables.keybagX408RKB[9]
    fun sb(v: UInt) = U32(isb[(v and 0xFFu).toInt()])
    fun sb8(v: UInt, shift: Int) = sb((v shr shift) and 0xFFu)
    val y0 = ((sb(s0 shr 24) shl 24) or (sb8(s3, 16) shl 16) or (sb8(s2, 8) shl 8) or sb(s1)) xor rk[0]
    val y1 = ((sb(s1 shr 24) shl 24) or (sb8(s0, 16) shl 16) or (sb8(s3, 8) shl 8) or sb(s2)) xor rk[1]
    val y2 = ((sb(s2 shr 24) shl 24) or (sb8(s1, 16) shl 16) or (sb8(s0, 8) shl 8) or sb(s3)) xor rk[2]
    val y3 = ((sb(s3 shr 24) shl 24) or (sb8(s2, 16) shl 16) or (sb8(s1, 8) shl 8) or sb(s0)) xor rk[3]
    return uintArrayOf(y0, y1 xor y2 xor y3, y0 xor y2 xor y3, y0 xor y1 xor y2)
}

/** ParseSBSyncTLVs parses a 16-byte-aligned sbsync plaintext into its TLV value list. */
fun parseSBSyncTLVs(sbsyncPlain: ByteArray): List<ByteArray> {
    val pt = sbsyncPlain
    if (pt.size < 16 || pt.size % 16 != 0) throw ClassicException("classic: expected 16-byte-aligned sbsync plaintext")
    val out = ArrayList<ByteArray>()
    var off = 0
    while (off < pt.size) {
        if (off + 16 > pt.size) throw ClassicException("classic: truncated sbsync TLV")
        val plen = pt.be32(off + 8).toLong()
        val vlen = pt.be32(off + 12).toLong()
        if (off + 16L + plen > pt.size || vlen > plen) throw ClassicException("classic: invalid sbsync TLV lengths")
        out.add(pt.copyOfRange(off + 16, off + 16 + vlen.toInt()))
        off = (off + 16L + plen).toInt()
    }
    if (off != pt.size || out.size < 9) throw ClassicException("classic: invalid sbsync TLV layout")
    return out
}

/** TrawFromSBSync builds the 256-byte Traw table from sbsync plaintext and mid18. */
fun trawFromSBSync(sbsyncPlain: ByteArray, mid18: ByteArray): ByteArray {
    if (mid18.size != 18) throw ClassicException("classic: mid18 must be 18 bytes")
    val tlvs = parseSBSyncTLVs(sbsyncPlain)
    val tlv8 = tlvs[8]
    if (tlv8.size < 48) throw ClassicException("classic: sbsync TLV#8 too short")
    val table = KeybagTables.keybagP0Raw.copyOf()
    for (i in 0 until 18) {
        val dv = keybagDByte(table[i])
        table[i] = keybagEByte((dv.toInt() xor mid18[i].toInt()).toByte())
    }
    for (i in 0 until 26) table[i] = B(U32(table[i]) + U32(KeybagTables.keybagK26[i]))
    for (i in 0 until 48) {
        val dv = keybagDByte(table[i])
        table[i] = keybagEByte((dv.toInt() xor tlv8[i].toInt()).toByte())
    }
    return table
}

/** X16FromTraw runs the lifted X16 preparation slice on a 256-byte Traw table. */
fun x16FromTraw(traw: ByteArray): ByteArray {
    val data = traw
    if (data.size != 256) throw ClassicException("classic: traw must be 256 bytes")
    val head26 = UIntArray(26)
    for (i in 0 until 26) head26[i] = U32(KeybagTables.keybagX16Dec[data.u8(i).toInt()])
    val A = UIntArray(319)
    for (i in 0 until 319) A[i] = head26[i % 26]
    for (i in 0 until 1276) {
        val i0 = i % 319
        val i1 = ((i.toUInt() - 13u) % 319u).toInt()
        val i2 = ((i.toUInt() - 57u) % 319u).toInt()
        val i3 = ((i.toUInt() - 155u) % 319u).toInt()
        A[i0] = ((A[i0] xor U32(KeybagTables.keybagX16Rol3[A[i1].toInt()])) +
            U32(KeybagTables.keybagX16Ror3[A[i2].toInt()]) -
            U32(KeybagTables.keybagX16Ror1[A[i3].toInt()])) and 0xFFu
    }
    val B = UIntArray(64)
    val C = UIntArray(64)
    val T = UIntArray(64)
    for (i in 0 until 64) {
        B[i] = U32(KeybagTables.keybagX16BInit[i])
        C[i] = U32(KeybagTables.keybagX16CInit[i])
        T[i] = U32(KeybagTables.keybagX16TDec[i])
    }
    val l0 = C[(A[102] and 63u).toInt()]
    C[14] = ((C[14] xor keybagMaj(
        C[12], (l0 * l0) and 255u,
        ((C[24].inv() and 60u) or (C[24] and 107u))
    )) and 255u)
    B[59] = ((B[59] - keybagMaj(keybagMaj(C[33], B[5], 59u), B[27], 17u)) and 255u)
    val l1 = B[(A[152] and 63u).toInt()]
    val l2 = T[(A[38] and 63u).toInt()]
    A[117] = ((A[117] xor (((l2 * 60u) + keybagPow8(l1, 3u)) and 255u)) and 255u)
    C[20] = ((C[20] + B[15]) and 255u)
    A[190] = ((A[190] xor 41u) and 255u)
    B[60] = ((B[60] - keybagMux(B[14], A[108], keybagMaj(B[33], C[6], 1u))) and 255u)
    A[2] = keybagPow8(C[25], 4u)
    C[56] = ((C[56] + 60u) and 255u)
    B[37] = 131u
    val l3 = B[(A[102] and 63u).toInt()]
    B[18] = (((B[18] xor (C[25] and 30u)) xor (keybagMux(C[11], l3, A[152]) and 225u)) and 255u)
    val l4 = T[(A[254] and 63u).toInt()]
    B[62] = (((B[62] - ((l4 + 4u) and 60u)) + 192u) and 255u)
    C[15] = A[45]
    A[186] = (keybagMux(B[12], (B[33] xor 210u), keybagRol8Z(72u, A[116])) and 255u)
    C[1] = keybagPow8(keybagRor8Z(89u, A[254]), 3u)
    val l5 = B[(A[69] and 63u).toInt()]
    C[60] = ((C[60] + (keybagRor8Z(l5, C[60]) or 40u)) and 255u)
    B[30] = 6u
    val l6 = T[(A[82] and 63u).toInt()]
    B[59] = ((B[59] xor C[33]) and 255u)
    val l7 = T[(B[60] and 63u).toInt()]
    C[59] = ((C[59] xor ((l7 * l7) and 255u)) and 255u)
    val l8 = B[(A[236] and 63u).toInt()]
    val l9 = C[(A[117] and 63u).toInt()]
    val l10 = T[(l9 and 63u).toInt()]
    val l11 = C[(A[233] and 63u).toInt()]
    B[55] = ((B[55] + (153u * l11)) and 255u)
    val l12 = T[(A[157] and 63u).toInt()]
    val l13 = B[(A[185] and 63u).toInt()]
    B[2] = ((((l13 and 55u) or (A[155] and 200u)) * keybagRor8Z(97u, l12)) and 255u)
    val l14 = T[(A[26] and 63u).toInt()]
    C[54] = ((C[54] xor ((keybagMaj(l14, B[42], 180u) or (A[199] and 246u)) or 8u)) and 255u)
    val l15 = B[(A[36] and 63u).toInt()]
    C[58] = ((((l15 xor 6u) and 6u) + 98u) and 255u)
    val l16 = B[(A[21] and 63u).toInt()]
    A[115] = ((A[115] xor l16) and 255u)
    val l17 = B[(A[125] and 63u).toInt()]
    A[57] = ((A[57] xor ((keybagMaj(A[32], l17, 207u) + 60u) and 255u)) and 255u)
    val l18 = C[(A[190] and 63u).toInt()]
    A[108] = ((A[108] xor keybagRol8(l18, 4u)) and 255u)
    val l19 = B[(A[149] and 63u).toInt()]
    C[7] = (((A[141] or keybagRol8Z(207u, l19)) or 123u) and 255u)
    C[20] = (((C[20] xor ((A[244] + 41u) and 90u)) xor 33u) and 255u)
    val l20 = B[(A[82] and 63u).toInt()]
    val m218 = keybagMaj(A[218], B[28], 142u)
    A[234] = ((A[234] - keybagMaj(((l20 and 80u) or (C[15] and 175u)), keybagMaj(m218, B[16], (l6 xor 225u)), 220u)) and 255u)
    val l21 = C[(A[215] and 63u).toInt()]
    B[42] = ((B[42] xor ((keybagMaj((l21 or 128u), B[15], 84u) and 244u) or 9u)) and 255u)
    val l22 = C[(A[16] and 63u).toInt()]
    C[0] = 60u
    val l23 = C[(((l6 xor 66u) and 63u) xor 35u).toInt()]
    B[20] = (keybagMaj(l23, (C[15] xor 207u), 246u) and 255u)
    B[32] = (C[33] / 5u)
    val l24 = B[(A[104] and 63u).toInt()]
    B[24] = ((B[24] xor (l24 shr 1)) and 255u)
    val l25 = C[(A[32] and 63u).toInt()]
    val l26 = C[(A[232] and 63u).toInt()]
    B[13] = ((B[13] - ((C[15] / 3u) or l26)) and 255u)
    A[211] = ((A[211] xor A[251]) and 255u)
    val l27 = C[(A[158] and 63u).toInt()]
    val m10 = (keybagMaj(l10, C[21], ((A[100] and 204u) xor 17u)) xor 60u)
    val m29 = keybagMaj(A[29], ((A[216] shl 1) and 255u), m10)
    val l28 = T[((m29 + 60u) and 63u).toInt()]
    val l29 = B[(A[123] and 63u).toInt()]
    val l30 = B[(A[113] and 63u).toInt()]
    val l31 = T[(((l8 and 246u) xor 25u) and 55u).toInt()]
    C[23] = ((C[23] - ((l31 or l30) / 3u)) and 255u)
    val l32 = B[(A[241] and 63u).toInt()]
    val l33 = T[(A[1] and 63u).toInt()]
    val l34 = B[(A[26] and 63u).toInt()]
    C[31] = ((C[31] - keybagMux(B[49], keybagMaj(l33, l32, 18u), ((l34 * 3u) and 255u))) and 255u)
    val m8 = ((l8 and 246u) xor 81u)
    B[50] = ((B[50] xor keybagPow8(keybagMaj(A[183], m8, 89u), 2u)) and 255u)
    val l35 = B[((C[15] xor 15u) and 63u).toInt()]
    A[217] = (l35 / 5u)
    A[253] = ((A[253] - (A[98] / 10u)) and 255u)
    A[94] = ((A[94] xor (C[15] and 32u)) and 255u)
    val l36 = T[(A[62] and 63u).toInt()]
    val l37 = T[(A[229] and 63u).toInt()]
    val l38 = C[((C[15] xor 15u) and 15u).toInt()]
    val t_s10 = (((l28 * 3u) and 130u) or (keybagRol8(l27, 5u) and 125u))
    val S = uintArrayOf(
        ((l6 xor 225u) + 151u) and 255u,
        (keybagMux(B[44], 180u, l22) + 120u) and 255u,
        (((A[156] + C[25]) - keybagPow8(A[168], 3u)) + 151u) and 255u,
        102u, 120u,
        (((((0u - l36) + keybagRol8Z((((A[55] + 240u) and 10u) or (m8 and 245u)), B[33] - l29)) + 169u) + (C[15] xor 207u)) and 255u),
        (A[215] + 120u) and 255u,
        (m218 + 205u) and 255u,
        (((keybagMaj(((l38 shl 1) and 255u), m8, 192u) + ((((A[229] xor 255u) / 5u) xor 89u))) + (l25 and 70u)) + 120u) and 255u,
        ((m29 + 4u) + m8) and 255u,
        (34u - t_s10) and 255u,
        ((((l37 and 185u) or (keybagRol8Z(239u, m218) and 70u)) xor 60u) + 33u) and 255u,
        93u,
        (4u + (C[15].inv() and 207u)) and 255u,
        93u,
        (m10 + 33u) and 255u,
    )
    for (i in 0 until 64) S[i and 15] = S[i and 15] xor B[i] xor C[i]
    for (i in 0 until 319) S[i and 15] = S[i and 15] xor A[i]
    for (i in 0 until 256) {
        S[i and 15] = S[i and 15] xor U32(KeybagTables.keybagX16Rol1[S[sidsPosMod(i - 7, 16)].toInt()]) xor
            U32(KeybagTables.keybagX16Ror2[S[sidsPosMod(i - 37, 16)].toInt()]) xor
            U32(KeybagTables.keybagX16Ror3[S[sidsPosMod(i - 177, 16)].toInt()])
    }
    val out = ByteArray(16)
    for (i in 0 until 16) out[i] = KeybagTables.keybagX16Enc[(S[i] and 0xFFu).toInt()]
    return out
}

/** Run439 runs the lifted 439570 key transform on a 16-byte inr value. */
fun run439(inr: ByteArray): ByteArray {
    val data = inr
    if (data.size != 16) throw ClassicException("classic: inr must be 16 bytes")
    val enc = sidsAESECBEncrypt(KeybagTables.keybagX439Key1, data)
    val w0 = enc.be32(0); val w1 = enc.be32(4); val w2 = enc.be32(8); val w3 = enc.be32(12)
    val b0 = w0
    val b1 = w0 xor w1 xor w2
    val b2 = w1 xor w2 xor w3
    val b3 = w0 xor w1 xor w3
    val c = keybagAES128EncWords(b0, b1, b2, b3, KeybagTables.keybagX439RK2)
    val c0 = c[0]; val c1 = c[1]; val c2 = c[2]; val c3 = c[3]
    val y0 = c1
    val y1 = c1 xor c2 xor c3
    val y2 = c0 xor c2 xor c3
    val y3 = c0 xor c1 xor c2
    val t0 = KeybagTables.keybagX439OutTab0
    val t1 = KeybagTables.keybagX439OutTab1
    val t2 = KeybagTables.keybagX439OutTab2
    val t3 = KeybagTables.keybagX439OutTab3
    fun b(v: UInt, shift: Int) = ((v shr shift) and 0xFFu).toInt()
    return byteArrayOf(
        t1[b(y1, 8)], t0[(y3 and 0xFFu).toInt()], t3[b(y0, 24)], t1[b(y3, 8)],
        t2[b(y1, 16)], t0[(y0 and 0xFFu).toInt()], t2[b(y2, 16)], t0[(y2 and 0xFFu).toInt()],
        t2[b(y3, 16)], t1[b(y0, 8)], t2[b(y0, 16)], t3[b(y1, 24)],
        t1[b(y2, 8)], t3[b(y2, 24)], t0[(y1 and 0xFFu).toInt()], t3[b(y3, 24)],
    )
}

/** Decrypt408 runs the lifted 408230 block transform on ciphertext with a 16-byte key. */
fun decrypt408(ciphertext: ByteArray, keyY: ByteArray): ByteArray {
    if (keyY.size != 16) throw ClassicException("classic: Y must be 16 bytes")
    if (ciphertext.size % 16 != 0) throw ClassicException("classic: ciphertext length must be a multiple of 16")
    if (ciphertext.isEmpty()) return ByteArray(0)
    val words = keybagX408DeriveEffKeyWords(keyY)
    val eff = ByteArray(16)
    eff.putBe32(0, words[0]); eff.putBe32(4, words[1]); eff.putBe32(8, words[2]); eff.putBe32(12, words[3])
    return sidsAESCBCDecrypt(eff, KeybagTables.keybagXIV, ciphertext)
}

/** SubKeyBagResult holds decoded subKeyBag material. */
class SubKeyBagResult(val h2: ByteArray, val h3: ByteArray, val inr: ByteArray, val y: ByteArray, val xraw: ByteArray)

/** DecryptSubKeyBag decrypts a 00080009 subKeyBag using sbsync plaintext and account ids. */
fun decryptSubKeyBag(subkeybag: ByteArray, sbsyncPlain: ByteArray, dsid: ULong, mid18: ByteArray): SubKeyBagResult {
    val bag = subkeybag
    if (bag.size < 8 || !(bag[0] == 0.toByte() && bag[1] == 8.toByte() && bag[2] == 0.toByte() && bag[3] == 9.toByte()) ||
        (bag.size - 8) % 16 != 0
    ) throw ClassicException("classic: invalid subKeyBag framing")
    val traw = trawFromSBSync(sbsyncPlain, mid18)
    val xraw = x16FromTraw(traw)
    val tPlain = keybagD(traw)
    val sPlain = ByteArray(255)
    keybagD(xraw).copyInto(sPlain, 0)
    tPlain.copyInto(sPlain, 16, 16, 255)
    val dsidBuf = ByteArray(8)
    dsidBuf.putBe64(0, dsid)
    val md = AmCrypto.md5Digest()
    md.update(dsidBuf)
    md.update(sPlain)
    val digest = md.digest()
    val inr = ByteArray(16)
    for (i in 0 until 16) inr[i] = B(U32(digest[i]) xor U32(KeybagTables.keybagINRMask[i]))
    val keyY = run439(inr)
    val plaintext = decrypt408(bag.copyOfRange(8, bag.size), keyY)
    if (plaintext.isEmpty()) throw ClassicException("classic: empty subKeyBag plaintext")
    val pad = plaintext[0].toInt() and 0xFF
    if (pad < 1 || pad > plaintext.size - 1) throw ClassicException("classic: invalid 408230 padding length")
    val h2Len = plaintext.size - 1 - pad
    val h2 = plaintext.copyOfRange(1, 1 + h2Len)
    if (h2.size < 4 || !(h2[0] == 0.toByte() && h2[1] == 8.toByte() && h2[2] == 0.toByte() && h2[3] == 9.toByte())) {
        throw ClassicException("classic: decrypted h2 header mismatch")
    }
    if (h2.size < 20) throw ClassicException("classic: h2 too short")
    val mac = hmacSha1(KeybagTables.keybagH2MacKey, h2.copyOfRange(0, h2.size - 20))
    if (!mac.contentEquals(h2.copyOfRange(h2.size - 20, h2.size))) {
        throw ClassicException("classic: h2 HMAC verification failed")
    }
    val h3 = h2.copyOfRange(4, h2.size - 20)
    return SubKeyBagResult(h2, h3, inr, keyY, xraw)
}
