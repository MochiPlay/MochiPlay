package dev.mochiplay.applemusic.classic

import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amAsciiBytes
import dev.mochiplay.applemusic.internal.platform.amHex
import dev.mochiplay.applemusic.internal.platform.amHexUpper
import dev.mochiplay.applemusic.internal.platform.amLatin1String
import dev.mochiplay.applemusic.internal.platform.amSynchronized

import dev.mochiplay.applemusic.internal.platform.AmBigInt
import dev.mochiplay.applemusic.internal.platform.amBigIntFromHex
import dev.mochiplay.applemusic.internal.platform.amBigIntFromString
import dev.mochiplay.applemusic.internal.platform.amBigIntModPow
import dev.mochiplay.applemusic.internal.platform.amBigIntOf
import dev.mochiplay.applemusic.internal.platform.amBigIntPositive
import dev.mochiplay.applemusic.internal.platform.amBigIntToFixed
import dev.mochiplay.applemusic.internal.platform.amBigIntToUnsignedBytes
import dev.mochiplay.applemusic.internal.platform.amBigIntLow64

private val sidsHdrXor = 0xA06D8D50D48250F2uL
private val sidsHdrMul = 0xB07141D9DCE065A1uL
private val sidsHdrAdd = 0x1EAEDF5EEEF9BFD7uL + 0x7359D66DEF3DF332uL

/** AccountFields holds record2 (x16, C384) Classic account fields. */
class AccountFields(val x16: ByteArray, val c384: ByteArray)

internal fun sidsRol8(x: UInt, n0: UInt): UInt {
    val n = (n0 and 7u).toInt()
    return ((x shl n) or (x shr ((8 - n) and 7))) and 0xFFu
}

internal fun sidsRor8(x: UInt, n0: UInt): UInt {
    val n = (n0 and 7u).toInt()
    return ((x shr n) or (x shl ((8 - n) and 7))) and 0xFFu
}

internal fun sidsRol8Z(x: UInt, r0: UInt): UInt {
    val r = r0 and 7u
    if (r == 0u) return 0u
    return sidsRol8(x, r)
}

internal fun sidsRor8Z(x: UInt, r0: UInt): UInt {
    val r = r0 and 7u
    if (r == 0u) return 0u
    return sidsRor8(x, r)
}

internal fun sidsPosMod(v: Int, m: Int): Int {
    var r = v % m
    if (r < 0) r += m
    return r
}

fun sidsDecodeBytes(data: ByteArray): ByteArray {
    val out = ByteArray(data.size)
    for (i in data.indices) out[i] = B(167u * U32(data[i]) + 18u)
    return out
}

fun sidsEncodeBytes(data: ByteArray): ByteArray {
    val out = ByteArray(data.size)
    for (i in data.indices) out[i] = B(23u * U32(data[i]) + 98u)
    return out
}

fun sidsMixRing328(seed: ByteArray): ByteArray {
    val p = seed.size
    val ring = ByteArray(328)
    for (i in 0 until 328) ring[i] = seed[i % p]
    for (i in 0 until 1312) {
        val j = i % 328
        val a = U32(ring[j]) xor sidsRol8(U32(ring[sidsPosMod(j - 13, 328)]), 3u)
        ring[j] = B(a + sidsRor8(U32(ring[sidsPosMod(j - 57, 328)]), 3u) - sidsRor8(U32(ring[sidsPosMod(j - 155, 328)]), 1u))
    }
    return ring
}

fun sidsAESECBEncrypt(key: ByteArray, block: ByteArray): ByteArray = aesEcbEncryptNoPad(key, block)
fun sidsAESCBCEncrypt(key: ByteArray, iv: ByteArray, plain: ByteArray): ByteArray = aesCbcEncryptNoPad(key, iv, plain)
fun sidsAESCBCDecrypt(key: ByteArray, iv: ByteArray, ct: ByteArray): ByteArray = aesCbcDecryptNoPad(key, iv, ct)

