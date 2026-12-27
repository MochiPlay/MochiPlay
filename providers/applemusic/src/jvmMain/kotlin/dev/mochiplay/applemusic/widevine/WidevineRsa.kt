package dev.mochiplay.applemusic.widevine

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPrivateCrtKeySpec
import java.security.spec.RSAPublicKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * Minimal DER reader used only for PKCS#1 RSA key and public-key structures.
 * `java.security`'s KeyFactory only understands PKCS#8 / X.509 SubjectPublicKeyInfo,
 * so PKCS#1 inputs must be parsed into key specs explicitly (as the Go reference does).
 */
private class DerReader(private val data: ByteArray) {
    private var pos = 0

    fun atEnd(): Boolean = pos == data.size

    fun readSequence(): DerReader = DerReader(readTlv(0x30))

    fun readInteger(): BigInteger {
        val body = readTlv(0x02)
        if (body.isEmpty()) throw IllegalArgumentException("widevine: empty DER integer")
        if ((body[0].toInt() and 0x80) != 0) throw IllegalArgumentException("widevine: negative DER integer")
        return BigInteger(1, body)
    }

    private fun readTlv(expectedTag: Int): ByteArray {
        if (pos >= data.size) throw IllegalArgumentException("widevine: truncated DER")
        val tag = data[pos++].toInt() and 0xFF
        if (tag != expectedTag) throw IllegalArgumentException("widevine: unexpected DER tag $tag")
        if (pos >= data.size) throw IllegalArgumentException("widevine: truncated DER length")
        var len = data[pos++].toInt() and 0xFF
        if (len and 0x80 != 0) {
            val n = len and 0x7F
            if (n == 0 || n > 4 || pos + n > data.size) throw IllegalArgumentException("widevine: invalid DER length")
            len = 0
            repeat(n) { len = (len shl 8) or (data[pos++].toInt() and 0xFF) }
            if (len < 0) throw IllegalArgumentException("widevine: invalid DER length")
        }
        if (len > data.size - pos) throw IllegalArgumentException("widevine: truncated DER value")
        val out = data.copyOfRange(pos, pos + len)
        pos += len
        return out
    }
}

/** Parses a PKCS#1 RSAPrivateKey or PKCS#8 PrivateKeyInfo carrying an RSA key. */
internal fun widevineParseRsaPrivateKey(der: ByteArray): RSAPrivateKey {
    try {
        val outer = DerReader(der)
        val seq = outer.readSequence()
        if (outer.atEnd()) {
            val version = seq.readInteger()
            if (version != BigInteger.ZERO) throw IllegalArgumentException("widevine: unsupported PKCS#1 version")
            val n = seq.readInteger()
            val e = seq.readInteger()
            val d = seq.readInteger()
            val p = seq.readInteger()
            val q = seq.readInteger()
            val dp = seq.readInteger()
            val dq = seq.readInteger()
            val qi = seq.readInteger()
            if (seq.atEnd()) {
                val kf = KeyFactory.getInstance("RSA")
                return kf.generatePrivate(RSAPrivateCrtKeySpec(n, e, d, p, q, dp, dq, qi)) as RSAPrivateKey
            }
        }
    } catch (_: Exception) {
        // fall through to PKCS#8, matching x509.ParsePKCS1PrivateKey -> ParsePKCS8PrivateKey fallback
    }
    val parsed = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
    if (parsed !is RSAPrivateKey) throw IllegalArgumentException("widevine: not an RSA private key")
    return parsed
}

/** Parses a PKCS#1 RSAPublicKey or X.509 SubjectPublicKeyInfo carrying an RSA key. */
internal fun widevineParseRsaPublicKey(der: ByteArray): RSAPublicKey {
    try {
        val outer = DerReader(der)
        val seq = outer.readSequence()
        if (outer.atEnd()) {
            val n = seq.readInteger()
            val e = seq.readInteger()
            if (seq.atEnd()) {
                return KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, e)) as RSAPublicKey
            }
        }
    } catch (_: Exception) {
        // fall through to PKIX
    }
    val parsed = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
    if (parsed !is RSAPublicKey) throw IllegalArgumentException("widevine: not an RSA public key")
    return parsed
}

internal fun widevineRsaPublicKeysEqual(a: RSAPublicKey, b: RSAPublicKey): Boolean =
    a.modulus == b.modulus && a.publicExponent == b.publicExponent

private fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)

private fun os2ip(bytes: ByteArray): BigInteger = BigInteger(1, bytes)

private fun i2osp(value: BigInteger, length: Int): ByteArray {
    if (value.signum() < 0) throw IllegalArgumentException("widevine: negative integer")
    val raw = value.toByteArray()
    val trimmed = if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
    if (trimmed.size > length) throw IllegalArgumentException("widevine: integer too large")
    val out = ByteArray(length)
    trimmed.copyInto(out, length - trimmed.size)
    return out
}

private fun mgf1Sha1(seed: ByteArray, length: Int): ByteArray {
    val out = ByteArray(length)
    var written = 0
    var counter = 0L
    while (written < length) {
        val md = MessageDigest.getInstance("SHA-1")
        md.update(seed)
        md.update(
            byteArrayOf(
                ((counter ushr 24) and 0xFF).toByte(),
                ((counter ushr 16) and 0xFF).toByte(),
                ((counter ushr 8) and 0xFF).toByte(),
                (counter and 0xFF).toByte(),
            )
        )
        val block = md.digest()
        val take = minOf(block.size, length - written)
        block.copyInto(out, written, 0, take)
        written += take
        counter++
    }
    return out
}

/**
 * RSASSA-PSS signing with SHA-1, MGF1-SHA1 and a 20-byte salt (RFC 8017 §9.1.1),
 * implemented directly over modular exponentiation so it works on every JCA
 * provider (including Android minSdk 23 without RSASSA-PSS support).
 */
