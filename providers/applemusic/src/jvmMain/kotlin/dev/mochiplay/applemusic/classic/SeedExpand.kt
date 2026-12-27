package dev.mochiplay.applemusic.classic

private const val SEED_INV_A7 = 0x17u

internal fun seedRotl32(value: UInt, shift0: UInt): UInt {
    val s = shift0.toInt()
    return (value shl s) or (value shr (32 - s))
}

internal fun seedRotr32(value: UInt, shift0: UInt): UInt {
    val s = shift0.toInt()
    return (value shr s) or (value shl (32 - s))
}

internal fun seedRotl8(value0: UInt, shift0: UInt): UInt {
    val value = value0 and 0xFFu
    val shift = (shift0 and 7u).toInt()
    return ((value shl shift) or (value shr ((8 - shift) and 7))) and 0xFFu
}

internal fun seedRor8(value0: UInt, shift0: UInt): UInt {
    val value = value0 and 0xFFu
    val shift = (shift0 and 7u).toInt()
    return ((value shr shift) or (value shl ((8 - shift) and 7))) and 0xFFu
}

internal fun seedMaj(a: UInt, b: UInt, c: UInt): UInt = (a and b) or (c and (a or b))
internal fun seedMux(s: UInt, t: UInt, f: UInt): UInt = (s and t) or ((s xor 0xFFu) and f)

private fun s980(i: UInt): UInt = U32(SeedExpandTables.seedT980[(i and 0xFFu).toInt()])
private fun s40a(i: UInt): UInt = U32(SeedExpandTables.seedT40A90[(i and 0xFFu).toInt()])
private fun s770(i: UInt): UInt = U32(SeedExpandTables.seedT770[(i and 0xFFu).toInt()])
private fun s116(i: UInt): UInt = U32(SeedExpandTables.seedT1160[(i and 0xFFu).toInt()])
private fun s98f(i: UInt): UInt = U32(SeedExpandTables.seedT98F10[(i and 0xFFu).toInt()])
private fun scc8(i: UInt): UInt = U32(SeedExpandTables.seedTCC8F0[(i and 0xFFu).toInt()])
private fun s442(i: UInt): UInt = U32(SeedExpandTables.seedT44240[(i and 0xFFu).toInt()])
private fun sb64(i: UInt): UInt = U32(SeedExpandTables.seedTB64A0[(i and 0xFFu).toInt()])