fun sidsComputeH1(salt: ByteArray, src18: ByteArray): ByteArray {
    val n = salt.size + 1
    val md5In = SidsTables.sidsS2MBase.copyOf()
    for (i in 0 until 18) md5In[i] = B(U32(md5In[i]) xor U32(src18[i]))
    md5In[18] = B(U32(md5In[18]) xor n.toUInt())
    for (i in salt.indices) md5In[19 + i] = B(U32(md5In[19 + i]) xor U32(salt[i]))
    val period = 27 + salt.size
    val ring = ByteArray(319)
    for (i in 0 until 319) ring[i] = md5In[i % period]
    for (i in 0 until 1276) {
        val j = i % 319
        val a = ring[j]
        val b = ring[((i.toUInt() - 13u) % 319u).toInt()]
        val c = ring[((i.toUInt() - 57u) % 319u).toInt()]
        val d = ring[((i.toUInt() - 155u) % 319u).toInt()]
        ring[j] = B((U32(a) xor sidsRol8(U32(b), 3u)) + sidsRor8(U32(c), 3u) - sidsRor8(U32(d), 1u))
    }
    val rsi = SidsTables.sidsS2RSIInit.copyOf()
    val r9 = SidsTables.sidsS2R9Init.copyOf()
    val dst = sidsS2MBA(ring, rsi, r9)
    for (i in 0 until 64) dst[i and 15] = B(U32(dst[i and 15]) xor U32(rsi[i]))
    for (i in 0 until 64) dst[i and 15] = B(U32(dst[i and 15]) xor U32(r9[i]))
    for (i in 0 until 319) dst[i and 15] = B(U32(dst[i and 15]) xor U32(ring[i]))
    for (i in 0 until 256) {
        val j = i and 15
        val a = dst[j]
        val b = dst[((i.toUInt() - 7u) and 15u).toInt()]
        val c = dst[((i.toUInt() - 37u) and 15u).toInt()]
        val d = dst[((i.toUInt() - 177u) and 15u).toInt()]
        dst[j] = B(U32(a) xor sidsRol8(U32(b), 1u) xor sidsRor8(U32(c), 2u) xor sidsRor8(U32(d), 3u))
    }
    dst.copyInto(md5In, 0, 0, 16)
    return md5(md5In)
}

fun sidsDeriveHMACKeyFromH1(h1: ByteArray): ByteArray {
    val mid = ByteArray(h1.size)
    for (i in h1.indices) mid[i] = B(U32(h1[i]) xor U32(SidsTables.sidsPrePostXor[i]))
    val buf = ByteArray(SidsTables.sidsPrefix.size + mid.size + SidsTables.sidsSuffix.size)
    var at = 0
    SidsTables.sidsPrefix.copyInto(buf, at); at += SidsTables.sidsPrefix.size
    mid.copyInto(buf, at); at += mid.size
    SidsTables.sidsSuffix.copyInto(buf, at)
    return md5(buf)
}

fun sidsDeviceSource(androidId: String): ByteArray {
    val data = androidId.let { amAsciiBytes(it) }
    if (data.size != 16 && data.size != 40) {
        throw ClassicException("classic: android_id must contain 16 or 40 hexadecimal ASCII characters")
    }
    for (c in data) {
        val v = c.toInt() and 0xFF
        if (!((v in '0'.code..'9'.code) || (v in 'a'.code..'f'.code) || (v in 'A'.code..'F'.code))) {
            throw ClassicException("classic: android_id must contain 16 or 40 hexadecimal ASCII characters")
        }
    }
    var total = 0
    for (i in 0 until 355 + data.size) total += (data[i % data.size].toInt() and 0xFF)
    var rem = (5 - total) % 121
    if (rem < 0) rem += 121
    val l1 = 80 + rem

    val ring1 = sidsMixRing328(data)
    val rsi1 = SidsTables.sidsS1RSI1.copyOf()
    val r91 = SidsTables.sidsS1R91.copyOf()
    val dst1 = ByteArray(l1) { 0x35 }
    sidsS1MBA1(ring1, rsi1, r91, dst1)
    for (i in 0 until 64) dst1[i % l1] = B(U32(dst1[i % l1]) xor U32(rsi1[i]))
    for (i in 0 until 64) dst1[i % l1] = B(U32(dst1[i % l1]) xor U32(r91[i]))
    for (i in 0 until 328) dst1[i % l1] = B(U32(dst1[i % l1]) xor U32(ring1[i]))
    for (i in 0 until 256) {
        val j = i % l1
        dst1[j] = B(
            U32(dst1[j]) xor sidsRol8(U32(dst1[sidsPosMod(j - 7, l1)]), 1u) xor
                sidsRor8(U32(dst1[sidsPosMod(j - 37, l1)]), 2u) xor
                sidsRor8(U32(dst1[sidsPosMod(j - 177, l1)]), 3u)
        )
    }
    val ring2 = sidsMixRing328(dst1)
    val rsi2 = SidsTables.sidsS1RSI2Dec.copyOf()
    val r92 = SidsTables.sidsS1R92Dec.copyOf()
    val dst2 = ByteArray(20) { 0xC5.toByte() }
    sidsS1MBA2(ring2, rsi2, r92, dst2)
    for (i in 0 until 64) dst2[i % 20] = B(U32(dst2[i % 20]) xor U32(rsi2[i]) xor U32(r92[i]))
    for (i in 0 until 328) dst2[i % 20] = B(U32(dst2[i % 20]) xor U32(ring2[i]))
    for (i in 0 until 256) {
        val j = i % 20
        val u = i.toUInt() + 20u
        dst2[j] = B(
            U32(dst2[j]) xor sidsRol8(U32(dst2[((u - 7u) % 20u).toInt()]), 1u) xor
                sidsRor8(U32(dst2[((u - 37u) % 20u).toInt()]), 2u) xor
                sidsRor8(U32(dst2[((u - 177u) % 20u).toInt()]), 3u)
        )
    }
    return dst2.copyOfRange(0, 18)
}