internal fun widevinePssSignSha1(key: RSAPrivateKey, message: ByteArray, salt: ByteArray? = null): ByteArray {
    val modBits = key.modulus.bitLength()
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
    val dbMask = mgf1Sha1(h, dbLen)
    val maskedDb = ByteArray(dbLen) { i -> (db[i].toInt() xor dbMask[i].toInt()).toByte() }
    val unusedBits = 8 * emLen - emBits
    if (unusedBits > 0) maskedDb[0] = (maskedDb[0].toInt() and (0xFF ushr unusedBits)).toByte()
    val em = ByteArray(emLen)
    maskedDb.copyInto(em, 0)
    h.copyInto(em, dbLen)
    em[emLen - 1] = 0xBC.toByte()
    val m = os2ip(em).modPow(key.privateExponent, key.modulus)
    return i2osp(m, (modBits + 7) / 8)
}

/** Verifies an RSASSA-PSS signature (SHA-1 / MGF1-SHA1 / 20-byte salt). */
internal fun widevinePssVerifySha1(key: RSAPublicKey, message: ByteArray, signature: ByteArray, saltLen: Int = 20): Boolean {
    val modBits = key.modulus.bitLength()
    val emBits = modBits - 1
    val emLen = (emBits + 7) / 8
    val k = (modBits + 7) / 8
    val hLen = 20
    if (signature.size != k || emLen < hLen + saltLen + 2) return false
    val s = os2ip(signature)
    if (s >= key.modulus) return false
    val m = s.modPow(key.publicExponent, key.modulus)
    if (m.bitLength() > 8 * emLen) return false
    val em = i2osp(m, emLen)
    if ((em[emLen - 1].toInt() and 0xFF) != 0xBC) return false
    val dbLen = emLen - hLen - 1
    val maskedDb = em.copyOfRange(0, dbLen)
    val h = em.copyOfRange(dbLen, dbLen + hLen)
    val unusedBits = 8 * emLen - emBits
    if (unusedBits > 0 && (((maskedDb[0].toInt() and 0xFF) ushr (8 - unusedBits)) != 0)) return false
    val dbMask = mgf1Sha1(h, dbLen)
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
    return MessageDigest.isEqual(sha1(mPrime), h)
}

/** RSAES-OAEP encryption with SHA-1, MGF1-SHA1 and an empty label. */
internal fun widevineOaepEncryptSha1(key: RSAPublicKey, message: ByteArray, seed: ByteArray? = null): ByteArray {
    val k = (key.modulus.bitLength() + 7) / 8
    val hLen = 20
    if (message.size > k - 2 * hLen - 2) throw IllegalArgumentException("widevine: OAEP message too long")
    val lHash = sha1(ByteArray(0))
    val db = ByteArray(k - hLen - 1)
    lHash.copyInto(db, 0)
    db[db.size - message.size - 1] = 0x01
    message.copyInto(db, db.size - message.size)
    val seedBytes = seed ?: AmCrypto.secureRandomBytes(hLen)
    require(seedBytes.size == hLen) { "widevine: OAEP seed must be 20 bytes" }
    val dbMask = mgf1Sha1(seedBytes, db.size)
    val maskedDb = ByteArray(db.size) { i -> (db[i].toInt() xor dbMask[i].toInt()).toByte() }
    val seedMask = mgf1Sha1(maskedDb, hLen)
    val maskedSeed = ByteArray(hLen) { i -> (seedBytes[i].toInt() xor seedMask[i].toInt()).toByte() }
    val em = ByteArray(k)
    em[0] = 0
    maskedSeed.copyInto(em, 1)
    maskedDb.copyInto(em, 1 + hLen)
    val c = os2ip(em).modPow(key.publicExponent, key.modulus)
    return i2osp(c, k)
}

/** RSAES-OAEP decryption with SHA-1, MGF1-SHA1 and an empty label. */
internal fun widevineOaepDecryptSha1(key: RSAPrivateKey, ciphertext: ByteArray): ByteArray {
    val k = (key.modulus.bitLength() + 7) / 8
    val hLen = 20
    if (ciphertext.size != k || k < 2 * hLen + 2) throw IllegalArgumentException("widevine: decrypt session key: invalid ciphertext length")
    val c = os2ip(ciphertext)
    if (c >= key.modulus) throw IllegalArgumentException("widevine: decrypt session key: ciphertext out of range")
    val m = c.modPow(key.privateExponent, key.modulus)
    val em = i2osp(m, k)
    if (em[0].toInt() != 0) throw IllegalArgumentException("widevine: decrypt session key: invalid OAEP padding")
    val maskedSeed = em.copyOfRange(1, 1 + hLen)
    val maskedDb = em.copyOfRange(1 + hLen, k)
    val seedMask = mgf1Sha1(maskedDb, hLen)
    val seed = ByteArray(hLen) { i -> (maskedSeed[i].toInt() xor seedMask[i].toInt()).toByte() }
    val dbMask = mgf1Sha1(seed, maskedDb.size)
    val db = ByteArray(maskedDb.size) { i -> (maskedDb[i].toInt() xor dbMask[i].toInt()).toByte() }
    val lHash = sha1(ByteArray(0))
    if (!MessageDigest.isEqual(lHash, db.copyOfRange(0, hLen))) throw IllegalArgumentException("widevine: decrypt session key: invalid OAEP padding")
    var idx = hLen
    while (idx < db.size && db[idx].toInt() == 0) idx++
    if (idx >= db.size || (db[idx].toInt() and 0xFF) != 0x01) throw IllegalArgumentException("widevine: decrypt session key: invalid OAEP padding")
    return db.copyOfRange(idx + 1, db.size)
}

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
