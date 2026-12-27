package dev.mochiplay.applemusic.classic

import dev.mochiplay.applemusic.internal.crypto.AmCrypto

/** Thrown for all Classic parsing/derivation/decryption failures. */
open class ClassicException(message: String) : Exception(message)

internal fun U32(v: Byte): UInt = (v.toInt() and 0xFF).toUInt()
internal fun U32(v: Int): UInt = v.toUInt()
internal fun U32(v: UInt): UInt = v
internal fun U32(v: Long): UInt = v.toUInt()
internal fun U32(v: ULong): UInt = v.toUInt()
internal fun B(v: UInt): Byte = (v and 0xFFu).toByte()
internal fun B(v: Int): Byte = (v and 0xFF).toByte()

internal fun ByteArray.u8(i: Int): UInt = (this[i].toInt() and 0xFF).toUInt()
internal fun ByteArray.u8(i: UInt): UInt = (this[(i and 0xFFu).toInt()].toInt() and 0xFF).toUInt()
internal fun ByteArray.be32(off: Int): UInt =
    ((this[off].toInt() and 0xFF).toUInt() shl 24) or
        ((this[off + 1].toInt() and 0xFF).toUInt() shl 16) or
        ((this[off + 2].toInt() and 0xFF).toUInt() shl 8) or
        ((this[off + 3].toInt() and 0xFF).toUInt())

internal fun ByteArray.be64(off: Int): ULong =
    (be32(off).toULong() shl 32) or be32(off + 4).toULong()

internal fun ByteArray.le32(off: Int): Int =
    (this[off].toInt() and 0xFF) or ((this[off + 1].toInt() and 0xFF) shl 8) or
        ((this[off + 2].toInt() and 0xFF) shl 16) or ((this[off + 3].toInt() and 0xFF) shl 24)

internal fun ByteArray.putBe32(off: Int, v: UInt) {
    this[off] = B(v shr 24)
    this[off + 1] = B(v shr 16)
    this[off + 2] = B(v shr 8)
    this[off + 3] = B(v)
}

internal fun ByteArray.putBe32(off: Int, v: Int) = putBe32(off, v.toUInt())

internal fun ByteArray.putBe64(off: Int, v: ULong) {
    putBe32(off, (v shr 32).toUInt())
    putBe32(off + 4, v.toUInt())
}

internal fun ByteArray.putLe32(off: Int, v: Int) {
    this[off] = B(v)
    this[off + 1] = B(v ushr 8)
    this[off + 2] = B(v ushr 16)
    this[off + 3] = B(v ushr 24)
}

internal fun md5(data: ByteArray): ByteArray = AmCrypto.md5(data)
internal fun sha256(data: ByteArray): ByteArray = AmCrypto.sha256(data)
internal fun sha1(data: ByteArray): ByteArray = AmCrypto.sha1(data)
internal fun hmacSha1(key: ByteArray, data: ByteArray): ByteArray = AmCrypto.hmacSha1(key, data)

internal fun aesEcbDecryptNoPad(key: ByteArray, data: ByteArray): ByteArray {
    if (data.size % 16 != 0) throw ClassicException("classic: ECB block length must be multiple of 16")
    return AmCrypto.aesEcbDecrypt(key, data)
}

internal fun aesEcbEncryptNoPad(key: ByteArray, data: ByteArray): ByteArray {
    if (data.size % 16 != 0) throw ClassicException("classic: ECB block must be multiple of 16")
    return AmCrypto.aesEcbEncrypt(key, data)
}

internal fun aesCbcEncryptNoPad(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
    if (iv.size != 16 || data.size % 16 != 0) throw ClassicException("classic: invalid CBC parameters")
    return AmCrypto.aesCbcEncrypt(key, iv, data, pkcs7Padding = false)
}

internal fun aesCbcDecryptNoPad(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
    if (iv.size != 16 || data.size % 16 != 0) throw ClassicException("classic: invalid CBC parameters")
    return AmCrypto.aesCbcDecrypt(key, iv, data, pkcs7Padding = false)
}

/** Decrypts one or more AES-CBC blocks in place (NoPadding). */
internal fun aesCbcDecryptInPlace(key: ByteArray, iv: ByteArray, data: ByteArray, off: Int, len: Int) {
    if (len <= 0) return
    val input = data.copyOfRange(off, off + len)
    val out = AmCrypto.aesCbcDecrypt(key, iv, input, pkcs7Padding = false)
    out.copyInto(data, off)
}

internal fun aesEcbEncryptBlocks(key: ByteArray, data: ByteArray): ByteArray = aesEcbEncryptNoPad(key, data)
