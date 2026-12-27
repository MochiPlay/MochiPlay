package dev.mochiplay.applemusic.classic

import dev.mochiplay.applemusic.internal.crypto.AmEncoding

internal class AudDrkSpec(val k0: Int, val k1: Int, val tbl: Int, val c0: Byte)

private fun bxor(vararg b: Byte): Int {
    var v = 0
    for (x in b) v = v xor (x.toInt() and 0xFF)
    return v
}

internal object ClassicVmInit {
    private fun xtimeInt(a: Int): Int = if (a and 0x80 != 0) ((a shl 1) xor 0x1B) and 0xFF else (a shl 1) and 0xFF

    private fun gmulInt(a0: Int, b0: Int): Int {
        var a = a0
        var b = b0
        var p = 0
        for (i in 0 until 8) {
            if (b and 1 != 0) p = p xor a
            a = xtimeInt(a)
            b = b shr 1
        }
        return p and 0xFF
    }

    val vidSPNSbox: ByteArray by lazy {
        val out = ByteArray(256)
        for (x in 0 until 256) {
            val xp38 = (x + 38) and 0xFF
            var v = ((197 - 209 * xp38) + 131 * ((x xor 18) * xp38)) and 0xFF
            v = v xor ((85 * (sidsPow8(x.toUInt(), 6u).toInt() and 0xFF)) and 0xFF)
            out[x] = v.toByte()
        }
        out
    }

    val vidInvMLUT: Array<ByteArray> by lazy {
        val out = Array(8) { ByteArray(256) }
        for (m in 0 until 8) {
            for (x in 0 until 256) {
                var y = 0
                for (b in 0 until 8) {
                    if ((x shr b) and 1 != 0) y = y xor (VmTables.vidMCols[m][b].toInt() and 0xFF)
                }
                out[m][y] = x.toByte()
            }
        }
        out
    }

    val vidK0Blocks: Array<ByteArray> by lazy {
        val flat = VmTables.vidK0Flat
        Array(23) { i -> flat.copyOfRange(16 * i, 16 * i + 16) }
    }

    val vidRKDeps: Array<IntArray> by lazy {
        val raw = VmTables.vidRKDePSRaw
        Array(176) { j ->
            val off = 4 * j
            intArrayOf(
                (raw[off].toInt() and 0xFF) or ((raw[off + 1].toInt() and 0xFF) shl 8),
                (raw[off + 2].toInt() and 0xFF) or ((raw[off + 3].toInt() and 0xFF) shl 8),
            )
        }
    }

    val vidPerm: IntArray by lazy {
        val raw = VmTables.vidPermRaw
        IntArray(304) { j ->
            (raw[2 * j].toInt() and 0xFF) or ((raw[2 * j + 1].toInt() and 0xFF) shl 8)
        }
    }

    val textMInvLuts: Array<ByteArray> by lazy {
        val rawLut = AmEncoding.fromHex("7b6674e81fdc6c099a9b13be3879bccc2be6558b5bb08e0989950708ab51e47d3efa3ad87ec803ca0abf615a90a0dd5456613f34cefdd189a4feab5774e56926")
        val out = Array(8) { ByteArray(256) }
        for (m in 0 until 8) {
            val cols = rawLut.copyOfRange(8 * m, 8 * m + 8)
            for (x in 0 until 256) out[m][x] = vidMat8Apply(cols, x.toByte())
        }
        out
    }

    val audDRKUnpacked: Array<AudDrkSpec> by lazy {
        val idx352 = audUnpack9Bit(VmTables.audDRKSpecs396, 352)
        val c0 = VmTables.audDRKC0176
        Array(176) { i ->
            AudDrkSpec(idx352[2 * i].toInt(), idx352[2 * i + 1].toInt(), i and 7, c0[i])
        }
    }

    val audPerm304: IntArray by lazy {
        val ap = audUnpack9Bit(VmTables.audPerm304Packed, 304)
        IntArray(304) { ap[it].toInt() }
    }
}

internal fun vidXtime(a: Byte): Byte {
    val v = a.toInt() and 0xFF
    return if (v and 0x80 != 0) (((v shl 1) xor 0x1B) and 0xFF).toByte() else ((v shl 1) and 0xFF).toByte()
}

internal fun vidGMul(a0: Byte, b0: Byte): Byte {
    var a = a0.toInt() and 0xFF
    var b = b0.toInt() and 0xFF
    var p = 0
    for (i in 0 until 8) {
        if (b and 1 != 0) p = p xor a
        a = vidXtime(a.toByte()).toInt() and 0xFF
        b = b shr 1
    }
    return p.toByte()
}

private fun gm(w: UInt, c: Int): UInt {
    val b = B(w)
    return U32(vidGMul(b, c.toByte()))
}

internal fun vidMCWord(w: UInt): UInt {
    val b0 = w shr 24
    val b1 = (w shr 16) and 0xFFu
    val b2 = (w shr 8) and 0xFFu
    val b3 = w and 0xFFu
    return ((gm(b0, 2) xor gm(b1, 3) xor b2 xor b3) shl 24) or
        ((b0 xor gm(b1, 2) xor gm(b2, 3) xor b3) shl 16) or
        ((b0 xor b1 xor gm(b2, 2) xor gm(b3, 3)) shl 8) or
        (gm(b0, 3) xor b1 xor b2 xor gm(b3, 2))
}

internal fun vidIMCWord(w: UInt): UInt {
    val b0 = w shr 24
    val b1 = (w shr 16) and 0xFFu
    val b2 = (w shr 8) and 0xFFu
    val b3 = w and 0xFFu
    return ((gm(b0, 14) xor gm(b1, 11) xor gm(b2, 13) xor gm(b3, 9)) shl 24) or
        ((gm(b0, 9) xor gm(b1, 14) xor gm(b2, 11) xor gm(b3, 13)) shl 16) or
        ((gm(b0, 13) xor gm(b1, 9) xor gm(b2, 14) xor gm(b3, 11)) shl 8) or
        (gm(b0, 11) xor gm(b1, 13) xor gm(b2, 9) xor gm(b3, 14))
}

