package dev.mochiplay.applemusic.fairplay

import dev.mochiplay.applemusic.internal.platform.amLatin1String

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

// Remote wrapper /key template parsing and x86_64 white-box AES key extraction,
// port of template.go (Temari v0.5.1 white-box block routine).

private val stSlots = intArrayOf(
    0x30, 0x40, 0x48, 0x50, 0x58, 0x5a, 0x60, 0x68, 0x70, 0x72, 0x78, 0x80, 0x88, 0x90, 0x96,
    0x98, 0xa0, 0xb0, 0xc0, 0xc8, 0xd0, 0xd8, 0xe0, 0xe8, 0xf0, 0xf8, 0x100, 0x104, 0x108,
    0x112, 0x118, 0x120, 0x130, 0x144, 0x150, 0x152, 0x158, 0x160, 0x168, 0x170, 0x178,
    0x180, 0x188, 0x190, 0x192, 0x198, 0x1a0, 0x1a8, 0x1b0, 0x1b8, 0x1c0, 0x200, 0x208,
    0x210, 0x216, 0x218, 0x220, 0x224, 0x228, 0x230, 0x232, 0x238, 0x240, 0x248, 0x250,
    0x256, 0x258, 0x260, 0x264, 0x268, 0x270, 0x280, 0x288, 0x290, 0x298, 0x2a0, 0x2a8,
    0x2b0, 0x2b8, 0x2c0, 0x2c8, 0x2d0, 0x2d8, 0x2e0, 0x2e8, 0x2f0, 0x2f8, 0x300, 0x304,
    0x308, 0x310, 0x318, 0x320, 0x328, 0x330, 0x336, 0x338, 0x340, 0x344, 0x348, 0x350,
    0x352, 0x358, 0x360, 0x368, 0x370, 0x376, 0x378, 0x380, 0x384, 0x388, 0x390, 0x392,
    0x398, 0x3b0, 0x3b8, 0x3c0, 0x3c8, 0x3d0, 0x3e0, 0x3e8, 0x3f8, 0x400, 0x408, 0x410,
    0x416, 0x418, 0x420, 0x424, 0x428, 0x430, 0x432, 0x440, 0x448, 0x450, 0x460, 0x468,
    0x470, 0x478, 0x480, 0x488, 0x490, 0x4d8, 0x4e0, 0x4e8, 0x4f0, 0x4f8, 0x500, 0x508,
    0x510, 0x512, 0x518, 0x520, 0x528, 0x530, 0x536, 0x538, 0x540, 0x548, 0x550, 0x552,
    0x558, 0x560, 0x568, 0x570, 0x576, 0x578, 0x580, 0x584, 0x588, 0x590, 0x592, 0x598,
    0x5a0, 0x5a8, 0x5b0, 0x5b8, 0x5c0, 0x5c8, 0x5d8, 0x5e8, 0x5f0, 0x5f8, 0x600, 0x608,
    0x610, 0x616, 0x618, 0x620, 0x624, 0x628, 0x638, 0x640, 0x648, 0x656, 0x658, 0x660,
    0x664, 0x668, 0x670, 0x672, 0x678, 0x680, 0x688, 0x690, 0x696, 0x698, 0x6a8, 0x6b0,
    0x6b8, 0x6c0, 0x6c8, 0x6d8, 0x6e0, 0x6e8, 0x6f0, 0x6f8, 0x700, 0x708, 0x720, 0x728,
    0x736, 0x740, 0x752, 0x760, 0x768, 0x770, 0x778, 0x780, 0x792, 0x816, 0x824, 0x872,
    0x912, 0x944, 0x952, 0x960, 0x992, 0x1040, 0x1088, 0x1328, 0x1360, 0x1368, 0x1384,
    0x1408, 0x1416, 0x1424, 0x1432, 0x1440, 0x1448, 0x1456, 0x1480, 0x1512, 0x1528,
    0x1536, 0x1552, 0x1560, 0x1568, 0x1576, 0x1632, 0x1704, 0x1720, 0x1760,
)

private class X86Template {
    val ctx = CtxTable()
    var stInit: IntArray = IntArray(stSize)
    var r1: Round1Regs = Round1Regs()
}