fun sidsDecryptPlaintext(ciphertext: ByteArray, h1: ByteArray): ByteArray {
    val h1Pre = ByteArray(h1.size)
    for (i in h1.indices) h1Pre[i] = B(U32(h1[i]) xor U32(SidsTables.sidsPreCipherXor[i]))
    val kAES = sidsAESECBEncrypt(SidsTables.sidsS3KEnc1, h1Pre)
    return sidsAESCBCDecrypt(kAES, SidsTables.sidsS3CBCIV, ciphertext)
}

fun sidsDeriveParserKeystream(src18: ByteArray, salt: ByteArray, stride: Int): ByteArray {
    val hdrSalt = byteArrayOf((salt.size + 1).toByte()) + salt
    val b4 = SidsTables.sidsKSInit4B0.copyOf()
    val be = SidsTables.sidsKSInitED0.copyOf()
    val sbox = SidsTables.sidsKSSbox
    for (i in 0 until 246) {
        val edxLoop = 0xEBB20E39u + 0x93ABu * i.toUInt()
        val choice = ((((U32(sbox[i]) xor 1u) * edxLoop) + 0xA0295871u) % 5u).toInt()
        val j = (9 * i + 15) and 0xF
        when (choice) {
            0 -> {
                val a = U32(src18[(8 + 5 * i) % 18])
                val b = U32(be[j])
                var poly = ((11u * a * a * a * b * b + a * a + 0x75u * b * b) * b + 0xE7u * a * a) * b + (a % (b or 1u))
                poly = poly and 0xFFFFFFFFu
                be[j] = B(U32(sbox[((129u * (poly % 0x31Du) + 0xC9u) and 0xFFu).toInt()]) xor 1u)
            }
            1 -> {
                val x = (U32(be[j]) shl 8) or U32(be[(j + 3) and 0xF])
                val y = (U32(src18[(j + 5) % 18]) shl 8) or U32(be[(j + 9) and 0xF])
                val esi = 0xF707u * sidsPowU32(y, 5u) * x
                val edi = 0xA14Bu * sidsPowU32(x, 5u) * y
                be[j] = B(((edi + esi + 0x7E0Du) % 0xF6EBu) and 0xFFu)
            }
            else -> {
                if (choice == 2) {
                    val rawC = (0u - 3u * (U32(sbox[be[j].toInt() and 0xFF]) xor 1u) + 0x1Du) and 0xFFu
                    val c = (rawC.toInt() xor (src18[(i + j + 11) % 18].toInt() and 0xFF)).toByte()
                    be[j] = c
                    b4[j] = B(U32(c) + 1u)
                }
                if (choice == 2 || choice == 3) b4[j] = B(U32(b4[j]) + 1u)
                val u32 = (U32(be[j]) shl 24) or (U32(src18[(j + 17) % 18]) shl 16) or
                    (U32(be[(2 * j) and 0xF]) shl 8) or U32(be[(j * j + 1) and 0xF])
                val base = (u32 + 0x5B94D2DDu) * 0xED120Au
                val sb = hdrSalt[((base + 0xC79C4148u) % U32(hdrSalt[0])).toInt()]
                val z = base + U32(sb) + 0x479C4148u
                val u0 = z and 0xFFu
                val u1 = (z shr 8) and 0xFFu
                val u2 = (z shr 16) and 0xFFu
                be[j] = B(sidsPow8(u0, 3u) + sidsPow8(u1, 5u) + sidsPow8(u2, 7u) + u2)
            }
        }
    }
    val in48 = ByteArray(48)
    b4.copyInto(in48, 0, 0, 16)
    be.copyInto(in48, 16, 0, 16)
    SidsTables.sidsKSConst630.copyInto(in48, 32, 0, 16)
    val out48 = sidsAESCBCEncrypt(SidsTables.sidsKSKey, SidsTables.sidsKSIV, in48)
    val ksLen = 662 + 10 * stride * stride
    val ks = ByteArray(ksLen)
    out48.copyInto(ks, 0, 0, 48)
    for (i in 48 until ksLen) {
        ks[i] = B(U32(ks[i - 28]) xor ((U32(ks[i - 48]) + 1u) * i.toUInt() + 1u))
    }
    return ks
}