internal fun vidAES128Expand(key: ByteArray): Array<UIntArray> {
    val sbox = KeybagTables.keybagAESSBox
    val rcon = byteArrayOf(0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80.toByte(), 0x1B, 0x36)
    val w = UIntArray(44)
    for (i in 0 until 4) w[i] = key.be32(4 * i)
    for (i in 4 until 44) {
        var t = w[i - 1]
        if (i % 4 == 0) {
            t = (t shl 8) or (t shr 24)
            t = (U32(sbox[(t shr 24).toInt()]) shl 24) or (U32(sbox[((t shr 16) and 0xFFu).toInt()]) shl 16) or
                (U32(sbox[((t shr 8) and 0xFFu).toInt()]) shl 8) or U32(sbox[(t and 0xFFu).toInt()])
            t = t xor (U32(rcon[i / 4 - 1]) shl 24)
        }
        w[i] = w[i - 4] xor t
    }
    val rk = Array(11) { UIntArray(4) }
    for (r in 0 until 11) for (j in 0 until 4) rk[r][j] = w[4 * r + j]
    return rk
}

internal fun vidAES128EqDecSchedule(key: ByteArray): Array<UIntArray> {
    val rk = vidAES128Expand(key)
    val out = Array(11) { UIntArray(4) }
    for (j in 0 until 4) out[0][j] = rk[0][j]
    for (r in 1 until 10) for (j in 0 until 4) out[r][j] = vidIMCWord(rk[r][j])
    for (j in 0 until 4) out[10][j] = rk[10][j]
    return out
}

internal fun vidBswap32(w: UInt): UInt =
    ((w and 0xFFu) shl 24) or ((w and 0xFF00u) shl 8) or ((w and 0xFF0000u) shr 8) or (w shr 24)

internal fun vidMat8Apply(cols: ByteArray, x: Byte): Byte {
    var out = 0
    val xv = x.toInt() and 0xFF
    for (i in 0 until 8) {
        if ((xv shr i) and 1 != 0) out = out xor (cols[i].toInt() and 0xFF)
    }
    return out.toByte()
}

internal fun vidApplyUniform8(cols: ByteArray, w: UInt): UInt =
    (U32(vidMat8Apply(cols, B(w shr 24))) shl 24) or
        (U32(vidMat8Apply(cols, B(w shr 16))) shl 16) or
        (U32(vidMat8Apply(cols, B(w shr 8))) shl 8) or
        U32(vidMat8Apply(cols, B(w)))

internal fun vidApplyDiag8(mats: Array<ByteArray>, w: UInt): UInt =
    (U32(vidMat8Apply(mats[0], B(w shr 24))) shl 24) or
        (U32(vidMat8Apply(mats[1], B(w shr 16))) shl 16) or
        (U32(vidMat8Apply(mats[2], B(w shr 8))) shl 8) or
        U32(vidMat8Apply(mats[3], B(w)))

internal fun vidDeriveRKSFromSeed(seed384: ByteArray): Array<UIntArray> {
    val d80 = ByteArray(400)
    seed384.copyInto(d80, 0, 0, 384)
    val sbox = ClassicVmInit.vidSPNSbox
    val c1 = VmTables.vidC1
    val k0Blocks = ClassicVmInit.vidK0Blocks
    for (k in 1 until 24) {
        var kCur: ByteArray
        if (k == 1) {
            val p0 = seed384[0]
            kCur = ByteArray(16)
            for (i in 0 until 16) {
                val v = if (i != 0) B(U32(p0) xor U32(seed384[i])) else p0
                kCur[i] = B(U32(v) xor U32(c1[i]))
            }
            kCur.copyInto(d80, 384, 0, 16)
        } else {
            val off = 16 * (k - 1)
            val pk0 = k0Blocks[k - 2]
            kCur = ByteArray(16)
            for (i in 0 until 16) kCur[i] = B(U32(seed384[off + i]) xor U32(pk0[i]))
        }
        val rks = Array(8) { ByteArray(16) }
        rks[0] = k0Blocks[k - 1].copyOf()
        rks[1] = kCur.copyOf()
        for (r in 0 until 6) {
            val nk = ByteArray(16)
            for (i in 0 until 16) {
                nk[i] = B((U32(kCur[(i + 7) and 15]) xor U32(kCur[(i + 10) and 15])) + U32(kCur[(i + 6) and 15]) - U32(kCur[(i + 3) and 15]))
            }
            kCur = nk
            rks[2 + r] = nk.copyOf()
        }
        val base = 16 * k
        var s = seed384.copyOfRange(base, base + 16)
        for (r in 0 until 7) {
            val rk = rks[r]
            val x = ByteArray(16)
            for (i in 0 until 16) x[i] = B(U32(s[i]) xor U32(rk[i]))
            s[0] = sbox[bxor(x[0], x[4], x[8])]
            s[1] = sbox[bxor(x[4], x[12])]
            s[2] = sbox[bxor(x[8], x[12])]
            s[3] = sbox[x[12].toInt() and 0xFF]
            s[4] = sbox[bxor(x[1], x[5], x[9])]
            s[5] = sbox[bxor(x[5], x[13])]
            s[6] = sbox[bxor(x[9], x[13])]
            s[7] = sbox[x[13].toInt() and 0xFF]
            s[8] = sbox[bxor(x[2], x[6], x[10])]
            s[9] = sbox[bxor(x[6], x[14])]
            s[10] = sbox[bxor(x[10], x[14])]
            s[11] = sbox[x[14].toInt() and 0xFF]
            s[12] = sbox[bxor(x[3], x[7], x[11])]
            s[13] = sbox[bxor(x[7], x[15])]
            s[14] = sbox[bxor(x[11], x[15])]
            s[15] = sbox[x[15].toInt() and 0xFF]
        }
        val rk7 = rks[7]
        for (i in 0 until 16) d80[base + i] = B(U32(s[i]) xor U32(rk7[i]))
    }
    val baseRK = VmTables.vidBaseRK
    val rkBytes = ByteArray(176)
    val mInvLut = ClassicVmInit.vidInvMLUT
    val deps = ClassicVmInit.vidRKDeps
    for (j in 0 until 176) {
        val i1 = deps[j][0]
        val i2 = deps[j][1]
        var v = U32(baseRK[j]) xor U32(d80[i1])
        if (i2 != 0) v = v xor U32(d80[i2])
        rkBytes[j] = mInvLut[j and 7][(v and 0xFFu).toInt()]
    }
    val rksWords = Array(11) { UIntArray(4) }
    for (r in 0 until 11) for (j in 0 until 4) rksWords[r][j] = rkBytes.be32(16 * r + 4 * j)
    return rksWords
}

