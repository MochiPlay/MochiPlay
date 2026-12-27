package dev.mochiplay.applemusic.internal.crypto

import dev.mochiplay.applemusic.internal.platform.AmBigInt
import dev.mochiplay.applemusic.internal.platform.amBigIntBitLength
import dev.mochiplay.applemusic.internal.platform.amBigIntModPow
import dev.mochiplay.applemusic.internal.platform.amBigIntOf
import dev.mochiplay.applemusic.internal.platform.amBigIntPositive
import dev.mochiplay.applemusic.internal.platform.amBigIntToFixed

/** Minimal ASN.1 DER TLV node. */
internal class DerTlv(
    val tag: Int,
    val data: ByteArray,
    val start: Int,
    val valueStart: Int,
    val valueEnd: Int,
) {
    val valueBytes: ByteArray get() = data.copyOfRange(valueStart, valueEnd)
    val fullBytes: ByteArray get() = data.copyOfRange(start, valueEnd)
}

internal class DerCursor(
    private val data: ByteArray,
    start: Int = 0,
    private val end: Int = data.size,
) {
    private var pos = start

    fun atEnd(): Boolean = pos >= end

    fun readTlv(expectedTag: Int? = null): DerTlv {
        if (pos >= end) throw IllegalArgumentException("DER: truncated tag")
        val tlvStart = pos
        val tag = data[pos++].toInt() and 0xFF
        if (expectedTag != null && tag != expectedTag) {
            throw IllegalArgumentException("DER: expected tag 0x${expectedTag.toString(16)}, got 0x${tag.toString(16)}")
        }
        if (pos >= end) throw IllegalArgumentException("DER: truncated length")
        var len = data[pos++].toInt() and 0xFF
        if ((len and 0x80) != 0) {
            val n = len and 0x7F
            if (n == 0 || n > 4 || pos + n > end) throw IllegalArgumentException("DER: invalid length")
            len = 0
            repeat(n) { len = (len shl 8) or (data[pos++].toInt() and 0xFF) }
            if (len < 0) throw IllegalArgumentException("DER: negative length")
        }
        if (len > end - pos) throw IllegalArgumentException("DER: truncated value")
        val vStart = pos
        val vEnd = pos + len
        pos = vEnd
        return DerTlv(tag, data, tlvStart, vStart, vEnd)
    }

    fun readSequence(): DerCursor {
        val tlv = readTlv(0x30)
        return DerCursor(data, tlv.valueStart, tlv.valueEnd)
    }

    fun readPositiveInteger(): AmBigInt {
        val body = readTlv(0x02).valueBytes
        if (body.isEmpty()) throw IllegalArgumentException("DER: empty integer")
        if ((body[0].toInt() and 0x80) != 0) throw IllegalArgumentException("DER: negative integer")
        return amBigIntPositive(body)
    }

    fun readBitStringBytes(): ByteArray {
        val body = readTlv(0x03).valueBytes
        if (body.isEmpty() || body[0].toInt() != 0) throw IllegalArgumentException("DER: unsupported BIT STRING padding")
        return body.copyOfRange(1, body.size)
    }

    fun readOctetStringBytes(): ByteArray = readTlv(0x04).valueBytes

    fun readOidBytes(): ByteArray = readTlv(0x06).valueBytes
}

/** RSA public key in pure KMP representation. */
data class AmRsaPublicKey(
    val modulus: AmBigInt,
    val publicExponent: AmBigInt,
) {
    val bitLength: Int get() = amBigIntBitLength(modulus)
    val modulusByteLength: Int get() = (bitLength + 7) / 8
}