private val verifyInput: ByteArray = hexDecode(
    "00000000000000000000000000000000" +
        "101112131415161718191a1b1c1d1e1f" +
        "2031425364758697a8b9cadbeced0e1f",
)

/** Parses one remote wrapper /key response data object into a [Key]. */
fun ParseTemplate(body: ByteArray): Key {
    tryParseCanonicalCompactAESCBC(body)?.let { return it }
    val obj: JsonObject = try {
        Json.parseToJsonElement(body.decodeToString()) as? JsonObject
            ?: fail("fairplay: parse key template: not a JSON object")
    } catch (e: IllegalArgumentException) {
        throw e
    } catch (e: Exception) {
        throw IllegalArgumentException("fairplay: parse key template: ${e.message}", e)
    }
    val arch = jsonFieldString(obj, "arch")
    val rawKey = jsonFieldString(obj, "key")
    val rawIv = jsonFieldString(obj, "iv")
    val aesKey = jsonFieldString(obj, "aesKey")
    val aesIv = jsonFieldString(obj, "aesIv")
    val ctxB64 = jsonFieldString(obj, "ctx")
    val stateB64 = jsonFieldString(obj, "state")

    if (arch == "aes128cbc") {
        if (rawKey == null || rawIv == null) fail("fairplay: aes128cbc template requires key and iv fields")
        return parseCompactAESCBC(rawKey, rawIv)
    }

    if (aesKey != null && aesIv != null) {
        try {
            return parseCompactAESCBC(aesKey, aesIv)
        } catch (e: Exception) {
            if (ctxB64 == null) throw e
        }
    }

    if (ctxB64 == null) fail("fairplay: key template has no ctx field")
    if (stateB64 == null) fail("fairplay: key template has no state field")

    val ctxBytes = try {
        decodeTemplateBase64(ctxB64)
    } catch (e: Exception) {
        throw IllegalArgumentException("fairplay: decode key template ctx: ${e.message}", e)
    }
    if (ctxBytes.size < ctxSize) fail("fairplay: key template ctx is ${ctxBytes.size} bytes, want at least $ctxSize")
    val stBytes = try {
        decodeTemplateBase64(stateB64)
    } catch (e: Exception) {
        throw IllegalArgumentException("fairplay: decode key template state: ${e.message}", e)
    }
    if (stBytes.size < stateSize) {
        fail("fairplay: key template state is ${stBytes.size} bytes, want at least $stateSize")
    }

    val xt = X86Template()
    ctxBytes.copyInto(xt.ctx.b, 0, 0, ctxSize)
    for (i in xt.ctx.w.indices) {
        xt.ctx.w[i] = getU32LE(xt.ctx.b, i * 4)
    }
    for (off in stSlots) {
        if (off >= stSize) continue
        val pos = stateSize - off
        xt.stInit[off] = getU32LE(stBytes, pos)
    }
    val registers = listOf(
        "rcx" to jsonFieldString(obj, "rcx"),
        "rax" to jsonFieldString(obj, "rax"),
        "rdx" to jsonFieldString(obj, "rdx"),
        "r9" to jsonFieldString(obj, "r9"),
        "rbp" to jsonFieldString(obj, "rbp"),
    )
    for ((name, value) in registers) {
        if (value == null) continue
        val v = try {
            parseRegister(value)
        } catch (e: Exception) {
            throw IllegalArgumentException("fairplay: key template $name: ${e.message}", e)
        }
        when (name) {
            "rcx" -> xt.r1.rcx = v
            "rax" -> xt.r1.rax = v
            "rdx" -> xt.r1.rdx = v
            "r9" -> xt.r1.r9 = v
            "rbp" -> xt.r1.rbp = v
        }
    }
    return extractX86AESKey(xt.ctx, xt.stInit, xt.r1)
}