internal fun vidAESCBCDecrypt(iv16: ByteArray, body320: ByteArray, rks: Array<UIntArray>): ByteArray {
    val td0 = KeybagTables.keybagTD[0]
    val td1 = KeybagTables.keybagTD[1]
    val td2 = KeybagTables.keybagTD[2]
    val td3 = KeybagTables.keybagTD[3]
    val isb = KeybagTables.keybagAESISBox
    val rk10 = rks[10]
    val rk0 = rks[0]
    var p0 = iv16.be32(0)
    var p1 = iv16.be32(4)
    var p2 = iv16.be32(8)
    var p3 = iv16.be32(12)
    val out = ByteArray(320)
    var off = 0
    while (off < 320) {
        val c0 = body320.be32(off)
        val c1 = body320.be32(off + 4)
        val c2 = body320.be32(off + 8)
        val c3 = body320.be32(off + 12)
        var s0 = c0 xor rk10[0]
        var s1 = c1 xor rk10[1]
        var s2 = c2 xor rk10[2]
        var s3 = c3 xor rk10[3]
        for (r in 9 downTo 1) {
            val rk = rks[r]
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
        fun sb(v: UInt) = U32(isb[(v and 0xFFu).toInt()])
        fun sb8(v: UInt, shift: Int) = sb((v shr shift) and 0xFFu)
        val w0 = ((sb(s0 shr 24) shl 24) or (sb8(s3, 16) shl 16) or (sb8(s2, 8) shl 8) or sb(s1)) xor rk0[0] xor p0
        val w1 = ((sb(s1 shr 24) shl 24) or (sb8(s0, 16) shl 16) or (sb8(s3, 8) shl 8) or sb(s2)) xor rk0[1] xor p1
        val w2 = ((sb(s2 shr 24) shl 24) or (sb8(s1, 16) shl 16) or (sb8(s0, 8) shl 8) or sb(s3)) xor rk0[2] xor p2
        val w3 = ((sb(s3 shr 24) shl 24) or (sb8(s2, 16) shl 16) or (sb8(s1, 8) shl 8) or sb(s0)) xor rk0[3] xor p3
        out.putBe32(off, w0)
        out.putBe32(off + 4, w1)
        out.putBe32(off + 8, w2)
        out.putBe32(off + 12, w3)
        p0 = c0; p1 = c1; p2 = c2; p3 = c3
        off += 16
    }
    return out
}

internal fun vidRunVideoVM(seed384: ByteArray, sinfIV: ByteArray, sinfBody: ByteArray): ByteArray {
    if (sinfIV.size != 16) throw ClassicException("classic: sinfIV must be 16 bytes, got ${sinfIV.size}")
    if (sinfBody.size < 320) throw ClassicException("classic: sinfBody must be at least 320 bytes, got ${sinfBody.size}")
    if (seed384.size != 384) throw ClassicException("classic: seed must be 384 bytes")
    val rks = vidDeriveRKSFromSeed(seed384)
    val p = vidAESCBCDecrypt(sinfIV, sinfBody.copyOfRange(0, 320), rks)
    val w0 = p.be32(0); val w1 = p.be32(4); val w2 = p.be32(8); val w3 = p.be32(12)
    var a = w0 xor 0x0B92C955u
    var bSt = w1 xor 0x748FA032u
    var cSt = w2 xor 0x9E27BA6Eu
    var dSt = w3 xor 0x9AAE2B07u
    val stream = ByteArray(304)
    for (i in 0 until 19) {
        val b = bSt and 0xF64049FBu
        val c = cSt and 0xFD89A22Fu
        val d = dSt or 0x3E5AB83Au
        val t = (((b - c) + d + 0x8482AEDCu) * 0x9BAE79BFu)
        val aPlus = a + 0x9B652BA8u
        val x = aPlus xor t xor 0x44B77984u
        val a1 = x + aPlus
        val c1 = c - x
        val d1 = d xor x
        val o = (((x xor c1) xor 0x5E1ABEB5u) - d1 - a1) + 0x08A40BF3u
        a = o
        bSt = o xor c1
        cSt = d1 - o
        dSt = a1 - o
        val off = 16 * i
        stream.putBe32(off, a)
        stream.putBe32(off + 4, bSt)
        stream.putBe32(off + 8, cSt)
        stream.putBe32(off + 12, dSt)
    }
    val state = ByteArray(320)
    for (i in 0 until 16) state[i] = B(U32(p[i]) xor 0x28u)
    val perm = ClassicVmInit.vidPerm
    for (j in 0 until 304) state[16 + j] = B(U32(p[perm[j]]) xor U32(stream[j]) xor 0x28u)
    return state
}

internal fun vidD98PairIndices(r: Int, j: Int): Pair<Int, Int> {
    val w0 = 4 + (10 - r) * 4 + j
    val w1 = when {
        r >= 7 -> 48 + (10 - r) * 4 + j
        r <= 1 -> 64 + (1 - r) * 4 + j
        else -> 76 + j
    }
    return w0 to w1
}

/** Converts a 320-byte video d98 state to the 16-byte AES key via GF(2) nullspace search. */
fun vidD98ToK0(d98Bytes: ByteArray): ByteArray {
    if (d98Bytes.size < 320) throw ClassicException("classic: d98 must be 320 bytes")
    val dw = UIntArray(80)
    for (i in 0 until 80) dw[i] = d98Bytes.le32(4 * i).toUInt()
    val x44 = Array(11) { UIntArray(4) }
    val gmask = VmTables.vidGMask
    for (r in 0 until 11) for (j in 0 until 4) {
        val (w0p, w1p) = vidD98PairIndices(r, j)
        x44[r][j] = vidBswap32(dw[w0p] xor dw[w1p]) xor gmask[r][j]
    }
    val eqCols = Array(64) { UIntArray(6) }
    var colIdx = 0
    val mInv = VmTables.vidMInv
    for (col in 0 until 8) {
        for (row in 0 until 8) {
            val eBasis = ByteArray(8)
            eBasis[col] = (1 shl row).toByte()
            val dk0 = UIntArray(4); val dk1 = UIntArray(4); val dk9 = UIntArray(4); val dk10 = UIntArray(4)
            for (j in 0 until 4) {
                dk0[j] = vidApplyDiag8(mInv, vidApplyUniform8(eBasis, x44[0][j]))
                dk1[j] = vidApplyDiag8(mInv, vidApplyUniform8(eBasis, x44[1][j]))
                dk9[j] = vidApplyDiag8(mInv, vidApplyUniform8(eBasis, x44[9][j]))
                dk10[j] = vidApplyDiag8(mInv, vidApplyUniform8(eBasis, x44[10][j]))
            }
            val k1 = UIntArray(4); val k9 = UIntArray(4)
            for (j in 0 until 4) {
                k1[j] = vidMCWord(dk1[j])
                k9[j] = vidMCWord(dk9[j])
            }
            val eqs = UIntArray(6)
            for (j in 1 until 4) eqs[j - 1] = k1[j] xor dk0[j] xor k1[j - 1]
            for (j in 1 until 4) eqs[3 + j - 1] = dk10[j] xor k9[j] xor dk10[j - 1]
            eqCols[colIdx] = eqs
            colIdx++
        }
    }
    val rows = Array(192) { BooleanArray(64) }
    for (c in 0 until 64) for (eqIdx in 0 until 6) for (bit in 0 until 32) {
        rows[eqIdx * 32 + bit][c] = ((eqCols[c][eqIdx] shr bit) and 1u) != 0u
    }
    var piv = 0
    val pivCols = ArrayList<Int>()
    for (c in 0 until 64) {
        var found = -1
        for (r in piv until 192) if (rows[r][c]) { found = r; break }
        if (found < 0) continue
        val tmp = rows[piv]; rows[piv] = rows[found]; rows[found] = tmp
        for (r in 0 until 192) {
            if (r != piv && rows[r][c]) {
                for (k in c until 64) rows[r][k] = rows[r][k] != rows[piv][k]
            }
        }
        pivCols.add(c)
        piv++
    }
    val isPivot = BooleanArray(64)
    for (pc in pivCols) isPivot[pc] = true
    val basis = ArrayList<ByteArray>()
    for (fc in 0 until 64) {
        if (isPivot[fc]) continue
        val vec = BooleanArray(64)
        vec[fc] = true
        for (idx in pivCols.indices) vec[pivCols[idx]] = rows[idx][fc]
        val b = ByteArray(8)
        for (col in 0 until 8) {
            var v = 0
            for (row in 0 until 8) if (vec[col * 8 + row]) v = v or (1 shl row)
            b[col] = v.toByte()
        }
        basis.add(b)
    }
    if (basis.isEmpty()) throw ClassicException("classic: video sinf2 was not wrapped for this account's FairPlay keybag (no AES-128 key-schedule solution; seed/keybag mismatch)")
    if (basis.size > 12) throw ClassicException("classic: unexpected GF(2) nullspace dimension for video sinf2: ${basis.size}")
    val matches = ArrayList<ByteArray>()
    for (mask in 1 until (1 shl basis.size)) {
        val eCand = ByteArray(8)
        for (bi in basis.indices) {
            if (((mask shr bi) and 1) != 0) {
                val bvec = basis[bi]
                for (c in 0 until 8) eCand[c] = (eCand[c].toInt() xor bvec[c].toInt()).toByte()
            }
        }
        val dk = Array(11) { UIntArray(4) }
        for (r in 0 until 11) for (j in 0 until 4) {
            dk[r][j] = vidApplyDiag8(mInv, vidApplyUniform8(eCand, x44[r][j]))
        }
        val k0 = ByteArray(16)
        for (j in 0 until 4) k0.putBe32(4 * j, dk[0][j])
        val sched = vidAES128EqDecSchedule(k0)
        var eq = true
        loop@ for (r in 0 until 11) for (j in 0 until 4) if (dk[r][j] != sched[r][j]) { eq = false; break@loop }
        if (eq) matches.add(k0)
    }
    if (matches.size != 1) throw ClassicException("classic: video sinf2 failed AES-128 key-schedule verification (matches=${matches.size})")
    return matches[0]
}

internal class RkPair(val i: Int, val j: Int, val xorVal: UInt)

internal fun findRK88Pairs(groups: Array<UIntArray>): List<RkPair> {
    data class CompatEntry(val j: Int, val xorVal: UInt)
    val compat = Array(22) { ArrayList<CompatEntry>() }
    for (i in 0 until 22) {
        val gi = groups[i]
        for (j in i + 1 until 22) {
            val gj = groups[j]
            val x0 = gi[0] xor gj[0]
            if ((gi[1] xor gj[1]) == x0 && (gi[2] xor gj[2]) == x0 && (gi[3] xor gj[3]) == x0) {
                compat[i].add(CompatEntry(j, x0))
                compat[j].add(CompatEntry(i, x0))
            }
        }
    }
    val pairs = ArrayList<RkPair>()
    val used = BooleanArray(22)
    for (i in 0 until 22) {
        if (used[i]) continue
        for (c in compat[i]) {
            if (c.j > i && !used[c.j]) {
                pairs.add(RkPair(i, c.j, c.xorVal))
                used[i] = true; used[c.j] = true
                break
            }
        }
    }
    if (pairs.size == 11) return pairs
    val matched = ArrayList<RkPair>()
    val taken = BooleanArray(22)
    fun bt(idx0: Int): Boolean {
        var idx = idx0
        while (idx < 22 && taken[idx]) idx++
        if (idx == 22) return matched.size == 11
        taken[idx] = true
        for (c in compat[idx]) {
            if (c.j > idx && !taken[c.j]) {
                taken[c.j] = true
                matched.add(RkPair(idx, c.j, c.xorVal))
                if (bt(idx + 1)) return true
                matched.removeAt(matched.size - 1)
                taken[c.j] = false
            }
        }
        taken[idx] = false
        return false
    }
    if (bt(0)) return matched
    throw ClassicException("classic: RK88 pairing failed (greedy pairs=${pairs.size})")
}

internal fun findRK88Chains(groups: Array<UIntArray>, reps: IntArray): List<List<Int>> {
    val adj = LinkedHashMap<Int, MutableList<Int>>()
    val indeg = IntArray(22)
    var totalEdges = 0
    for (a in reps) {
        val ga = groups[a]
        for (b in reps) {
            if (a == b) continue
            val gb = groups[b]
            val d1 = gb[1] xor gb[0] xor ga[1]
            if ((gb[2] xor gb[1] xor ga[2]) == d1 && (gb[3] xor gb[2] xor ga[3]) == d1) {
                adj.getOrPut(a) { ArrayList() }.add(b)
                indeg[b]++
                totalEdges++
            }
        }
    }
    if (totalEdges == 0) throw ClassicException("classic: RK88 chain has no valid edges (seed/keybag mismatch)")
    val starts = ArrayList<Int>()
    for (r in adj.keys) if (indeg[r] == 0) starts.add(r)
    var allSingle = true
    for (vs in adj.values) if (vs.size != 1) { allSingle = false; break }
    if (starts.size == 1 && allSingle) {
        val chain = ArrayList<Int>()
        chain.add(starts[0])
        val seen = HashSet<Int>()
        seen.add(starts[0])
        while (true) {
            val vs = adj[chain.last()]
            if (vs == null || vs.isEmpty()) break
            val nxt = vs[0]
            if (!seen.add(nxt)) break
            chain.add(nxt)
        }
        if (chain.size == 9) return listOf(chain)
    }
    val orderedRoots = ArrayList<Int>(starts)
    for (r in adj.keys) {
        if (adj.containsKey(r) && indeg[r] != 0) orderedRoots.add(r)
    }
    val chains = ArrayList<List<Int>>()
    fun dfs(node: Int, path: List<Int>, visited: HashSet<Int>) {
        if (path.size == 9) {
            chains.add(path.toList())
            return
        }
        val nbs = adj[node] ?: return
        for (nb in nbs) {
            if (!visited.contains(nb)) {
                visited.add(nb)
                dfs(nb, path + nb, visited)
                visited.remove(nb)
            }
        }
    }
    for (root in orderedRoots) {
        val visited = HashSet<Int>()
        visited.add(root)
        dfs(root, listOf(root), visited)
    }
    if (chains.isEmpty()) throw ClassicException("classic: RK88 chain start ambiguous (starts=${starts.size} edges=$totalEdges)")
    return chains
}

internal fun decodeRK88(rk88: UIntArray, mInv: Array<ByteArray>): ByteArray {
    if (rk88.size < 88) throw ClassicException("classic: need 88 RK words, got ${rk88.size}")
    val groups = Array(22) { UIntArray(4) }
    for (g in 0 until 22) for (k in 0 until 4) groups[g][k] = rk88[4 * g + k]
    val pairs = findRK88Pairs(groups)
    val reps = IntArray(pairs.size) { pairs[it].i }
    val chains = findRK88Chains(groups, reps)
    for (chain in chains) {
        val inChain = HashSet<Int>(chain)
        val rem = reps.filter { !inChain.contains(it) }
        if (rem.size != 2) continue
        val g1 = groups[chain[0]]
        val dk0_1 = vidMCWord(vidApplyDiag8(mInv, g1[1] xor g1[0]))
        val dk0_2 = vidMCWord(vidApplyDiag8(mInv, g1[2] xor g1[1]))
        val dk0_3 = vidMCWord(vidApplyDiag8(mInv, g1[3] xor g1[2]))
        for (pair in listOf(rem[0] to rem[1], rem[1] to rem[0])) {
            val r0ID = pair.first
            val r10ID = pair.second
            val g0 = groups[r0ID]
            val c0_1 = vidApplyDiag8(mInv, g0[1]) xor dk0_1
            val c0_2 = vidApplyDiag8(mInv, g0[2]) xor dk0_2
            val c0_3 = vidApplyDiag8(mInv, g0[3]) xor dk0_3
            if (!(c0_1 == c0_2 && c0_2 == c0_3)) continue
            val dk0_0 = vidApplyDiag8(mInv, g0[0]) xor c0_1
            val k0 = ByteArray(16)
            k0.putBe32(0, dk0_0)
            k0.putBe32(4, dk0_1)
            k0.putBe32(8, dk0_2)
            k0.putBe32(12, dk0_3)
            val sched = vidAES128EqDecSchedule(k0)
            val order = ArrayList<Int>()
            order.add(r0ID); order.addAll(chain); order.add(r10ID)
            var okRounds = 0
            for (rIdx in order.indices) {
                val gid = order[rIdx]
                val m0 = vidApplyDiag8(mInv, groups[gid][0]) xor sched[rIdx][0]
                if ((vidApplyDiag8(mInv, groups[gid][1]) xor sched[rIdx][1]) == m0 &&
                    (vidApplyDiag8(mInv, groups[gid][2]) xor sched[rIdx][2]) == m0 &&
                    (vidApplyDiag8(mInv, groups[gid][3]) xor sched[rIdx][3]) == m0
                ) okRounds++
            }
            if (okRounds == 11) return k0
        }
    }
    throw ClassicException("classic: audio RK88 failed AES-128 key-schedule verification")
}

internal fun decodeAudioRK88(rk88: UIntArray): ByteArray = decodeRK88(rk88, VmTables.audMInv)
internal fun decodeTextRK88(rk88: UIntArray): ByteArray = decodeRK88(rk88, VmTables.textMInv)

internal fun audUnpack9Bit(blob: ByteArray, count: Int): UIntArray {
    val vals = UIntArray(count)
    var acc = 0u
    var nbits = 0
    var pos = 0
    for (idx in 0 until count) {
        while (nbits < 9) {
            acc = acc or (U32(blob[pos]) shl nbits)
            pos++
            nbits += 8
        }
        vals[idx] = acc and 0x1FFu
        acc = acc shr 9
        nbits -= 9
    }
    return vals
}

internal fun audDecryptSeed384(seed384: ByteArray): ByteArray {
    val sbox = ClassicVmInit.vidSPNSbox
    val mask = VmTables.audSeedMask384
    val b0 = U32(seed384[0]) xor U32(mask[0])
    var s = ByteArray(16)
    s[0] = B(b0)
    for (j in 1 until 16) s[j] = B(U32(seed384[j]) xor b0 xor U32(mask[j]))
    val out = ByteArray(384)
    s.copyInto(out, 0)
    for (blk in 0 until 23) {
        val off = 16 + (blk shl 4)
        val cw = ByteArray(16)
        for (j in 0 until 16) cw[j] = B(U32(seed384[off + j]) xor U32(mask[off + j]))
        var a = cw.copyOf()
        var k = s.copyOf()
        for (round in 0 until 7) {
            val n = ByteArray(16)
            n[0] = B(U32(sbox[bxor(a[0], a[4], a[8])]) xor U32(k[0]))
            n[1] = B(U32(sbox[bxor(a[4], a[12])]) xor U32(k[1]))
            n[2] = B(U32(sbox[bxor(a[8], a[12])]) xor U32(k[2]))
            n[3] = B(U32(sbox[a[12].toInt() and 0xFF]) xor U32(k[3]))
            n[4] = B(U32(sbox[bxor(a[1], a[5], a[9])]) xor U32(k[4]))
            n[5] = B(U32(sbox[bxor(a[5], a[13])]) xor U32(k[5]))
            n[6] = B(U32(sbox[bxor(a[9], a[13])]) xor U32(k[6]))
            n[7] = B(U32(sbox[a[13].toInt() and 0xFF]) xor U32(k[7]))
            n[8] = B(U32(sbox[bxor(a[2], a[6], a[10])]) xor U32(k[8]))
            n[9] = B(U32(sbox[bxor(a[6], a[14])]) xor U32(k[9]))
            n[10] = B(U32(sbox[bxor(a[10], a[14])]) xor U32(k[10]))
            n[11] = B(U32(sbox[a[14].toInt() and 0xFF]) xor U32(k[11]))
            n[12] = B(U32(sbox[bxor(a[3], a[7], a[11])]) xor U32(k[12]))
            n[13] = B(U32(sbox[bxor(a[7], a[15])]) xor U32(k[13]))
            n[14] = B(U32(sbox[bxor(a[11], a[15])]) xor U32(k[14]))
            n[15] = B(U32(sbox[a[15].toInt() and 0xFF]) xor U32(k[15]))
            val nk = ByteArray(16)
            for (i in 0 until 16) {
                nk[i] = B((U32(k[(i + 7) and 15]) xor U32(k[(i + 10) and 15])) + U32(k[(i + 6) and 15]) - U32(k[(i + 3) and 15]))
            }
            a = n
            k = nk
        }
        a.copyInto(out, off)
        s = cw.copyOf()
    }
    return out
}

internal fun audDeriveEqRKS(seed384: ByteArray): Array<UIntArray> {
    val dec = audDecryptSeed384(seed384)
    val b = ByteArray(176)
    val specs = ClassicVmInit.audDRKUnpacked
    val luts = ClassicVmInit.textMInvLuts
    for (i in 0 until 176) {
        val sp = specs[i]
        val idx = (U32(dec[sp.k0]) xor U32(dec[sp.k1])).toInt() and 0xFF
        b[i] = B(U32(sp.c0) xor U32(luts[sp.tbl][idx]))
    }
    val rks = Array(11) { UIntArray(4) }
    for (r in 0 until 11) {
        val base = r shl 4
        for (j in 0 until 4) rks[r][j] = b.be32(base + 4 * j)
    }
    val rev = Array(11) { UIntArray(4) }
    for (r in 0 until 11) for (j in 0 until 4) rev[10 - r][j] = rks[r][j]
    return rev
}

internal fun audPRNGStream304(hdr16: ByteArray): ByteArray {
    var x0 = hdr16.be32(0) xor 0xC7F83DFEu
    var x1 = hdr16.be32(4) xor 0x1A090DCCu
    var x2 = hdr16.be32(8) xor 0x6C96DFA0u
    var x3 = hdr16.be32(12) xor 0x5703BA80u
    val out = ByteArray(304)
    for (i in 0 until 19) {
        val a = x0 xor 0x1728345Fu
        val b = x1 xor 0x86692168u
        val c = x2 and 0x6ED410DDu
        val d = x3 - 0xA4948C46u
        val t = (((((d - b)) xor c xor 0x8784A958u) - 0xF3A082CBu + a) * 0xD50C5A3Du)
        val p = b - t
        val q = c + t
        val r = b + 0x5FF19409u - q
        val u = t xor a
        x0 = (r xor u) * 0x19BC0307u
        x1 = p - x0
        x2 = q - x0
        x3 = u xor x0
        val off = i shl 4
        out.putBe32(off, x0)
        out.putBe32(off + 4, x1)
        out.putBe32(off + 8, x2)
        out.putBe32(off + 12, x3)
    }
    return out
}

internal fun runAudioVM(seed384: ByteArray, sinfIV: ByteArray, sinfBody: ByteArray): UIntArray {
    val out = UIntArray(88)
    if (sinfIV.size != 16) throw ClassicException("classic: sinfIV must be 16 bytes, got ${sinfIV.size}")
    if (sinfBody.size < 320) throw ClassicException("classic: sinfBody must be at least 320 bytes, got ${sinfBody.size}")
    val eqRks = audDeriveEqRKS(seed384.copyOf(384))
    val raw = vidAESCBCDecrypt(sinfIV, sinfBody.copyOfRange(0, 320), eqRks)
    val stm = audPRNGStream304(raw.copyOfRange(0, 16))
    val s = ByteArray(320)
    raw.copyInto(s, 0, 0, 16)
    val perm = ClassicVmInit.audPerm304
    for (i in 0 until 304) s[16 + i] = B(U32(raw[perm[i]]) xor U32(stm[i]))
    val aCols = ByteArray(8); val bCols = ByteArray(8); val eCols = ByteArray(8)
    for (j in 0 until 8) {
        aCols[j] = B(U32(s[288 + j]) xor U32(s[304 + j]) xor U32(VmTables.audCA[j]))
        bCols[j] = B(U32(s[296 + j]) xor U32(s[312 + j]) xor U32(VmTables.audCB[j]))
    }
    for (j in 0 until 8) eCols[j] = vidMat8Apply(aCols, bCols[j])
    val eTbl = ByteArray(256)
    for (x in 0 until 256) eTbl[x] = vidMat8Apply(eCols, x.toByte())
    for (g in VmTables.audGroups11) {
        val o1 = g.b1 shl 4
        val o2 = g.b2 shl 4
        val ga4 = g.ga shl 2
        val gb4 = g.gb shl 2
        for (w in 0 until 4) {
            val j = w shl 2
            val word = (U32(eTbl[bxor(s[o1 + j], s[o2 + j], g.cs[j])]) shl 24) or
                (U32(eTbl[bxor(s[o1 + j + 1], s[o2 + j + 1], g.cs[j + 1])]) shl 16) or
                (U32(eTbl[bxor(s[o1 + j + 2], s[o2 + j + 2], g.cs[j + 2])]) shl 8) or
                U32(eTbl[bxor(s[o1 + j + 3], s[o2 + j + 3], g.cs[j + 3])])
            out[ga4 + w] = word xor g.ma
            out[gb4 + w] = word xor g.mb
        }
    }
    return out
}

internal fun textDeriveEqRKS(seed384: ByteArray): Array<UIntArray> {
    val buf = ByteArray(384)
    val p0 = seed384[0]
    buf[0] = p0
    val cInit = VmTables.vidC1
    var h = ByteArray(16)
    h[0] = B(U32(p0) xor U32(cInit[0]))
    for (i in 1 until 16) {
        val v = B(U32(p0) xor U32(seed384[i]))
        buf[i] = v
        h[i] = B(U32(v) xor U32(cInit[i]))
    }
    val q = ClassicVmInit.vidSPNSbox
    val k0Blocks = ClassicVmInit.vidK0Blocks
    for (k in 1 until 24) {
        val cur = seed384.copyOfRange(16 * k, 16 * (k + 1))
        val rk = k0Blocks[k - 1]
        val x = ByteArray(16)
        for (i in 0 until 16) x[i] = B(U32(cur[i]) xor U32(rk[i]))
        val s = ByteArray(16)
        for (c in 0 until 4) {
            val a = x[c]; val b = x[4 + c]; val cc = x[8 + c]; val d = x[12 + c]
            s[c] = q[bxor(a, b, cc)]
            s[4 + c] = q[bxor(b, d)]
            s[8 + c] = q[bxor(cc, d)]
            s[12 + c] = q[d.toInt() and 0xFF]
        }
        var hk = h.copyOf()
        for (round in 0 until 6) {
            val t = ByteArray(16)
            for (r in 0 until 4) for (c in 0 until 4) {
                t[4 * r + c] = B(U32(s[4 * c + r]) xor U32(hk[4 * r + c]))
            }
            for (c in 0 until 4) {
                val a = t[c]; val b = t[4 + c]; val cc = t[8 + c]; val d = t[12 + c]
                s[c] = q[bxor(a, b, cc)]
                s[4 + c] = q[bxor(b, d)]
                s[8 + c] = q[bxor(cc, d)]
                s[12 + c] = q[d.toInt() and 0xFF]
            }
            val nh = ByteArray(16)
            for (i in 0 until 16) {
                nh[i] = B((U32(hk[(i + 10) and 15]) xor U32(hk[(i + 7) and 15])) + U32(hk[(i + 6) and 15]) - U32(hk[(i + 3) and 15]))
            }
            hk = nh
        }
        val off = 16 * k
        for (r in 0 until 4) for (c in 0 until 4) {
            buf[off + 4 * r + c] = B(U32(s[4 * c + r]) xor U32(hk[4 * r + c]))
        }
        h = x.copyOf()
    }
    val luts = ClassicVmInit.textMInvLuts
    val eqMap = VmTables.textEqMap
    val rks = Array(11) { UIntArray(4) }
    var idx = 0
    for (round in 0 until 11) {
        for (col in 0 until 4) {
            val baseLut = if (col and 1 != 0) 4 else 0
            var w = 0u
            for (row in 0 until 4) {
                val entry = eqMap[idx]
                idx++
                val aIdx = entry[0]
                val bIdx = entry[1]
                val cIdx = entry[2].toByte()
                w = (w shl 8) or U32(luts[baseLut + row][bxor(buf[aIdx], buf[bIdx], cIdx)])
            }
            rks[round][col] = w
        }
    }
    val rev = Array(11) { UIntArray(4) }
    for (r in 0 until 11) for (j in 0 until 4) rev[10 - r][j] = rks[r][j]
    return rev
}

internal fun runTextVM(seed384: ByteArray, sinfIV: ByteArray, sinfBody: ByteArray): UIntArray {
    val rk = UIntArray(88)
    if (sinfIV.size != 16) throw ClassicException("classic: sinfIV must be 16 bytes, got ${sinfIV.size}")
    if (sinfBody.size < 320) throw ClassicException("classic: sinfBody must be at least 320 bytes, got ${sinfBody.size}")
    val eqRks = textDeriveEqRKS(seed384.copyOf(384))
    val h2Pre = vidAESCBCDecrypt(sinfIV, sinfBody.copyOfRange(0, 320), eqRks)
    val h2 = ByteArray(320)
    val perm = VmTables.textPerm
    for (i in 0 until 320) h2[i] = h2Pre[perm[i]]
    for (i in 0 until 16) h2[i] = B(U32(h2[i]) xor U32(VmTables.textK4[i]))
    var w0 = h2.be32(0)
    var w1 = h2.be32(4)
    var w2 = h2.be32(8)
    var w3 = h2.be32(12)
    for (blk in 1 until 20) {
        val a0 = w0 and 0x84465EFFu
        val a1 = w1 and 0x3F9909B2u
        val a2 = w2 xor 0x402EE900u
        val a3 = w3 or 0xD0623C75u
        val t1 = (((a3 + a1) xor 0xB851DB16u) + 0xB0E02C5Cu)
        val t2 = a2 + t1
        val t3 = (a0 xor t2) + 0x33BFC7AFu
        val d1 = a1 - t3
        val d2 = a2 - t3
        val u = (d2 + (d1 xor t3)) - 0x54B5BC05u
        val v = a0 xor t3
        w0 = v xor u xor 0x8EB846BEu
        w1 = w0 + d1
        w2 = w0 + d2
        w3 = v xor w0
        val off = 16 * blk
        val x0 = h2.be32(off); val x1 = h2.be32(off + 4); val x2 = h2.be32(off + 8); val x3 = h2.be32(off + 12)
        h2.putBe32(off, x0 xor w0)
        h2.putBe32(off + 4, x1 xor w1)
        h2.putBe32(off + 8, x2 xor w2)
        h2.putBe32(off + 12, x3 xor w3)
    }
    val matA = ByteArray(8); val matB = ByteArray(8); val matC = ByteArray(8)
    for (i in 0 until 8) {
        matA[i] = B(U32(h2[288 + i]) xor U32(h2[304 + i]) xor U32(VmTables.textCA[i]))
        matB[i] = B(U32(h2[296 + i]) xor U32(h2[312 + i]) xor U32(VmTables.textCB[i]))
    }
    for (j in 0 until 8) matC[j] = vidMat8Apply(matA, matB[j])
    val h1 = ByteArray(256)
    for (x in 0 until 256) h1[x] = vidMat8Apply(matC, x.toByte())
    for (rd in VmTables.textS5Rounds) {
        val cb = rd.ca xor rd.diff
        for (j in 0 until 4) {
            val off = 4 * j
            val w = (U32(h1[bxor(h2[rd.base + off], h2[rd.partner + off], rd.kin[off])]) shl 24) or
                (U32(h1[bxor(h2[rd.base + off + 1], h2[rd.partner + off + 1], rd.kin[off + 1])]) shl 16) or
                (U32(h1[bxor(h2[rd.base + off + 2], h2[rd.partner + off + 2], rd.kin[off + 2])]) shl 8) or
                U32(h1[bxor(h2[rd.base + off + 3], h2[rd.partner + off + 3], rd.kin[off + 3])])
            rk[rd.ga * 4 + j] = w xor rd.ca
            rk[rd.gb * 4 + j] = w xor cb
        }
    }
    return rk
}

private fun resolveMediaSeed(sinf2: ByteArray, ctx: ClassicSeedContext?): ByteArray {
    if (ctx != null) {
        val seed = try {
            ctx.resolveSeed(sinf2)
        } catch (e: ClassicException) {
            throw ClassicException("classic: classic account seed derivation failed: ${e.message}")
        }
        if (seed != null) return seed
    }
    throw ClassicException("classic: Classic media seed is not configured for this account (provide IC-Info.sids + device.json or <state>/media_d80.bin)")
}

/** DeriveVideoKeyIV derives (key16, iv16) for a Classic video track. */
fun deriveVideoKeyIV(sinf2: ByteArray): TrackKey = deriveVideoKeyIVWithContext(sinf2, null)

/** DeriveVideoKeyIVWithContext derives a Classic video track key using an optional seed context. */
fun deriveVideoKeyIVWithContext(sinf2: ByteArray, ctx: ClassicSeedContext?): TrackKey {
    val (tt, hasTT) = sinf2TrackType(sinf2)
    if (hasTT && tt != trackTypeVideo) throw ClassicException("classic: sinf2 track type is not video: 0x${tt.toString(16)}")
    val iv = ivFromSinf2(sinf2)
    val (sinfIV, sinfBody) = parseVideoSinf2(sinf2)
    val seed = resolveMediaSeed(sinf2, ctx)
    val d98 = vidRunVideoVM(seed.copyOf(384), sinfIV, sinfBody)
    val key = vidD98ToK0(d98)
    return TrackKey(key, iv)
}

/** DeriveAudioKeyIV derives (key16, iv16) for a Classic audio/subtitle track. */
fun deriveAudioKeyIV(sinf2: ByteArray): TrackKey = deriveAudioKeyIVWithContext(sinf2, null)

/** DeriveAudioKeyIVWithContext derives an audio key (TT=0x24, or text for TT=0x23) with optional context. */
fun deriveAudioKeyIVWithContext(sinf2: ByteArray, ctx: ClassicSeedContext?): TrackKey {
    val (tt, hasTT) = sinf2TrackType(sinf2)
    if (hasTT && tt == trackTypeText) return deriveTextKeyIVWithContext(sinf2, ctx)
    if (hasTT && tt != trackTypeAudio) throw ClassicException("classic: sinf2 track type is not audio: 0x${tt.toString(16)}")
    val (iv, sinfIV, sinfBody) = parseAudioSinf2(sinf2)
    val seed = resolveMediaSeed(sinf2, ctx)
    val rk = runAudioVM(seed.copyOf(384), sinfIV, sinfBody)
    val key = decodeAudioRK88(rk)
    return TrackKey(key, iv)
}

/** DeriveTextKeyIV derives (key16, iv16) for a Classic text/subtitle track (TT=0x23). */
fun deriveTextKeyIV(sinf2: ByteArray): TrackKey = deriveTextKeyIVWithContext(sinf2, null)

/** DeriveTextKeyIVWithContext derives a subtitle/text key using an optional seed context. */
fun deriveTextKeyIVWithContext(sinf2: ByteArray, ctx: ClassicSeedContext?): TrackKey {
    val (tt, hasTT) = sinf2TrackType(sinf2)
    if (hasTT && tt != trackTypeText) throw ClassicException("classic: sinf2 track type is not text/subtitle: 0x${tt.toString(16)}")
    val (iv, sinfIV, sinfBody) = parseAudioSinf2(sinf2)
    val seed = resolveMediaSeed(sinf2, ctx)
    val rk = runTextVM(seed.copyOf(384), sinfIV, sinfBody)
    val key = decodeTextRK88(rk)
    return TrackKey(key, iv)
}

/** DeriveTrackKeyIV derives (key16, iv16) for a Classic track ("audio", "video", or "subtitle"). */
fun deriveTrackKeyIV(sinf2: ByteArray, track: String): TrackKey = deriveTrackKeyIVWithContext(sinf2, track, null)

/** DeriveTrackKeyIVWithContext derives a track key with an optional seed context. */
fun deriveTrackKeyIVWithContext(sinf2: ByteArray, track: String, ctx: ClassicSeedContext?): TrackKey {
    val normalized = track.trim().lowercase()
    if (normalized != "video" && normalized != "audio" && normalized != "subtitle" && normalized != "text" && normalized != "clcp") {
        throw ClassicException("classic: track must be 'audio', 'video', or 'subtitle'")
    }
    val (tt, hasTT) = sinf2TrackType(sinf2)
    var expected = ""
    if (hasTT) expected = ttToTrack[tt] ?: ""
    var requested = normalized
    if (normalized == "text" || normalized == "clcp") requested = "subtitle"
    if (expected != "" && requested != expected && !(expected == "subtitle" && normalized == "audio")) {
        throw ClassicException("classic: sinf2 track type does not match requested track \"$normalized\" (type=0x${tt.toString(16)})")
    }
    if (hasTT && tt == trackTypeText) return deriveTextKeyIVWithContext(sinf2, ctx)
    if (hasTT && tt == trackTypeAudio) return deriveAudioKeyIVWithContext(sinf2, ctx)
    if (normalized == "video") return deriveVideoKeyIVWithContext(sinf2, ctx)
    if (normalized == "subtitle" || normalized == "text" || normalized == "clcp") return deriveTextKeyIVWithContext(sinf2, ctx)
    return deriveAudioKeyIVWithContext(sinf2, ctx)
}