/** RSA private key in pure KMP representation (CRT components optional). */
data class AmRsaPrivateKey(
    val modulus: AmBigInt,
    val privateExponent: AmBigInt,
    val publicExponent: AmBigInt? = null,
    val primeP: AmBigInt? = null,
    val primeQ: AmBigInt? = null,
    val primeExponentP: AmBigInt? = null,
    val primeExponentQ: AmBigInt? = null,
    val crtCoefficient: AmBigInt? = null,
) {
    val bitLength: Int get() = amBigIntBitLength(modulus)
    val modulusByteLength: Int get() = (bitLength + 7) / 8

    fun toPublicKeyOrNull(): AmRsaPublicKey? = publicExponent?.let { AmRsaPublicKey(modulus, it) }
}

/** Minimal parsed X.509 certificate exposing serial number and RSA public key (when present). */
class AmX509Certificate(
    val der: ByteArray,
    val serialNumber: AmBigInt,
    val publicKey: AmRsaPublicKey?,
)

// OID 1.2.840.113549.1.1.1 (rsaEncryption)
private val OID_RSA_ENCRYPTION = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x01)

/** Parse an X.509 DER certificate and extract serialNumber + RSA SubjectPublicKeyInfo (if RSA). */
fun amParseX509Certificate(der: ByteArray): AmX509Certificate {
    val outer = DerCursor(der)
    val cert = outer.readSequence()
    if (!outer.atEnd()) throw IllegalArgumentException("X.509: trailing bytes after certificate")
    val tbs = cert.readSequence()
    // Optional [0] EXPLICIT version
    val first = tbs.readTlv()
    val serialTlv = if (first.tag == 0xA0) tbs.readTlv(0x02) else {
        if (first.tag != 0x02) throw IllegalArgumentException("X.509: expected serialNumber INTEGER")
        first
    }
    val serialBytes = serialTlv.valueBytes
    val serial = if (serialBytes.isEmpty()) amBigIntOf(0) else {
        val clean = if (serialBytes[0] == 0.toByte() && serialBytes.size > 1) serialBytes.copyOfRange(1, serialBytes.size) else serialBytes
        amBigIntPositive(clean)
    }
    // signature AlgorithmIdentifier
    tbs.readTlv(0x30)
    // issuer Name
    tbs.readTlv(0x30)
    // validity Validity
    tbs.readTlv(0x30)
    // subject Name
    tbs.readTlv(0x30)
    // subjectPublicKeyInfo
    val spki = tbs.readSequence()
    val algId = spki.readSequence()
    val oid = algId.readOidBytes()
    val rsaPub = if (oid.contentEquals(OID_RSA_ENCRYPTION)) {
        val keyBits = spki.readBitStringBytes()
        amParsePkcs1RsaPublicKey(keyBits)
    } else {
        null
    }
    return AmX509Certificate(der.copyOf(), serial, rsaPub)
}

/** Parse PKCS#1 RSAPublicKey: SEQUENCE { modulus INTEGER, publicExponent INTEGER }. */
fun amParsePkcs1RsaPublicKey(der: ByteArray): AmRsaPublicKey {
    val outer = DerCursor(der)
    val seq = outer.readSequence()
    if (!outer.atEnd()) throw IllegalArgumentException("RSA: trailing bytes after PKCS#1 public key")
    val n = seq.readPositiveInteger()
    val e = seq.readPositiveInteger()
    if (!seq.atEnd()) throw IllegalArgumentException("RSA: extra fields in PKCS#1 public key")
    return AmRsaPublicKey(n, e)
}

/** Parse PKCS#1 RSAPublicKey OR X.509 SubjectPublicKeyInfo carrying an RSA key. */
fun amParseRsaPublicKey(der: ByteArray): AmRsaPublicKey {
    try {
        return amParsePkcs1RsaPublicKey(der)
    } catch (_: Exception) {
        // fall through to SubjectPublicKeyInfo
    }
    val outer = DerCursor(der)
    val spki = outer.readSequence()
    if (!outer.atEnd()) throw IllegalArgumentException("RSA: trailing bytes after SPKI")
    val algId = spki.readSequence()
    val oid = algId.readOidBytes()
    if (!oid.contentEquals(OID_RSA_ENCRYPTION)) throw IllegalArgumentException("RSA: SPKI algorithm is not rsaEncryption")
    return amParsePkcs1RsaPublicKey(spki.readBitStringBytes())
}

