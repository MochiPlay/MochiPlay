package dev.mochiplay.applemusic.widevine

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmRsaPrivateKey
import dev.mochiplay.applemusic.internal.crypto.AmRsaPublicKey
import dev.mochiplay.applemusic.internal.crypto.amMgf1
import dev.mochiplay.applemusic.internal.crypto.amParseRsaPrivateKey
import dev.mochiplay.applemusic.internal.crypto.amParseRsaPublicKey
import dev.mochiplay.applemusic.internal.crypto.amRsaOaepDecrypt
import dev.mochiplay.applemusic.internal.crypto.amRsaOaepEncrypt
import dev.mochiplay.applemusic.internal.crypto.amRsaPrivateOp
import dev.mochiplay.applemusic.internal.crypto.amRsaPublicOp
import dev.mochiplay.applemusic.internal.platform.amBigIntBitLength
import dev.mochiplay.applemusic.internal.platform.amBigIntPositive
import dev.mochiplay.applemusic.internal.platform.amBigIntToFixed

/** Parses a PKCS#1 RSAPrivateKey or PKCS#8 PrivateKeyInfo carrying an RSA key. */
internal fun widevineParseRsaPrivateKey(der: ByteArray): AmRsaPrivateKey =
    amParseRsaPrivateKey(der)

/** Parses a PKCS#1 RSAPublicKey or X.509 SubjectPublicKeyInfo carrying an RSA key. */
internal fun widevineParseRsaPublicKey(der: ByteArray): AmRsaPublicKey =
    amParseRsaPublicKey(der)

internal fun widevineRsaPublicKeysEqual(a: AmRsaPublicKey, b: AmRsaPublicKey): Boolean =
    a.modulus == b.modulus && a.publicExponent == b.publicExponent

private fun sha1(data: ByteArray): ByteArray = AmCrypto.sha1(data)

/**
 * RSASSA-PSS signing with SHA-1, MGF1-SHA1 and a 20-byte salt (RFC 8017 §9.1.1),
 * implemented directly over modular exponentiation.
 */
internal fun widevinePssSignSha1(key: AmRsaPrivateKey, message: ByteArray, salt: ByteArray? = null): ByteArray {
    val modBits = key.bitLength
    val emBits = modBits - 1
    val emLen = (emBits + 7) / 8
    val hLen = 20
    val saltLen = 20
    if (emLen < hLen + saltLen + 2) throw IllegalArgumentException("widevine: RSA key too small for PSS")
    val saltBytes = salt ?: AmCrypto.secureRandomBytes(saltLen)
    require(saltBytes.size == saltLen) { "widevine: PSS salt must be 20 bytes" }
    val mHash = sha1(message)
    val mPrime = ByteArray(8 + hLen + saltLen)
    mHash.copyInto(mPrime, 8)
    saltBytes.copyInto(mPrime, 8 + hLen)
    val h = sha1(mPrime)
    val dbLen = emLen - hLen - 1
    val db = ByteArray(dbLen)
    db[dbLen - saltLen - 1] = 0x01
    saltBytes.copyInto(db, dbLen - saltLen)
    val dbMask = amMgf1(h, dbLen, ::sha1, hLen)
    val maskedDb = ByteArray(dbLen) { i -> (db[i].toInt() xor dbMask[i].toInt()).toByte() }
    val unusedBits = 8 * emLen - emBits
    if (unusedBits > 0) maskedDb[0] = (maskedDb[0].toInt() and (0xFF ushr unusedBits)).toByte()
    val em = ByteArray(emLen)
    maskedDb.copyInto(em, 0)
    h.copyInto(em, dbLen)
    em[emLen - 1] = 0xBC.toByte()
    val m = amRsaPrivateOp(key, amBigIntPositive(em))
    return amBigIntToFixed(m, (modBits + 7) / 8)
}

/** Verifies an RSASSA-PSS signature (SHA-1 / MGF1-SHA1 / 20-byte salt). */
internal fun widevinePssVerifySha1(key: AmRsaPublicKey, message: ByteArray, signature: ByteArray, saltLen: Int = 20): Boolean {
    val modBits = key.bitLength
    val emBits = modBits - 1
    val emLen = (emBits + 7) / 8
    val k = (modBits + 7) / 8
    val hLen = 20
    if (signature.size != k || emLen < hLen + saltLen + 2) return false
    val s = amBigIntPositive(signature)
    if (s >= key.modulus) return false
    val m = amRsaPublicOp(key, s)
    if (amBigIntBitLength(m) > 8 * emLen) return false
    val em = amBigIntToFixed(m, emLen)
    if ((em[emLen - 1].toInt() and 0xFF) != 0xBC) return false
    val dbLen = emLen - hLen - 1
    val maskedDb = em.copyOfRange(0, dbLen)
    val h = em.copyOfRange(dbLen, dbLen + hLen)
    val unusedBits = 8 * emLen - emBits
    if (unusedBits > 0 && (((maskedDb[0].toInt() and 0xFF) ushr (8 - unusedBits)) != 0)) return false
    val dbMask = amMgf1(h, dbLen, ::sha1, hLen)
    val db = ByteArray(dbLen) { i -> (maskedDb[i].toInt() xor dbMask[i].toInt()).toByte() }
    if (unusedBits > 0) db[0] = (db[0].toInt() and (0xFF ushr unusedBits)).toByte()
    val psLen = dbLen - saltLen - 1
    for (i in 0 until psLen) if (db[i].toInt() != 0) return false
    if ((db[psLen].toInt() and 0xFF) != 0x01) return false
    val salt = db.copyOfRange(dbLen - saltLen, dbLen)
    val mHash = sha1(message)
    val mPrime = ByteArray(8 + hLen + saltLen)
    mHash.copyInto(mPrime, 8)
    salt.copyInto(mPrime, 8 + hLen)
    return AmCrypto.constantTimeEquals(sha1(mPrime), h)
}

/** RSAES-OAEP encryption with SHA-1, MGF1-SHA1 and an empty label. */
internal fun widevineOaepEncryptSha1(key: AmRsaPublicKey, message: ByteArray, seed: ByteArray? = null): ByteArray =
    amRsaOaepEncrypt(key, message, ::sha1, 20, label = ByteArray(0), seedIn = seed)

/** RSAES-OAEP decryption with SHA-1, MGF1-SHA1 and an empty label. */
internal fun widevineOaepDecryptSha1(key: AmRsaPrivateKey, ciphertext: ByteArray): ByteArray =
    amRsaOaepDecrypt(key, ciphertext, ::sha1, 20)

/** AES-128-CBC decrypt with fully validated PKCS#7 padding (Go `widevine.aesCBCDecrypt`). */
internal fun widevineAesCbcDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
    require(key.size == 16 || key.size == 24 || key.size == 32) { "widevine: AES-CBC: invalid key length" }
    if (iv.size != 16 || data.isEmpty() || data.size % 16 != 0) {
        throw IllegalArgumentException("widevine: AES-CBC: bad IV or data length")
    }
    val out = AmCrypto.aesCbcDecrypt(key, iv, data, pkcs7Padding = false)
    val pad = out[out.size - 1].toInt() and 0xFF
    if (pad == 0 || pad > 16 || pad > out.size) throw IllegalArgumentException("widevine: AES-CBC: invalid PKCS#7 padding")
    for (i in out.size - pad until out.size) {
        if ((out[i].toInt() and 0xFF) != pad) throw IllegalArgumentException("widevine: AES-CBC: invalid PKCS#7 padding")
    }
    return out.copyOfRange(0, out.size - pad)
}