fun sidsDecodeAffineBytes(data: ByteArray): ByteArray {
    val out = ByteArray(data.size)
    for (i in data.indices) {
        out[i] = ((((data[i].toInt() and 0xFF) - i) * (SidsTables.sidsAffineInvEnc[i and 127].toInt() and 0xFF))).toByte()
    }
    return out
}

fun sidsInvMod32(a: UInt): UInt {
    var inv = 1u
    repeat(5) { inv *= 2u - a * inv }
    return inv
}

/** ValidateSIDSFraming validates the outer 0x000a0002 IC-Info.sids framing. */
fun validateSIDSFraming(sids: ByteArray) {
    if (sids.size < 42 || sids.size > 0x100000) throw ClassicException("classic: invalid sids length")
    if (!(sids[0] == 0.toByte() && sids[1] == 0x0a.toByte() && sids[2] == 0.toByte() && sids[3] == 0x02.toByte())) {
        throw ClassicException("classic: unsupported sids format; expected 0x000a0002")
    }
    val n = sids[4].toInt() and 0xFF
    if (n < 1 || n > 16) throw ClassicException("classic: sids header length must be between 1 and 16")
    val cipherLen = sids.size - 20 - (4 + n) - 1
    val pad = sids[sids.size - 21].toInt() and 0xFF
    if (cipherLen <= 0 || cipherLen % 16 != 0 || pad < 1 || pad > 16) {
        throw ClassicException("classic: invalid sids ciphertext framing")
    }
}

data class TlvPos(val tid: Int, val bs: Int, val be: Int)

fun sidsReadTLV(
    rawPt: ByteArray, ptBase: Int, ksLen: Int, stride: Int, ks: ByteArray,
    off: Int, limit: Int, addLen: UInt, invMulLen: UInt, xorLen: UInt, perm: IntArray,
): TlvPos {
    val pos = ptBase + off
    val tagLen = 4 + (ks[pos % ksLen].toInt() and 0xFF) % 5
    val pad2 = (ks[(0x137 * pos) % ksLen].toInt() and 0xFF) % 13
    val pad3 = (((ks[(0xD3 * pos) % ksLen].toInt() and 0xFF) xor 0x77)) % 13
    val hdrOff = off + tagLen + pad2
    val hdrSize = tagLen + pad2 + 8 + pad3
    if (hdrOff + 8 > limit) throw ClassicException("classic: authenticated sids record decoding failed")
    val hdrSrc = rawPt.copyOfRange(hdrOff, hdrOff + 8)
    val hdrUnshuf = ByteArray(8)
    for (i in 0 until 8) hdrUnshuf[i] = hdrSrc[perm[i]]
    val rawLen = hdrUnshuf.be32(4)
    val bodyLen = ((rawLen - addLen) * invMulLen) xor xorLen
    val total = hdrSize.toLong() + bodyLen.toLong()
    if (total == 0L || off + total > limit || stride == 0) {
        throw ClassicException("classic: authenticated sids record decoding failed")
    }
    val tagBytes = ks.copyOfRange(off, off + tagLen).let { rawPt.copyOfRange(off, off + tagLen) }
    val row = stride * (pos % (10 * stride))
    var res = -1
    for (cand in 0 until 17) {
        val toff = cand + row
        if (toff + tagLen <= ksLen) {
            var match = true
            for (j in 0 until tagLen) {
                if (ks[toff + j] != tagBytes[j]) { match = false; break }
            }
            if (match) { res = cand; break }
        }
    }
    return TlvPos(res, off + hdrSize, (off + total).toInt())
}