/** Port of deriveSeedKey16 in seed_expand.go. */
internal fun deriveSeedKey16(uIn16: ByteArray, key60: ByteArray, tagA: ULong, tagB: ULong): ByteArray {
    val m32 = 0xFFFFFFFFu
    val m16 = 0xFFFFu

    // S1: derive 128-byte expanded parameter buffer
    val p0 = SeedExpandTables.seedP0Base
    val p128 = ByteArray(128)
    for (i in 0 until 128) {
        var x = U32(p0[i])
        if (i % 3 == 2) x = (x - 0x2Fu) and 0xFFu
        if (i % 4 == 1) x = x xor (U32(tagB shr (i shr 2)) and 0xFFu)
        if (i % 3 == 1) x = x xor (U32(tagA shr (i shr 2)) and 0xFFu)
        if (i % 3 == 2) x = (x + 0x2Fu) and 0xFFu
        p128[i] = B(x xor U32(key60[i % 60]))
    }
    val p128Raw = ByteArray(128)
    for (i in 0 until 128) {
        val b = p128[i]
        p128Raw[i] = B((0x17u * ((U32(b) - 0x12u) and 0xFFu)) and 0xFFu)
    }

    // S2: initial 16-byte key state (stored without the 0x4A XOR mask)
    val k16 = ByteArray(16)
    for (i in 0 until 16) {
        k16[i] = B(s980(uIn16.u8(i)) xor s40a(U32(p128[i])) xor 0x20u)
    }

    // S3: populate 20x19 matrix (stored XORed with 0x495B1272)
    var r11 = 0xCEB0u
    var m50 = 0xABE3u
    var di = 0xA2C4u
    var r9 = 0xD61Fu
    val mat = Array(20) { UIntArray(19) }
    for (c in 0 until 19) {
        val cPrev = (c - 1 + 19) % 19
        for (r in 0 until 20) {
            val diU = (di xor 0x5362u) and m16
            val b0 = uIn16.u8(((((diU xor 7u) + 2u * diU) + 9u) and 0xFu))
            val b1 = uIn16.u8((r11 + 4u) and 0xFu)
            val b2 = U32(p128.u8((r9 + 5u) and 0x7Fu))
            val b3 = U32(p128.u8((m50 and 0x7Fu) xor 0x14u))
            var s = b0 or (b2 shl 8) or (b1 shl 16) or (b3 shl 24)
            if (r > 1 && c > 1) {
                val prevRaw = mat[(r - 1) % 20][cPrev] xor 0x495B1272u
                s = (s + seedRotl32(prevRaw, 17u) + 0x0E2FE5D9u) and m32
            }
            mat[r][c] = s xor 0x495B1272u
            val aIdx = (m50 xor 0x896Eu) and m16
            val bA = uIn16.u8(((((aIdx xor 0xBu) + 2u * (aIdx and 3u)) + 5u) and 0xFu))
            val bC = U32(p128.u8((r11 + 0x73u) and 0x7Fu))
            r9 = (r9 + 0x0C00u * s + 0x95D9u * bA + 0xF194u) and m16
            r11 = (r11 + 0x235Fu) and m16
            m50 = (m50 xor 0xF1FAu) and m16
            di = (((diU + 0x5C96u * s + 0x5D84u * bC + 0xE8D4u) and m16) xor 0x5362u)
        }
    }

    // S4: 19x20 matrix diffusion + conditional k16 updates
    for (col in 0 until 19) {
        val rcxOuter = 0x728Du + col.toUInt()
        val edxOuter = (rcxOuter + 0xA0EDB992u) and m32
        for (row in 0 until 20) {
            val r15Loop = 0x4BFEu + row.toUInt()
            val m40 = r9
            val diX = (di xor 0x5362u) and m16
            val srcR = (((row.toUInt() xor diX) and m16) % 20u).toInt()
            val r12 = r9 and m16
            val add = if (r12 < 0x25FBu) 0x10000u else 0u
            val srcC = ((r12 + add + edxOuter + 0x5F11ADE6u) % 19u).toInt()
            val rotVal = seedRotr32(mat[srcR][srcC] xor 0x495B1272u, 17u)
            val netRot = (0x39C273B6u - rotVal) and m32

            val r11W = r11 and m16
            val r15Flag = if (r11W < 0x4BECu) 0x10000u else 0u
            val bT980 = s980(uIn16.u8((r11W + 4u) and 0xFu))
            val eaxN = ((mat[row][col] xor 0x495B1272u) +
                (bT980 xor 0xE28808CBu) -
                2u * ((bT980 xor 0x42u) and 0x56u) +
                netRot) and m32
            val r11Val = (eaxN + 0x1D33B549u) and m32
            val r13 = r11Val xor 0x495B1272u
            mat[row][col] = r13

            var r8 = r11
            val bU1 = uIn16.u8((r12 + 0x5F11ADE5u) and 0xFu)
            val edxU1 = ((bU1 xor 0xFEBFBD77u) + 2u * (bU1 and 0x77u)) and m32

            val si50 = (m50 xor 0x7894u) and m16
            val r12_50 = (si50 xor 0xDA947F37u) and m32
            val r10_50m = si50 and 0x7F37u
            val bU2 = s770(uIn16.u8((r12_50 + 2u * r10_50m + 9u) and 0xFu))
            val ecxU2 = ((bU2 xor 0x76DFED76u) + 2u * ((bU2 xor 8u) and 0x3Cu)) and m32
            val ecxS = (0x2FDDu * ecxU2 +
                0x2656u * edxU1 +
                ((0x1F3B0u * r11Val) and 0xFC0u) +
                ((0xF9D8u * r11Val) xor 0x87E6u) +
                0x5754u) and m32
            val esiS = ((ecxS xor 0x6BEFu) + diX + 2u * (ecxS and 0xFFFFEBEFu)) and m32
            di = ((esiS + 0x1142u) and m16) xor 0x5362u

            val cxDi = (di xor 0x5362u) and m16
            val m98 = cxDi and 0xAB57u
            val m58 = (cxDi xor 0x1FCBAB57u) and m32
            val bP1 = U32(p128.u8((m58 + 2u * m98 + 0x29u) and 0x7Fu))
            val ecxP1 = ((bP1 xor 0x79F33DFDu) + 2u * (bP1 and 0xFFFFFFFDu)) and m32

            val bP2 = s116(U32(p128.u8((r12_50 + 2u * r10_50m + 0x49u) and 0x7Fu)))
            val edxP2 = ((bP2 xor 0xB6F8u) + 2u * ((bP2 xor 6u) and 0xFFFFFFEEu)) and m32
            val r14N = (0xC06Bu * edxP2 +
                0xC686u * ecxP1 +
                ((0x4E72u * r11Val) and 0x9F9Cu) +
                ((0x2739u * r11Val) xor 0xCFCEu) +
                0x1A4Au) and m32
            val r11N = ((r14N xor 0x7D7Fu) + m40) and m32

            val tIn = (r11W + r15Flag + 0x3163914u) and m32
            val bT116 = s116(((((tIn and 0xFFu) - ((2u * tIn) and 0x16Eu) + 0x4D7E04B7u) xor 0x4D7E04B7u) and 0xFFu))
            r8 = (r8 - r15Loop + ((bT116 xor 0xFFFFC207u) and m32) - ((2u * (bT116 xor 6u)) and 0xFFFFFFDCu) + 0xFFFFB686u) and m16

            val bT98f = s98f((r12_50 + 2u * r10_50m + 0xC9u) and 0xFFu)
            val edi98 = (((bT98f xor 0x7A17u) + rcxOuter) + 2u * ((bT98f xor 0x60u) and 0x73u)) and m32
            val ecx98 = ((((edi98 + 0xFFFFEFC0u) - ((2u * edi98 + 0xFFFF6222u) and 0xFFFF9422u) + 0xB62u) xor m50)) and m32
            m50 = (ecx98 xor 0x4A11u) and m16
            val cxCmp = (ecx98 xor 0x3285u) and m16
            val r14Nm = r14N and 0xFFFFFD7Fu
            val dxCmp = (r11N + 2u * r14Nm + 0x2840u) and m16

            if (dxCmp >= cxCmp) {
                val kIdx = ((m58 + 2u * m98 + 9u) and 0xFu).toInt()
                var cB = (r13 and 0xFFu) xor 0x94u
                cB = ((cB - ((2u * cB) and 0xFFFFFFF2u) + 0x36F9u) xor 0x14DFu) and m32
                cB = ((cB - ((2u * cB) and 0x42B8u) + 0x91E755Cu) xor 0x91E579Cu) and 0xFFu
                k16[kIdx] = B(U32(k16[kIdx]) + (scc8(cB) xor 0x16u))
            }

            r9 = (r11N + 2u * r14Nm + 0x4E3Bu) and m16
            r11 = r8
        }
    }

    // S5: 98 iterations of matrix-drop random walks
    for (it in 0 until 98) {
        val r12 = 0x3B79u + it.toUInt()
        val bP1 = U32(p128.u8((r11 + 0x14u) and 0x7Fu))
        val r8 = (m50 xor 0x7894u) and m16
        val r10d = ((r8 xor 0x4B7FB7E7u) + 2u * (r8 and 0xB7E7u)) and m32
        val r15d = (r10d + 0x19u) and m32
        var dl = bP1 xor s442(U32(p128.u8((r15d and 0x7Fu))))
        dl = (((((2u * dl) and 0x7Au) xor 0xEDu) + (dl xor 9u) + 0x3Eu) xor 0x3Du) and 0xFFu
        di = (di xor ((dl - ((2u * dl) and 0x74u) + 0x3E3Au) and m32)) and m32
        var mB0 = di

        val bU1 = uIn16.u8((di and 0xFu) xor 8u)
        val tB6 = sb64(uIn16.u8((r9 + 5u) and 0xFu))
        var edx = (((bU1 xor 0x17F6u) + 2u * (bU1 and 0xF6u)) + (tB6 xor 0x509Bu) - 2u * ((tB6 xor 0x1Bu) and 0x5Fu)) and m32
        edx = (edx + 0xFFFF976Au - ((2u * edx + 0xFFFF2ED4u) and 0xFFFFE192u) + 0x70C9u) and m32
        val r9d = ((r9 + 0xFFFFDA05u) xor edx) and m32
        edx = r9d xor 0x70C9u
        val edi = (edx - 2u * ((r9d and 2u) xor (edx and 0x5E7Fu)) + 0x5E7Du) and m32
        val m40 = edi

        val t770v = s770(((((r15d and 0xFFu) - ((2u * r10d + 0x32u) and 0x192u) + 0x5B7F38C9u) xor 0x5B7F38C9u) and 0xFFu))
        val dSq = (it * it).toUInt() and m32
        edx = ((dSq xor 0x6FFFu) + r11 + 2u * (dSq and 0xFFFFEFFFu) + (t770v xor 0xFFFFFD24u) + 2u * ((t770v xor 0x4Au) and 0x6Eu)) and m32
        val r15S = (edx - ((2u * edx + 0xFFFF8D50u) and 0xFFFFF218u) + 0xFFFFBFB4u) and m32

        val ax = (((((r12 + 0x87u) and 0xFFu) - ((2u * r12 + 0x10Eu) and 0x1B8u) + 0x3CDCu) xor 0x3CDCu) and m16)
        val t44 = s442(ax and 0xFFu)
        var eax = ((t44 xor 0xFFFFA23Bu) + r8 - ((2u * (t44 xor 9u)) and 0xFFFFFF9Au)) and m32
        val r8N = (eax + 0x5DCEu - ((2u * eax + 0xBB9Cu) and 0xFFFFC598u) + 0x62CCu) and m32

        val r8U = (r8N xor 0x62CCu) and m16
        val r12R = (r8U xor 0xFDFF4FEFu) and m32
        val aR = r8U and 0x4FEFu
        val row = ((r12R + 2u * aR + 0x200B011u) and m32) % 20u

        val ediU = (edi xor 0x5E7Du) and m16
        val edxC = (ediU xor 0x53FDFD5Du) and m32
        val ediCm = ediU and 0xFD5Du
        val col = ((edxC + 2u * ediCm + 0xAC0202A3u) and m32) % 19u

        val cTmp = (edxC + 2u * ediCm) and m32
        var cx = s770(((((cTmp + 0xA3u) and 0xFFu) - ((2u * cTmp + 0x146u) and 0x1F0u) + 0x16243AF8u) xor 0x16243AF8u) and 0xFFu) xor 0x4Au
        mB0 = (mB0 xor ((cx - ((2u * cx) and 0xFFFFFFF6u) + 0x48FBu) and m32)) and m32

        cx = (r15S and 0xFFu) xor 0xDAu
        cx = ((cx - ((2u * cx) and 0x170u) + 0x51B8u) xor 0xFFFFB168u) and m32
        cx = ((cx - ((2u * cx) and 0x7332u) + 0xFFFFB999u) xor 0x599Fu) and m16
        val ax1 = s116(cx and 0xFFu) xor 0x16u
        val r12K = (ax1 - 2u * (ax1 and 0x6Cu) + 0x146Cu) and m32

        val cR = (r12R + 2u * aR) and m32
        val cx2 = s98f(((((cR + 0x11u) and 0xFFu) - ((2u * cR + 0x22u) and 0x30u) + 0x51B04F18u) xor 0x51B04F18u) and 0xFFu) xor 0x64u
        val edi2 = ((cx2 - 2u * (cx2 and 0x4Du) + 0x264Du) xor r15S) and m32

        cx = (mB0 and 0xFFu) xor 0xE5u
        cx = ((cx - ((2u * cx) and 0xFFFFFFEAu) + 0xFFFFBDF5u) xor 0x3CF7u) and m32
        cx = ((cx - ((2u * cx) and 0xC3Au) + 0xFFFFEE1Du) xor 0x6F59u) and m16
        cx = s442(cx and 0xFFu) xor 9u
        val edxM50 = (cx - 2u * (cx and 0x4Fu) + 0xE4Fu) and m32

        val m88 = mat[row.toInt()][col.toInt()]

        cx = (edi2 and 0xFFu) xor 0x6Au
        cx = ((cx - ((2u * cx) and 0xFFFFFFFAu) + 0xFFFFB9FDu) xor 0x6BFDu) and m32
        cx = ((cx - ((2u * cx) and 0x2056u) + 0xFFFFB02Bu) xor 0x6200u) and m16
        val tCC = scc8(cx and 0xFFu)
        eax = ((tCC xor 0x42E2u) - r12 - ((2u * (tCC xor 2u)) and 0x16u) + (edi2 xor 0x5F41u) + 0xFFFFF885u) and m32
        val edi3 = ((eax xor 0x5BFFu) + 2u * (eax and 0xFFFFDBFFu)) and m32
        val r11New = (edi3 + 0xFFFFEFEDu) and m32

        val tB62 = sb64(ax and 0xFFu)
        val eax2 = (((edxM50 xor r8N) xor 0x6C83u) + (tB62 xor 0x5BC8u) + 2u * ((tB62 xor 0x33u) and 0xFFFFFFF3u)) and m32
        val m50New = ((eax2 + 0xFFFFA40Du) and m16) xor 0x7894u
        val edxK = (m50New xor mB0) and m32
        val diNew = (edxK xor 0xC6E1u) and m32

        val m50U = (m50New xor 0x7894u) and m16
        val r11W = r11New and m16
        val r12Val = ((((r12K xor m40) xor 0x4A11u) - edi3 + 0x7A32u)) and m32
        val add = if (r11W < 0x4BECu) 0x10000u else 0u
        val eaxMod = ((m50U xor 0x5FBFDFFFu) + r11W + add + 2u * (m50U and 0xDFFFu) + 0xA03FD415u) and m32
        val r9New = ((r12Val xor 0xFFFFE7FFu) + 2u * (r12Val and 0xFFFFE7FFu) + 0x3DFCu) and m32

        if (eaxMod % 22u == 0u) {
            var al = (((r12Val xor 0xFFFFE7FFu) + 2u * (r12Val and 0xFFFFE7FFu))) and 0xFFu
            al = (al - ((2u * al + 2u) and 0xD2u) + 0x6Au) and 0xFFu
            val kIdx = ((edxK and 0xFu) xor 3u).toInt()
            k16[kIdx] = B(U32(k16[kIdx]) xor (al xor 0x69u))
        }

        di = diNew and m16
        r9 = r9New and m16
        r11 = r11New and m16
        m50 = m50New and m16

        if (row < 19u) {
            var curR = row.toInt()
            var curC = col.toInt()
            val m60 = m88 xor 0x495B1272u
            var axT = (m88 and 0x1Fu) xor 0xFu
            axT = ((axT - ((2u * axT) and 0xFFFFFFF4u) + 0x339AF5Au) xor 0x139ED5Bu) and m32
            val r13Flag = (axT - ((2u * axT) and 0x8436u) + 0x61DCDE1Bu) and m32
            while (curR < 19) {
                val oldC = curC
                var newC = 0
                if (curC == 0) {
                    var axC = (m60 + 1u) and m32
                    axC = ((axC xor 0x4D9B37FFu) + 2u * (axC and 0xCD9B37FFu) + 0x367F19C6u) and m32
                    val diU = (di xor 0x5362u) and m16
                    val bp = U32(p128.u8(((((diU xor 0x47u) + 2u * (diU and 7u)) + 0x39u) and 0x7Fu)))
                    axC = ((bp xor 0x7BE5AE3Bu) + axC + 2u * (bp and 0x3Bu)) and m32
                    if (((axC * 0xAAAAAAABu) and m32) < 0x55555556u) newC = 1
                } else if (curC == 18) {
                    val m50Ub = (m50 xor 0x7894u) and m16
                    val alC = ((m88 + 1u) - U32(p128Raw.u8(((((m50Ub xor 0x5Fu) + 2u * (m50Ub and 0x1Fu)) + 0x21u) and 0x7Fu)))) and 1u
                    newC = if (alC == 0u) 17 else 18
                } else {
                    if (m60 % 12u == 0u) {
                        val cl = ((((2u * m88) and 0x4Eu) xor 0x44u) + ((m88 and 0xFFu) xor 0xD5u) + 0x57u) and 0xFFu
                        val m50Ub = (m50 xor 0x7894u) and m16
                        val kIdx = ((((m50Ub xor 0xEu) + 2u * (m50Ub and 6u)) + 2u) and 0xFu).toInt()
                        k16[kIdx] = B(U32(k16[kIdx]) + cl)
                    }
                    val bu = uIn16.u8((r11 + 4u) and 0xFu)
                    var axC = ((bu xor 0xEFEFFBFBu) + ((m60 + 0x10100405u) and m32) + 2u * (bu and 0xFFFFFFFBu)) and m32
                    axC = ((axC xor 0x5B3FF7BEu) + 2u * (axC and 0xDB3FF7BEu) + 0xA4C00842u) and m32
                    newC = curC + (axC % 3u).toInt() - 1
                }
                val vCur = mat[curR][oldC]
                val vNxt = mat[curR + 1][newC]
                val r8New = (r11 + (vCur xor 0x6C9Du) + (((2u * vCur) and 0xFFFFFDDEu) xor 0x24C4u) + 0x58BAu) and m32
                val r11T = ((m50 xor 0x7894u) + (vNxt xor 0xFFFFCF4Fu) + (((2u * vNxt) and 0xFFFFBA7Au) xor 0x2060u)) and m32
                val r10T = (r11T + 0xFFFFA77Fu - ((2u * r11T + 0xFFFF4EFEu) and 0xFFFFF128u)) and m32
                val m50Next = (r10T + 0x7894u) and m32
                val diT = ((di xor 0x5362u) + (vCur xor 0x616Du) + (((2u * vCur) and 0xFFFFE63Eu) xor 0x2424u)) and m32
                val diNext = ((diT + 0xFFFFE656u) and m16) xor 0x5362u
                val r9Next = (r9 + (vNxt xor 0xF19u) + (((2u * vNxt) and 0x3AD6u) xor 0x20C4u) + 0xFFFFAE33u) and m32

                if (r13Flag == 0x63DC9C07u) {
                    val kIdx = (((r10T + 0xFFFF9114u) and 0xFu) xor 4u).toInt()
                    val dlK = ((((2u * diNext) and 6u) xor 0xFBu) + ((diNext and 0xFFu) xor 0x1Eu)) and 0xFFu
                    k16[kIdx] = B(U32(k16[kIdx]) + dlK + 0x85u)
                }

                mat[curR][oldC] = vNxt
                di = diNext and m16
                r9 = r9Next and m16
                r11 = r8New and m16
                m50 = m50Next and m16
                curR++
                curC = newC
            }
            mat[19][curC] = m88
        } else {
            mat[19][col.toInt()] = m88
        }
    }

    // S6: 32 random cell swaps
    for (iter in 0 until 32) {
        val diU = (di xor 0x5362u) and m16
        var ax = uIn16.u8(((((diU xor 9u) + 2u * (diU and 1u)) + 7u) and 0xFu))
        ax = (((ax - 2u * (ax and 0x6Cu) + 0x4A6Cu) xor 0xFFFFF081u) + 1u) and m32
        r9 = (r9 + (ax xor 0x5BE9u) + 2u * (ax and 0xFFFFDBE9u) + 0xFFFFA417u) and m16
        val r8Flag = if (r9 < 0x25FBu) 0x10000u else 0u
        val p1 = U32(p128.u8((r9 + 0x639A6F85u) and 0x7Fu))
        val r15 = ((diU - p1) and m16) xor 0x5362u
        val u2 = uIn16.u8((r11 + 4u) and 0xFu)
        ax = ((u2 xor 0x6CBEu) + 2u * (u2 and 0xBEu)) and m32
        ax = (ax - ((2u * ax + 0x21F4u) and 0xFFFF8D18u) + 0x5786u) and m32
        m50 = (m50 xor ax) and m16

        val si50 = (m50 xor 0x3E18u) and m16
        val bx50 = (si50 xor 0x7EAEFFF7u) and m32
        val si50m = si50 and 0xFFFFFFF7u
        val p2 = U32(p128.u8((bx50 + 2u * si50m + 9u) and 0x7Fu))
        ax = (p2 - 2u * (p2 and 0x4Bu) + 0x1F4Bu) and m32
        val r11T = ((r11 + 0xFFFFB414u) xor ax) and m32
        val r12T = (r11T xor 0xFFFFF4B4u) and m32
        val r11M = (((2u * r11T) and 0xFFFFD7FEu) xor 0x1696u) and m32
        val r1 = (((r11M + r12T + 0x1401u) and m16) % 20u).toInt()
        val esiC1 = (bx50 + 2u * si50m + 0x81510009u) and m32
        val c1 = (esiC1 % 19u).toInt()
        val r2 = (((r15 xor 0x5362u) and m16) % 20u).toInt()
        val c2 = (((r9 + r8Flag + 0xFFFFDA05u) and m32) % 19u).toInt()
        val v1 = mat[r1][c1]
        mat[r1][c1] = mat[r2][c2]
        mat[r2][c2] = v1
        m50 = (m50 xor 0x468Cu) and m16
        if (esiC1 % 12u == 0u) {
            val kIdx = ((v1 and 0xFu) xor 2u).toInt()
            val sil = ((((2u * r15) and 0xB4u) xor 0x84u) + ((r15 and 0xFFu) xor 0x38u)) and 0xFFu
            k16[kIdx] = B(U32(k16[kIdx]) + sil + 0x1Eu)
        }
        di = r15
        r11 = (r11M + r12T + 0x5FEDu) and m16
    }

    // S7: 48 rounds of matrix extraction into k16
    var rsiS7 = 0x38CA8BB5u
    var m68 = 0x461DE85Du
    var m38 = 0x39A47953u
    for (it in 0 until 48) {
        val r80 = it.toUInt() + 0xDEB97DEEu
        val r120 = it.toUInt() + 0x4CB15CA4u
        var rdi90 = 0u
        var r1268 = 0u
        var tFinal = 0u
        if (((r120 - m50) and 1u) == 0u) {
            val t1 = s980(uIn16.u8((m38 + r120 + 9u) and 0xFu))
            rdi90 = ((t1 xor 0xBFFFEFDFu) + 2u * ((t1 xor 0x20u) and 0xFFFFFFBDu) + 0x6EFFF668u) and m32
            val t2 = s40a(uIn16.u8((m38 + r120 + m68 + 0xCu) and 0xFu))
            val axT2 = ((t2 xor 0x39EEF91Du) + 2u * ((t2 xor 0x42u) and 0x5Fu)) and m32
            m38 = (axT2 + 0xFFB57FF4u) and m32
            val t3 = s770(U32(p128.u8((rsiS7 + r120 + m38 + 0x55u) and 0x7Fu)))
            val siT3 = ((t3 xor 0xC63FFF15u) + 2u * ((t3 xor 0x4Au) and 0x5Fu)) and m32
            r1268 = (siT3 + 0x7FDDE8FEu) and m32
            tFinal = s116(U32(p128.u8((axT2 + r120 + 0xFFB57FF4u + rdi90 + 2u * siT3 + 0x26u) and 0x7Fu)))
        } else {
            val t1 = s98f(uIn16.u8((rsiS7 + r120 + 7u) and 0xFu))
            val r8T1 = ((t1 xor 0xAEFFEFD9u) + 2u * ((t1 xor 0x24u) and 0xFFFFFFBDu)) and m32
            rdi90 = (r8T1 + 0x7FFFF668u) and m32
            val t2 = s442(uIn16.u8((m38 + r120 + 3u * m68 + 2u) and 0xFu))
            m38 = ((t2 xor 0xBFEEFBF2u) + 2u * ((t2 xor 9u) and 0xFFFFFFFBu) + 0x79B57D58u) and m32
            val t3 = sb64(U32(p128.u8((rsiS7 + r120 + rdi90 + 5u) and 0x7Fu)))
            r1268 = ((t3 xor 0xD6DDECE4u) + 2u * ((t3 xor 0x1Bu) and 0xFFFFFFDFu) + 0x6F3FFB7Eu) and m32
            tFinal = scc8(U32(p128.u8((r120 + r8T1 + 0x7FFFF668u + m38 + r1268 + 7u) and 0x7Fu)))
        }

        val mA0 = ((tFinal xor 0x3CCEFBA1u) + 2u * ((tFinal xor 0x16u) and 0xFFFFFFB7u)) and m32
        rsiS7 = (mA0 + 0xFBFB8FFEu) and m32

        val tB1 = s980(uIn16.u8((rdi90 + 0xBu) and 0xFu))
        val tmpR11 = (r11 + (tB1 xor 0xFFFF9D9Cu) + 2u * ((tB1 xor 0x62u) and 0xFFFFFFFEu)) and m32
        val m80 = (tmpR11 + 0x7F7Eu) and m32
        r11 = (tmpR11 + 0x6202u) and m16

        m68 = r1268
        val rawP = U32(p128Raw.u8((r1268 + 0x23u) and 0x7Fu))
        val dl = ((0xA7u * rawP + 0x12u) and 0xFFu) xor 4u
        val cl = (((((0xB2u * rawP + 0x1Au) and 0x3Cu) xor 0xCBu) + dl + 0x1Fu) xor 0x1Eu) and 0xFFu
        val tB2 = s40a(cl)
        val edi50 = ((m50 xor 0x7894u) + (tB2 xor 0xFFFFD06Au) - ((2u * (tB2 xor 0x42u)) and 0xFFFFFFAEu)) and m32
        m50 = ((edi50 + 0x2FD8u) and m16) xor 0x7894u

        val bx = s770(uIn16.u8((m38 + 0xDu) and 0xFu)) xor 0x4Au
        val r13Di = (di xor ((bx - 2u * (bx and 0x74u) + 0x6F74u) and m32)) and m32

        val bP4 = U32(p128.u8((mA0 + 0x49u) and 0x7Fu))
        val tB4 = s116(((((bP4 xor 0x4Du) - ((2u * bP4) and 0x24u) + 0x12u) xor 0x12u) and 0xFFu))
        val tmpR9 = (r9 + (tB4 xor 0xFFFFCCE1u) + 2u * ((tB4 xor 0x16u) and 0xFFFFFFF7u)) and m32
        val r15S = (tmpR9 + 0x7F7Du) and m32
        val m40 = (tmpR9 + 0x3309u) and m32
        r9 = m40 and m16

        val kIdx = ((r80 + 2u) and 0xFu).toInt()
        val m5 = it % 5
        if (m5 == 0) {
            val r13X = (r13Di xor 0x3C16u) and m32
            val ax = (r13X - m80 + 0x6968u) and m32
            val dx = ((ax xor 0xFFFFF6B6u) + r13X + 2u * (ax and 0xFFFFF6B6u)) and m32
            val r13N = ((dx + 0x94Au) and m16) xor 0x5362u

            val v0 = mat[(((r80 + 0x21468213u) and m32) % 20u).toInt()][(((m38 - 0x39A47953u) and m32) % 19u).toInt()]
            val v1 = mat[(((r80 + 0x214682E7u) and m32) % 20u).toInt()][(((m68 - 0x461DE85Du) and m32) % 19u).toInt()]
            val v2 = mat[(((0x2CDu * r120 + 0x333F88ADu) and m32) % 20u).toInt()][(((mA0 + 0xC3310449u) and m32) % 19u).toInt()]
            val v3 = mat[(((7u * r120 + 0xE726778Du) and m32) % 20u).toInt()][(((rdi90 + 0xD10019DBu) and m32) % 19u).toInt()]

            val bx2 = (r13N xor 0x5362u) and m16
            val ediK = ((bx2 xor 0xFEu) + r11 + 2u * (bx2 and 0x7Eu) +
                ((v0 and 0xFFu) xor 0xDFF8BF88u) + (((2u * v0) and 0x1F4u) xor 0xE4u) +
                (((v1 shr 8) and 0xFFu) xor 0x1BFBBDADu) + (((v1 shr 7) and 0x17Eu) xor 0x24u) +
                ((v2 shr 16) xor 0xDBCDBEAAu) + (((v2 shr 15) and 0xE2u) xor 0xA2u) +
                ((v3 shr 24) xor 0xFEu) + (((v3 shr 23) and 0x6Eu) xor 2u)) and m32
            val dil = (ediK + 0xB5u) and 0xFFu
            k16[kIdx] = B(U32(k16[kIdx]) + dil)

            di = r13N and m16
            val cx50 = m50 xor 0x7894u
            m50 = (cx50 - ((2u * cx50 + 0xFFFFCB64u) and 0xFFFFF128u) + 0xFFFFDE46u) and m16
        } else if (m5 == 1) {
            val v0 = mat[it % 20][(((rdi90 + 0xD10019DBu) and m32) % 19u).toInt()]
            val v1 = mat[(((3u * r120 + 0x19EBEA15u) and m32) % 20u).toInt()][(((m68 - 0x461DE85Du) and m32) % 19u).toInt()]
            val r10V = ((v0 xor 0x495B1272u) + ((v1 shr 8) xor 0x1B5AC29u) + (((v1 shr 7) and 0x1F9EE76u) xor 0x90A624u) + 0xFE0308C5u) and m32
            val v2 = mat[(((r80 + 0x21468217u) and m32) % 20u).toInt()][(((m38 + 0xC65B86ADu) and m32) % 19u).toInt()]
            val v3 = mat[(((0x97u * r120 + 0xC3625B4Bu) and m32) % 20u).toInt()][(((mA0 + 0xC3310449u) and m32) % 19u).toInt()]
            val ax = (r11 + ((v2 shr 16) xor 0xCFu) + ((v3 shr 24) xor 0xA3u) +
                (((v2 shr 15) and 0x5528u) xor 0x20u) + (((v3 shr 23) and 0xD4u) xor 0x90u) +
                (r10V xor 0xFEu) + 2u * (r10V and 0x7Eu)) and m32
            val al = (ax + 0x98u) and 0xFFu
            k16[kIdx] = B(U32(k16[kIdx]) + al)
            r9 = (m40 + m80 + 0xFFFF9698u) and m16
            val cxDi = r13Di xor 0xFFFFC4CBu
            di = ((cxDi + 1u) and m16) xor 0x5362u
        } else if (m5 == 2) {
            val r950 = m50 xor 0x7894u
            val ax50 = (r950 + r15S) and m32
            val rRow = it % 20
            val v0 = mat[rRow][(((rdi90 + 0xD10019DBu) and m32) % 19u).toInt()]
            val v1 = mat[rRow][(((m38 - 0x39A47953u) and m32) % 19u).toInt()]
            val axV = ((v0 xor 0x495B1272u) + ((v1 shr 8) xor 0xE7F5E6F3u) + (((v1 shr 7) and 0x1797BC2u) xor 0x103200u) + 0x1843421Fu) and m32
            val v2 = mat[(((17u * r120 + 0xE838D9C8u) and m32) % 20u).toInt()][(((mA0 + 0xC3310449u) and m32) % 19u).toInt()]
            val v3 = mat[(((r80 + 0x21468275u) and m32) % 20u).toInt()][(((m68 - 0x461DE85Du) and m32) % 19u).toInt()]
            m50 = ((ax50 + 0xFFFF8D91u) and m16) xor 0x7894u
            val si50b = (m50 xor 0x7894u) and m16
            val axK = ((si50b xor 0xB5u) + 2u * (si50b and 0x35u) +
                ((v2 shr 16) xor 0xE3u) + ((v3 shr 24) xor 0xB7u) +
                (((v2 shr 15) and 0x1CF70u) xor 0x30u) + (((v3 shr 23) and 0xFCu) xor 0x90u) +
                (axV xor 0xB7u) + 2u * (axV and 0x37u)) and m32
            val al = (axK + 0xDEu) and 0xFFu
            k16[kIdx] = B(U32(k16[kIdx]) + al)
            di = (r13Di xor it.toUInt() xor 0x493Au xor 0x264Eu) and m16
            r11 = (m80 + 0xFFFFE285u) and m16
        } else {
            val v0 = mat[it % 20][(((m68 - 0x461DE85Du) and m32) % 19u).toInt()]
            val cxR = (2u * r80 + 0x428D0424u) and m32
            val bxR = ((((cxR xor 0x7FC5FBFEu) + 2u * (cxR and 0xFFC5FBFEu) + 0x803A0409u) and m32) % 20u).toInt()
            val v1 = mat[bxR][(((rdi90 + 0xD10019DBu) and m32) % 19u).toInt()]
            val r8V = ((v0 xor 0x495B1272u) + ((v1 shr 8) xor 0x4FA4A566u) + (((v1 shr 7) and 0x1DBFCE8u) xor 0x92B420u) + 0xB012018Cu) and m32
            val v2 = mat[(((7u * r120 + 0xE7267812u) and m32) % 20u).toInt()][(((mA0 + 0xC3310449u) and m32) % 19u).toInt()]
            val v3 = mat[(((0x39u * r120 + 0xEC82603Bu) and m32) % 20u).toInt()][(((m38 - 0x39A47953u) and m32) % 19u).toInt()]
            val cxD = ((m80 - 0x6968u) xor 0xFFFF97FAu) and m32
            val siD = (((2u * m80 + 0xFFFF2D30u) and 0xFFFF9FDEu) xor 0xFFFF900Au) and m32
            val axD = (((siD + cxD + 0xFFFFB011u) xor r13Di) xor 0x3C16u) and m16
            val axK = ((axD xor 0xFDu) + 2u * (axD and 0x7Du) +
                ((v2 shr 16) xor 0x84u) + ((v3 shr 24) xor 0xA7u) +
                (((v2 shr 15) and 0x1DFBEu) xor 0xB6u) + (((v3 shr 23) and 0xDCu) xor 0x90u) +
                (r8V xor 0xEBu) + 2u * (r8V and 0x6Bu)) and m32
            val al = (axK + 0x4Bu) and 0xFFu
            k16[kIdx] = B(U32(k16[kIdx]) + al)
            r11 = (siD + cxD + 0xFFFFFBFDu) and m16
            di = (r13Di xor 0x6F74u) and m16
            r9 = (r15S + 0x669Fu) and m16
        }
    }

    // S8: apply final 16-byte XOR tail
    val out = ByteArray(16)
    for (i in 0 until 16) out[i] = B(U32(k16[i]) xor U32(SeedExpandTables.seedS8Tail[i]))
    return out
}