/** Parse PKCS#1 RSAPrivateKey: SEQUENCE { version, n, e, d, p, q, dp, dq, qi }. */
fun amParsePkcs1RsaPrivateKey(der: ByteArray): AmRsaPrivateKey {
    val outer = DerCursor(der)
    val seq = outer.readSequence()
    if (!outer.atEnd()) throw IllegalArgumentException("RSA: trailing bytes after PKCS#1 private key")
    val version = seq.readPositiveInteger()
    if (!version.isZero()) throw IllegalArgumentException("RSA: unsupported PKCS#1 version")
    val n = seq.readPositiveInteger()
    val e = seq.readPositiveInteger()
    val d = seq.readPositiveInteger()
    val p = seq.readPositiveInteger()
    val q = seq.readPositiveInteger()
    val dp = seq.readPositiveInteger()
    val dq = seq.readPositiveInteger()
    val qi = seq.readPositiveInteger()
    if (!seq.atEnd()) throw IllegalArgumentException("RSA: extra fields in PKCS#1 private key")
    return AmRsaPrivateKey(n, d, e, p, q, dp, dq, qi)
}

/** Parse PKCS#1 RSAPrivateKey OR PKCS#8 PrivateKeyInfo carrying an RSA key. */
fun amParseRsaPrivateKey(der: ByteArray): AmRsaPrivateKey {
    try {
        return amParsePkcs1RsaPrivateKey(der)
    } catch (_: Exception) {
        // fall through to PKCS#8
    }
    val outer = DerCursor(der)
    val pki = outer.readSequence()
    if (!outer.atEnd()) throw IllegalArgumentException("RSA: trailing bytes after PKCS#8")
    val version = pki.readPositiveInteger()
    if (!version.isZero()) throw IllegalArgumentException("RSA: unsupported PKCS#8 version")
    val algId = pki.readSequence()
    val oid = algId.readOidBytes()
    if (!oid.contentEquals(OID_RSA_ENCRYPTION)) throw IllegalArgumentException("RSA: PKCS#8 algorithm is not rsaEncryption")
    return amParsePkcs1RsaPrivateKey(pki.readOctetStringBytes())
}

/** Raw RSA public operation using CRT-free modPow. */
fun amRsaPublicOp(key: AmRsaPublicKey, input: AmBigInt): AmBigInt =
    amBigIntModPow(input, key.publicExponent, key.modulus)

/** Raw RSA private operation using CRT when available for speed. */
fun amRsaPrivateOp(key: AmRsaPrivateKey, input: AmBigInt): AmBigInt {
    val p = key.primeP
    val q = key.primeQ
    val dp = key.primeExponentP
    val dq = key.primeExponentQ
    val qi = key.crtCoefficient
    if (p != null && q != null && dp != null && dq != null && qi != null) {
        val m1 = amBigIntModPow(input.mod(p), dp, p)
        val m2 = amBigIntModPow(input.mod(q), dq, q)
        var diff = m1 - m2
        if (diff.isNegative) {
            // Ensure non-negative modulo p
            diff = diff.mod(p)
        }
        val h = (qi * diff).mod(p)
        return m2 + h * q
    }
    return amBigIntModPow(input, key.privateExponent, key.modulus)
}

fun amMgf1(seed: ByteArray, length: Int, hash: (ByteArray) -> ByteArray, hashLen: Int): ByteArray {
    val out = ByteArray(length)
    var counter = 0
    var pos = 0
    while (pos < length) {
        val buf = ByteArray(seed.size + 4)
        seed.copyInto(buf, 0)
        buf[seed.size] = (counter ushr 24).toByte()
        buf[seed.size + 1] = (counter ushr 16).toByte()
        buf[seed.size + 2] = (counter ushr 8).toByte()
        buf[seed.size + 3] = counter.toByte()
        val digest = hash(buf)
        val copy = minOf(hashLen, length - pos)
        digest.copyInto(out, pos, 0, copy)
        pos += copy
        counter++
    }
    return out
}