private fun parseCompactAESCBC(keyB64: String, ivB64: String): Key {
    val keyBytes = try {
        decodeTemplateBase64(keyB64)
    } catch (e: Exception) {
        throw IllegalArgumentException("fairplay: decode template aes key: ${e.message}", e)
    }
    if (keyBytes.size != KeySize) fail("fairplay: template aes key is ${keyBytes.size} bytes, want $KeySize")
    val ivBytes = try {
        decodeTemplateBase64(ivB64)
    } catch (e: Exception) {
        throw IllegalArgumentException("fairplay: decode template aes iv: ${e.message}", e)
    }
    if (ivBytes.size != IVSize) fail("fairplay: template aes iv is ${ivBytes.size} bytes, want $IVSize")
    return NewKey(keyBytes, ivBytes)
}

private fun asciiStartsWith(body: ByteArray, offset: Int, s: String): Boolean {
    if (offset < 0 || offset + s.length > body.size) return false
    for (i in s.indices) if (u8(body[offset + i]) != s[i].code) return false
    return true
}

private fun tryParseCanonicalCompactAESCBC(body: ByteArray): Key? {
    val prefix = "{\"arch\":\"aes128cbc\",\"key\":\""
    val mid = "\",\"iv\":\""
    val suffix = "\"}"
    val minLen = prefix.length + 22 + mid.length + 22 + suffix.length
    val maxLen = prefix.length + 24 + mid.length + 24 + suffix.length
    if (body.size < minLen || body.size > maxLen) return null
    if (!asciiStartsWith(body, 0, prefix)) return null
    if (!asciiStartsWith(body, body.size - suffix.length, suffix)) return null
    val rest = amLatin1String(body, prefix.length, body.size - suffix.length - prefix.length)
    var sep = -1
    var i = 22
    while (i <= 24 && i + mid.length <= rest.length) {
        if (rest.startsWith(mid, i)) {
            sep = i
            break
        }
        i++
    }
    if (sep < 0) return null
    val keyB64 = rest.substring(0, sep).trimEnd('=')
    val ivB64 = rest.substring(sep + mid.length).trimEnd('=')
    if (keyB64.length != 22 || ivB64.length != 22) return null
    val key = try {
        base64RawDecode(keyB64)
    } catch (_: Exception) {
        return null
    }
    if (key.size != KeySize) return null
    val iv = try {
        base64RawDecode(ivB64)
    } catch (_: Exception) {
        return null
    }
    if (iv.size != IVSize) return null
    return try {
        NewKey(key, iv)
    } catch (_: Exception) {
        null
    }
}

private fun isGF2Linear(tbl: IntArray): Boolean {
    if (tbl[0] != 0) return false
    for (i in 1 until 256) {
        val lb = i and (-i)
        if (tbl[i] != (tbl[i xor lb] xor tbl[lb])) return false
    }
    return true
}

private class LinearMaps(val L: IntArray, val Linv: IntArray, val ok: Boolean)

private fun buildLinearMaps(tIn: ByteArray, tOut: ByteArray): LinearMaps {
    val L = IntArray(256)
    val Linv = IntArray(256)
    if (tIn.size < 256 || tOut.size < 256) return LinearMaps(L, Linv, false)
    val cIn = u8(tIn[0])
    val cOut = u8(tOut[0])
    for (i in 0 until 256) {
        L[i] = u8(tIn[i]) xor cIn
        Linv[i] = u8(tOut[i]) xor cOut
    }
    if (!isGF2Linear(L)) return LinearMaps(L, Linv, false)
    for (i in 0 until 256) {
        if (Linv[L[i]] != i) return LinearMaps(L, Linv, false)
    }
    return LinearMaps(L, Linv, true)
}

private class TdCin(val cin: Int, val ok: Boolean)

private fun findTdCin(words: IntArray, base: Int, L: IntArray, Linv: IntArray): TdCin {
    if (words.size - base < 256) return TdCin(0, false)
    val target = IntArray(256)
    for (x in 0 until 256) target[x] = gfMul(aesInvSbox[x], 0x0e)
    fun check(cin: Int): Boolean {
        for (shift in intArrayOf(0, 8, 16, 24)) {
            val c0 = Linv[(words[base + (L[0] xor cin)] ushr shift) and 0xFF] xor target[0]
            var match = true
            for (x in 1 until 256) {
                if ((Linv[(words[base + (L[x] xor cin)] ushr shift) and 0xFF] xor target[x]) != c0) {
                    match = false
                    break
                }
            }
            if (match) return true
        }
        return false
    }
    if (check(0xe5)) return TdCin(0xe5, true)
    for (c in 0 until 256) {
        if (c == 0xe5) continue
        if (check(c)) return TdCin(c, true)
    }
    return TdCin(0, false)
}