internal fun seedPreCombine(s: ByteArray): ByteArray {
    val s0 = U32(s[0]); val s1 = U32(s[1]); val s2 = U32(s[2]); val s3 = U32(s[3])
    val s4 = U32(s[4]); val s5 = U32(s[5]); val s6 = U32(s[6]); val s7 = U32(s[7])
    val s8 = U32(s[8]); val s9 = U32(s[9]); val s10 = U32(s[10]); val s11 = U32(s[11])
    val s12 = U32(s[12]); val s13 = U32(s[13]); val s14 = U32(s[14]); val s15 = U32(s[15])
    val cl = ((s0 - 0x73u) xor ((0xA7u * s14 + 0x12u) and 0xFFu)) and 0xFFu
    val r14Base = (0x59u * ((s6 - s2) and 0xFFu)) and 0xFFu
    val m168 = (0x59u * ((s4 - s10) and 0xFFu) + 0xEBu) and 0xFFu
    val r9 = (0xA7u * s9 + 0x12u) and 0xFFu
    val m230 = (((0xA7u * s15 + 0x12u) and 0xFFu) and r9) xor 0x07u
    val sil = (((0xA7u * s1 + 0x12u) and 0xFFu) xor (r14Base xor 0x15u)) and 0xFFu
    val m140 = (cl + 0x5Bu) and 0xFFu
    val m4e0 = ((s0 + m140 + 0x32u) and 0xFFu) xor 0x50u
    val cl2 = (((0xA7u * s7 + 0x12u) and 0xFFu) xor m4e0) and 0xFFu
    val m160 = cl2 xor 0x2Fu
    val m200 = sil xor 0x7Bu
    val m1a0 = ((0xA7u * s6 + (m200 xor 0x6Eu) + 0x12u) and 0xFFu) xor 0x5Bu
    val m188 = (0xA7u * ((s5 + s3) and 0xFFu)) and 0xFFu
    val m1e8 = (((m188 + 0x24u) and 0xFFu) or ((0xA7u * s13 + 0x12u) and 0xFFu)) xor 0x50u
    val mB8 = (0xA7u * ((s12 + s7) and 0xFFu) + 0xBFu) and 0xFFu
    val m238 = ((0xA7u * s11 + mB8 + 0x2Fu) and 0xFFu) xor 0xECu
    val m1b0 = ((r14Base + 0x5Du) and 0xFFu) xor 0x2Fu
    val m170 = (0xA7u * s8 - mB8 + 0xADu) and 0xFFu
    val m1c8 = (m170 * r9 + 0xFBu) and 0xFFu
    return byteArrayOf(
        B(m168), B(m140), B(m4e0), B(m160), B(m200),
        B(m188), B(mB8), B(m170), B(m1c8), B(m230),
        B(m1a0), B(m1e8), B(m238), B(m1b0),
    )
}