fun amRsaOaepEncrypt(
    publicKey: AmRsaPublicKey,
    message: ByteArray,
    hash: (ByteArray) -> ByteArray,
    hashLen: Int,
    label: ByteArray = ByteArray(0),
    seedIn: ByteArray? = null,
): ByteArray {
    val k = publicKey.modulusByteLength
    if (message.size > k - 2 * hashLen - 2) {
        throw IllegalArgumentException("RSA-OAEP: message too long")
    }
    val lHash = hash(label)
    val dbLen = k - hashLen - 1
    val db = ByteArray(dbLen)
    lHash.copyInto(db, 0)
    db[dbLen - message.size - 1] = 0x01
    message.copyInto(db, dbLen - message.size)
    val seed = seedIn?.copyOf() ?: AmCrypto.secureRandomBytes(hashLen)
    require(seed.size == hashLen) { "RSA-OAEP: invalid seed length" }
    val dbMask = amMgf1(seed, dbLen, hash, hashLen)
    val maskedDb = ByteArray(dbLen) { (db[it].toInt() xor dbMask[it].toInt()).toByte() }
    val seedMask = amMgf1(maskedDb, hashLen, hash, hashLen)
    val maskedSeed = ByteArray(hashLen) { (seed[it].toInt() xor seedMask[it].toInt()).toByte() }
    val em = ByteArray(k)
    maskedSeed.copyInto(em, 1)
    maskedDb.copyInto(em, 1 + hashLen)
    val m = amBigIntPositive(em)
    val c = amRsaPublicOp(publicKey, m)
    return amBigIntToFixed(c, k)
}

fun amRsaOaepDecrypt(
    privateKey: AmRsaPrivateKey,
    ciphertext: ByteArray,
    hash: (ByteArray) -> ByteArray,
    hashLen: Int,
    label: ByteArray = ByteArray(0),
): ByteArray {
    val k = privateKey.modulusByteLength
    if (ciphertext.size != k || k < 2 * hashLen + 2) {
        throw IllegalArgumentException("RSA-OAEP: invalid ciphertext length")
    }
    val c = amBigIntPositive(ciphertext)
    if (c >= privateKey.modulus) {
        throw IllegalArgumentException("RSA-OAEP: ciphertext representative out of range")
    }
    val em = amBigIntToFixed(amRsaPrivateOp(privateKey, c), k)
    if (em[0] != 0.toByte()) {
        throw IllegalArgumentException("RSA-OAEP: invalid padding")
    }
    val maskedSeed = em.copyOfRange(1, 1 + hashLen)
    val maskedDb = em.copyOfRange(1 + hashLen, k)
    val seedMask = amMgf1(maskedDb, hashLen, hash, hashLen)
    val seed = ByteArray(hashLen) { (maskedSeed[it].toInt() xor seedMask[it].toInt()).toByte() }
    val dbMask = amMgf1(seed, maskedDb.size, hash, hashLen)
    val db = ByteArray(maskedDb.size) { (maskedDb[it].toInt() xor dbMask[it].toInt()).toByte() }
    val lHash = hash(label)
    if (!AmCrypto.constantTimeEquals(lHash, db.copyOfRange(0, hashLen))) {
        throw IllegalArgumentException("RSA-OAEP: invalid label hash")
    }
    var idx = hashLen
    while (idx < db.size && db[idx] == 0.toByte()) idx++
    if (idx >= db.size || db[idx] != 0x01.toByte()) {
        throw IllegalArgumentException("RSA-OAEP: invalid separator")
    }
    return db.copyOfRange(idx + 1, db.size)
}