private val x86IVSlots = intArrayOf(
    376, 400, 280, 992,
    352, 392, 224, 288,
    256, 208, 248, 264,
    240, 232, 1040, 192,
)

private fun extractX86AESKey(ctx: CtxTable, stInit: IntArray, r1: Round1Regs): Key {
    val maps = buildLinearMaps(ctx.b.copyOfRange(0x4180, 0x4280), ctx.b.copyOfRange(0x5300, 0x5400))
    if (!maps.ok) {
        throw FairPlayError(
            FairPlayErrorKind.AES_EXTRACT_FAILED,
            "${ErrAESExtractFailed.message}: x86 input/output tables are not a GF(2)-linear bijection",
        )
    }
    val L = maps.L
    val Linv = maps.Linv
    val td = findTdCin(ctx.w, 19136 ushr 2, L, Linv)
    if (!td.ok) {
        throw FairPlayError(
            FairPlayErrorKind.AES_EXTRACT_FAILED,
            "${ErrAESExtractFailed.message}: x86 Td input mask not found",
        )
    }
    val cin = td.cin

    val zeroCT = ByteArray(16)
    val st = stInit.copyOf()
    val regs = Round1Regs(
        rdi = 0x1EB2C6B4,
        rsi = 0x8,
        rdx = r1.rdx,
        rcx = r1.rcx,
        r9 = r1.r9,
        rax = r1.rax,
        rbp = r1.rbp,
    )
    val mid = round1_mid(ctx, st, zeroCT, regs)
    val r2 = round1_tail(ctx, st, mid.rax, mid.r13 and 0xFF, mid.r15 and 0xFF, mid.r8 and 0xFF, mid.r14 and 0xFF)

    val idx = IntArray(16)
    idx[0] = r2.rax and 0xFF
    idx[1] = ((r2.rdx ushr 16) xor 191) and 0xFF
    idx[2] = (r2.rsi xor 93) and 0xFF
    idx[3] = ((r2.r8 xor r2.r10) xor 77) and 0xFF
    idx[4] = ((r2.r9 ushr 24) xor 38) and 0xFF
    idx[5] = ((r2.r13 ushr 16) xor 197) and 0xFF
    idx[6] = (r2.r15 xor 225) and 0xFF
    idx[7] = 0
    idx[8] = ((st[536] ushr 24) xor 115) and 0xFF
    idx[9] = ((st[80] ushr 16) xor 209) and 0xFF
    idx[10] = (st[600] xor 37) and 0xFF
    idx[11] = ((st[144] xor st[72]) xor 77) and 0xFF
    idx[12] = ((r2.r11 ushr 24) xor 50) and 0xFF
    idx[13] = r2.r12 and 0xFF
    idx[14] = (st[616] xor 68) and 0xFF
    idx[15] = ((st[592] xor r2.r14) xor 77) and 0xFF
    val r8_2 = ctxb(ctx, 0x2ee0 + (stInit[1288] and 255))
    idx[7] = ((r8_2 xor st[96]) xor 77) and 0xFF

    val k10 = ByteArray(16)
    for (i in 0 until 16) k10[i] = Linv[idx[i] xor cin].toByte()
    val key = invertAES128KeySchedule(k10)

    val iv = ByteArray(16)
    for (i in 0 until 16) iv[i] = Linv[stInit[x86IVSlots[i]] and 0xFF].toByte()

    val aesKey = NewKey(key, iv)

    val want = verifyInput.copyOf()
    decryptSampleX86(ctx, stInit, r1, want)
    val got = verifyInput.copyOf()
    aesKey.decryptSample(got)
    if (!got.contentEquals(want)) {
        throw FairPlayError(
            FairPlayErrorKind.AES_VERIFY_FAILED,
            "${ErrAESVerifyFailed.message}: x86 3-block plaintext mismatch against white-box",
        )
    }
    return aesKey
}