internal fun seedAESECBDecrypt(key: ByteArray, block: ByteArray): ByteArray {
    if (block.size % 16 != 0) throw ClassicException("classic: ECB block length must be multiple of 16")
    return aesEcbDecryptNoPad(key, block)
}

internal fun expandSeedHalf2(key16: ByteArray, in16: ByteArray, uIn16: ByteArray, state384: ByteArray): ByteArray {
    val ct = ByteArray(16)
    for (i in 0 until 16) {
        ct[i] = B(U32(SeedExpandTables.seedTBase[3 - (i and 3)][key16[i].toInt() and 0xFF]) xor U32(SeedExpandTables.seedCTMask[i]))
    }
    val masterKey = seedAESECBDecrypt(SeedExpandTables.seedKWrap, ct)
    val dec384 = seedAESECBDecrypt(masterKey, state384)
    var s = ByteArray(16)
    s[0] = B(0xA7u * U32(in16[0]) + 0x85u)
    in16.copyInto(s, 1, 1, 16)
    val out = ByteArray(384)
    for (blk in 0 until 24) {
        val cm = seedPreCombine(s)
        val m168 = U32(cm[0]); val m140 = U32(cm[1]); val m4e0 = U32(cm[2]); val m160 = U32(cm[3]); val m200 = U32(cm[4])
        val m188 = U32(cm[5]); val mB8 = U32(cm[6]); val m170 = U32(cm[7]); val m1c8 = U32(cm[8])
        val m230 = U32(cm[9]); val m1a0 = U32(cm[10]); val m1e8 = U32(cm[11]); val m238 = U32(cm[12]); val m1b0 = U32(cm[13])
        val off = 16 * blk
        val iv: ByteArray = if (blk == 0) uIn16 else state384.copyOfRange(off - 16, off)
        val d = ByteArray(16)
        for (i in 0 until 16) {
            val idx = (dec384[off + i].toInt() and 0xFF) xor (iv[i].toInt() and 0xFF) xor 0x12
            d[i] = SeedExpandTables.seedDTab[i][idx]
        }
        val m90 = (U32(d[2]) + m140 + 0x77u) and 0xFFu
        val m80 = (U32(d[6]) xor m1b0) and 0xFFu
        val mA0 = U32(d[15])
        val mA8 = (U32(d[4]) + m170) and 0xFFu
        val mC8 = U32(d[3])
        val m100 = (U32(d[7]) xor m160) and 0xFFu
        val m70 = U32(d[11])
        val m138 = (U32(d[10]) xor m1a0) and 0xFFu
        val m88 = (U32(d[14]) - m168 + 0x2Au) and 0xFFu
        val m150 = (U32(d[5]) xor m1e8) and 0xFFu
        val r14 = (U32(d[1]) - m1c8 + 0xFBu) and 0xFFu
        val r8 = (U32(d[13]) - m188 + 0x53u) and 0xFFu
        val r15 = (U32(d[12]) xor m4e0) and 0xFFu
        val m48 = U32(s[10])
        val o0 = (0x59u * m48 + U32(d[0]) + 0xEEu) and 0xFFu
        val mB8p = (mB8 + 0x65u) and 0xFFu
        val o8 = ((U32(d[8]) xor mB8p) xor 0x49u) and 0xFFu
        val dl9 = U32(d[9])

        out[off] = B(o0)
        out[off + 1] = B(r14)
        out[off + 2] = B(m90 + 0x2Eu)
        out[off + 3] = B((mC8 xor 0x34u) + 0x0Du)
        out[off + 4] = B(mA8)
        out[off + 5] = B(m150 xor 0xF0u)
        out[off + 6] = B(m80 xor 0xA2u)
        out[off + 7] = B(m100 xor 0xFAu)
        out[off + 8] = B(o8)
        out[off + 9] = B(dl9 xor m200 xor 0xF6u)
        out[off + 10] = B(m138 xor 0x96u)
        out[off + 11] = B(m70 xor m238 xor 0xBEu)
        out[off + 12] = B(r15 xor 0x13u)
        out[off + 13] = B(r8 - 0x77u)
        out[off + 14] = B(m88 - 0x3Fu)
        out[off + 15] = B(mA0 xor m230 xor 0xD6u)

        s = byteArrayOf(
            B((r15 xor 0xECu) + (m4e0 xor 0x50u) + 0x74u),
            B(23u * (dl9 xor 0x8Cu) + 0x62u),
            B(23u * (((m1b0 xor 0x2Fu) + (m80 xor 0xA2u)) and 0xFFu) + 0x62u),
            B(23u * (mC8 xor 0xCBu) + 0x79u),
            B(23u * (((0xA7u * m48 + 0x12u) and 0xFFu) xor o0) + 0x62u),
            B(23u * ((m188 - r8) and 0xFFu) + 0x4Fu),
            B(23u * (((m1a0 xor 0x5Bu) + (m138 xor 0x96u)) and 0xFFu) + 0x62u),
            B(23u * (((m160 xor 0x7Fu) + (m100 xor 0xFAu)) and 0xFFu) + 0x62u),
            B(23u * (mA8 and m170) + 0x62u),
            B(23u * (r14 or ((m1c8 + 5u) and 0xFFu)) + 0x62u),
            B(23u * ((m168 - m88) and 0xFFu) + 0xEEu),
            B(23u * (m70 xor 0xD2u) + 0x62u),
            B(23u * ((o8 + mB8p) and 0xFFu) + 0x62u),
            B(23u * (((m1e8 xor 0x50u) + (m150 xor 0x0Fu)) and 0xFFu) + 0x79u),
            B(23u * ((m90 + m140) and 0xFFu) + 0x57u),
            B(23u * (mA0 xor 0xD1u) + 0x62u),
        )
    }
    return out
}

/** DeriveSeed derives the 384-byte Classic media VM seed from account fields and metadata. */
fun deriveSeed(x16: ByteArray, context384: ByteArray, key60: ByteArray, meta10Raw: ULong, meta18Raw: ULong): ByteArray {
    if (x16.size != 16) throw ClassicException("classic: x16 must be 16 bytes")
    if (context384.size != 384) throw ClassicException("classic: context must be 384 bytes")
    if (key60.size != 60) throw ClassicException("classic: descriptor key must be 60 bytes")
    val uIn16 = ByteArray(16)
    for (i in 0 until 16) uIn16[i] = B(0xA7u * U32(x16[i]) + 0x12u)
    val key16 = deriveSeedKey16(uIn16, key60, meta10Raw, meta18Raw)
    return expandSeedHalf2(key16, x16, uIn16, context384)
}