fun sidsDecodeRecords(sids: ByteArray, androidId: String): List<List<AccountFields>> {
    validateSIDSFraming(sids)
    val n = sids[4].toInt() and 0xFF
    val padByte = sids[sids.size - 21].toInt() and 0xFF
    val source = sidsDeviceSource(androidId)
    val salt = sids.copyOfRange(5, 4 + n)
    val h1 = sidsComputeH1(salt, source)
    val key = sidsDeriveHMACKeyFromH1(h1)
    val mac = hmacSha1(key, sids.copyOfRange(0, sids.size - 20))
    if (!mac.contentEquals(sids.copyOfRange(sids.size - 20, sids.size))) {
        throw ClassicException("classic: sids authentication failed: wrong Android ID or modified snapshot")
    }
    val rawPt = sidsDecryptPlaintext(sids.copyOfRange(4 + n, sids.size - 21), h1)
    val ptEnd = rawPt.size - padByte
    if (ptEnd < 12) throw ClassicException("classic: authenticated sids record decoding failed")
    val hdrX = rawPt.be64(0)
    val hdrH = (hdrX xor sidsHdrXor) * sidsHdrMul + sidsHdrAdd
    val version = ((((hdrH shr 48) and 0xFFuL).toInt()) shl 8) or ((hdrH shr 24) and 0xFFuL).toInt()
    if (version < 0x0201 || version > 0x0206) throw ClassicException("classic: authenticated sids record decoding failed")
    val vRaw = rawPt.be32(8)
    val shift = ((0u - (vRaw shr 27)) and 31u)
    val stride = (((vRaw shl shift.toInt()) and 0xFFFFFFFFu) shr shift.toInt()).toInt()
    if (48L * (8L + 10L * stride.toLong() * stride.toLong()) > 0x100000L) {
        throw ClassicException("classic: decoded allocation exceeds the supported format bound")
    }
    val ks = sidsDeriveParserKeystream(source, salt, stride)
    val ksLen = ks.size
    val divKs = ksLen - 5
    fun ksU32(offset: Int): UInt {
        val pos = offset % divKs
        return ks.be32(pos)
    }
    val invMulLen = sidsInvMod32(ksU32(0x14) or 1u)
    val addLen = ksU32(0x226)
    val xorLen = ksU32(0x1BBC)
    val invMulC384 = sidsInvMod32(ksU32(0x0C) or 1u)
    val addC384 = ksU32(0x14A)
    val xorC384 = ksU32(0x9FC)
    val invMulID = sidsInvMod32(ksU32(0x11E3) or 1u)
    val addIDBase = ksU32(0x2746)
    val xorID = ksU32(0x193D)

    val perm = IntArray(8) { it }
    for (k in 15 downTo 0) {
        val a = ks[(k + 17) % ksLen].toInt() and 7
        val b = ks[(2 * k + 15) % ksLen].toInt() and 7
        if (a != b) {
            val t = perm[a]; perm[a] = perm[b]; perm[b] = t
        }
    }
    val ptBase = 4 + n
    fun decodeRecID(bodyOff: Int): ULong {
        val posBody = ptBase + bodyOff
        val addID = addIDBase * (2u * posBody.toUInt() + 1u)
        val hiIn = rawPt.be32(bodyOff)
        val loIn = rawPt.be32(bodyOff + 4)
        val lo = ((loIn - addID) * invMulID) xor xorID
        val hi = ((hiIn - xorID) * invMulID) xor addID
        return (hi.toULong() shl 32) or lo.toULong()
    }
    val defaultX16 = sidsEncodeBytes(ByteArray(16))
    var off = 12 + (ks[0].toInt() and 0xFF) % 35
    val records = ArrayList<List<AccountFields>>()
    val seen = HashSet<ULong>()
    while (off < ptEnd) {
        val tlv = sidsReadTLV(rawPt, ptBase, ksLen, stride, ks, off, ptEnd, addLen, invMulLen, xorLen, perm)
        if (tlv.tid == 0) {
            var recID = 0uL
            var fields: MutableList<AccountFields> = ArrayList()
            var rOff = tlv.bs
            while (rOff < tlv.be) {
                val rt = sidsReadTLV(rawPt, ptBase, ksLen, stride, ks, rOff, tlv.be, addLen, invMulLen, xorLen, perm)
                if (rt.tid == 1) {
                    if (rt.be - rt.bs < 8) throw ClassicException("classic: authenticated sids record decoding failed")
                    recID = decodeRecID(rt.bs)
                } else if (rt.tid == 2) {
                    var x16 = defaultX16
                    var c384: ByteArray? = null
                    var dOff = rt.bs
                    while (dOff < rt.be) {
                        val dt = sidsReadTLV(rawPt, ptBase, ksLen, stride, ks, dOff, rt.be, addLen, invMulLen, xorLen, perm)
                        if (dt.tid == 12) {
                            if (dt.be - dt.bs < 4) throw ClassicException("classic: authenticated sids record decoding failed")
                            val rawClen = rawPt.be32(dt.bs)
                            val clen = ((rawClen - addC384) * invMulC384) xor xorC384
                            if (clen.toLong() + 4 > (dt.be - dt.bs).toLong()) {
                                throw ClassicException("classic: authenticated sids record decoding failed")
                            }
                            if (clen != 384u) throw ClassicException("classic: expect 384 context bytes")
                            c384 = sidsDecodeAffineBytes(rawPt.copyOfRange(dt.bs + 4, dt.bs + 4 + clen.toInt()))
                        } else if (dt.tid == 13) {
                            if (dt.be - dt.bs < 16) throw ClassicException("classic: authenticated sids record decoding failed")
                            x16 = sidsEncodeBytes(sidsDecodeAffineBytes(rawPt.copyOfRange(dt.bs, dt.bs + 16)))
                        }
                        dOff = dt.be
                    }
                    if (c384 == null) throw ClassicException("classic: authenticated sids record decoding failed")
                    fields.add(0, AccountFields(x16, c384))
                }
                rOff = rt.be
            }
            if (!seen.contains(recID)) {
                seen.add(recID)
                records.add(0, fields.toList())
            }
        }
        off = tlv.be
    }
    return records
}