private fun decryptSampleX86(ctx: CtxTable, stInit: IntArray, r1: Round1Regs, sample: ByteArray) {
    val n = sample.size / 16
    if (n == 0) return
    val st = stInit.copyOf()
    val regs = Round1Regs(rdx = r1.rdx, rcx = r1.rcx, r9 = r1.r9, rax = r1.rax, rbp = r1.rbp)
    for (bi in 0 until n) {
        regs.rdi = 0x1EB2C6B4 xor (bi shl 4)
        regs.rsi = 0x8 + (bi shl 4)
        decryptBlockX86(ctx, st, regs, sample, bi)
    }
}

private fun decryptBlockX86(ctx: CtxTable, st: IntArray, regs: Round1Regs, ct: ByteArray, bi: Int) {
    val mid = round1_mid(ctx, st, ct, regs)
    val r2 = round1_tail(ctx, st, mid.rax, mid.r13 and 0xFF, mid.r15 and 0xFF, mid.r8 and 0xFF, mid.r14 and 0xFF)
    val r2v = round2_sub6400(
        ctx, st, r2.rdi, r2.rsi, r2.rdx, r2.rcx, r2.r8, r2.r9, r2.rax, r2.rbx,
        r2.r10, r2.r11, r2.r13, r2.r14, r2.r15, 0,
    )

    val cp12 = r2v.cp12
    val r8p = cp12[2] xor st[0x5B8] xor cp12[1]
    val v6 = t4(ctx, 0x46a0, st[0x390] xor 0x2B) xor
        st[0x5F0] xor
        t4(ctx, 0x4ac0, ((r8p ushr 24) and 0xFF) xor 0x29) xor
        t4(ctx, 0x2ff0, ((st[0x298] ushr 16) and 0xFF) xor 0xD6)
    val v9 = t4(ctx, 0x4ac0, cp12[0]) xor
        st[0x540] xor
        t4(ctx, 0x2ff0, ((r2v.v171 ushr 16) and 0xFF) xor 0x69)
    val v11 = t4(ctx, 0x3950, (st[0x298] and 0xFF) xor 0x57) xor
        st[0x538] xor
        t4(ctx, 0x46a0, ((r8p ushr 8) and 0xFF) xor 0x2F)

    val r3v = round3_sub8000(
        ctx, st, st[0x270], r2v.v189, r8p and 0xFF, (r8p ushr 16) and 0xFFFF, st[0x280],
        v6, (r8p ushr 16) and 0xFF, v9, r2v.v187 and 0xFF, v11, r2v.v189,
    )

    val blk = ByteArray(16)
    reconstructBlock(r3v.pt, blk)
    blk.copyInto(ct, bi * 16, 0, 16)

    st[0x108] = st[0x180]
    st[0x220] = st[0x220] + 0x10
}

private fun u32Less(a: Int, b: Int): Boolean = (a.toLong() and 0xFFFFFFFFL) < (b.toLong() and 0xFFFFFFFFL)

private fun reconstructBlock(pt: Array<TupleUint32Uint8>, blk: ByteArray) {
    var base = pt[0].f0
    for (i in pt.indices) {
        if (u32Less(pt[i].f0, base)) base = pt[i].f0
    }
    for (i in pt.indices) {
        val idx = (pt[i].f0 - base).toLong() and 0xFFFFFFFFL
        if (idx < 16L) blk[idx.toInt()] = (pt[i].f1 and 0xFF).toByte()
    }
}

private fun parseRegister(s0: String): Int {
    val s = s0.trim().removePrefix("0x")
    if (s.isEmpty()) fail("strconv.ParseUint: parsing \"\": invalid syntax")
    var v = 0
    for (c in s) {
        val d = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> fail("strconv.ParseUint: parsing \"$s0\": invalid syntax")
        }
        v = (v shl 4) or d
    }
    return v
}

private fun decodeTemplateBase64(s: String): ByteArray = base64RawDecode(s)