/** DeriveAccountRecords returns per-record descriptor field lists from a sids-format snapshot. */
fun deriveAccountRecords(sids: ByteArray, androidId: String): List<List<AccountFields>> = sidsDecodeRecords(sids, androidId)

/** DeriveH3AccountFields returns record2 (x16, C384) from a decrypted h3 payload, or null for partial bags. */
fun deriveH3AccountFields(h3: ByteArray, androidId: String): AccountFields? {
    val records = sidsDecodeRecords(h3, androidId)
    val selected: List<AccountFields> = if (records.size < 2) {
        if (records.isNotEmpty()) records[0] else emptyList()
    } else {
        records[1]
    }
    if (selected.isEmpty()) return null
    if (selected.size != 1) throw ClassicException("classic: expected one field set in h3 record2, found ${selected.size}")
    val f = selected[0]
    return AccountFields(f.x16.copyOf(), f.c384.copyOf())
}

/** DeriveAccountFields returns the unique (x16, C384) derived from an IC-Info.sids snapshot and Android ID. */
fun deriveAccountFields(sids: ByteArray, androidId: String): Pair<ByteArray, ByteArray> {
    val records = sidsDecodeRecords(sids, androidId)
    val uniq = ArrayList<AccountFields>()
    for (rec in records) for (f in rec) {
        var dup = false
        for (u in uniq) {
            if (u.x16.contentEquals(f.x16) && u.c384.contentEquals(f.c384)) { dup = true; break }
        }
        if (!dup) uniq.add(f)
    }
    if (uniq.size != 1) throw ClassicException("classic: expected one account field set, found ${uniq.size}")
    return uniq[0].x16.copyOf() to uniq[0].c384.copyOf()
}

/** DeriveX16 returns the account's encoded 16-byte x16 from a stable sids snapshot. */
fun deriveX16(sids: ByteArray, legacy: ByteArray?, androidId: String): ByteArray = deriveAccountFields(sids, androidId).first
