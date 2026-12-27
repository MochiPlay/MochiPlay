package dev.mochiplay.applemusic.playready

import dev.mochiplay.applemusic.internal.crypto.AmEncoding

// PlayReady Security Level values carried in BCERT BasicInfo objects.
const val SECURITY_LEVEL_150 = 150
const val SECURITY_LEVEL_2000 = 2000
const val SECURITY_LEVEL_3000 = 3000

// BCERT certificate types.
const val CERT_TYPE_PC = 1
const val CERT_TYPE_DEVICE = 2
const val CERT_TYPE_DOMAIN = 3
const val CERT_TYPE_ISSUER = 4
const val CERT_TYPE_CRL_SIGNER = 5
const val CERT_TYPE_SERVICE = 6
const val CERT_TYPE_SILVERLIGHT = 7
const val CERT_TYPE_APPLICATION = 8
const val CERT_TYPE_METERING = 9
const val CERT_TYPE_KEY_FILE_SIGNER = 10
const val CERT_TYPE_SERVER = 11
const val CERT_TYPE_LICENSE_SIGNER = 12

// BCERT object type tags.
internal const val BCERT_OBJ_BASIC: Int = 0x0001
internal const val BCERT_OBJ_KEY: Int = 0x0006
internal const val BCERT_OBJ_MANUFACTURER: Int = 0x0007
internal const val BCERT_OBJ_SIGNATURE: Int = 0x0008
internal const val BCERT_OBJ_EXT_DATA_CONTAINER: Int = 0x000c
internal const val BCERT_OBJ_EXT_DATA_SIGN_KEY: Int = 0x000b

// BCERT key usage flags.
const val KEY_USAGE_SIGN: Long = 1
const val KEY_USAGE_ENCRYPT_KEY: Long = 2
const val KEY_USAGE_SIGN_CRL: Long = 3
const val KEY_USAGE_ISSUER_ALL: Long = 4
const val KEY_USAGE_ISSUER_INDIV: Long = 5
const val KEY_USAGE_ISSUER_DEVICE: Long = 6
const val KEY_USAGE_ISSUER_LINK: Long = 7
const val KEY_USAGE_ISSUER_SERVER: Long = 15
const val KEY_USAGE_ISSUER_LICENSE_SIGNER: Long = 18
const val KEY_USAGE_SIGN_RESPONSE: Long = 20

/** One ECC-P256 public key entry inside a BCERT Key object. */
class BCertKey(
    val keyType: Int,
    val flags: Long,
    val publicKey: P256PublicKey?,
    val usages: List<Long>,
) {
    fun hasUsage(usage: Long): Boolean = usage in usages
}

/** Vendor metadata extracted from a BCERT Manufacturer object. */
data class ManufacturerInfo(
    val manufacturer: String = "",
    val modelName: String = "",
    val modelNumber: String = "",
)

/** A single PlayReady Binary Certificate within a chain. */
class BCert(
    val version: Long,
    val certId: ByteArray,
    val securityLevel: Int,
    val certType: Int,
    val expirationDate: Long,
    val clientId: ByteArray,
    val manufacturer: ManufacturerInfo,
    val keys: List<BCertKey>,
    val signature: ByteArray,
    val issuerKey: P256PublicKey?,
)

/** A parsed PlayReady Binary Certificate Chain ("CHAI"). */
class BCertChain(
    val version: Long,
    val flags: Long,
    val certificates: List<BCert>,
) {
    /** Leaf certificate (index 0), or null when empty. */
    fun leaf(): BCert? = certificates.firstOrNull()
}

internal fun pad4(n: Int): Int {
    val r = n % 4
    return if (r != 0) n + (4 - r) else n
}

private fun pad4Long(n: Long): Long {
    val r = n % 4
    return if (r != 0L) n + (4 - r) else n
}

private fun hexDump4(b: ByteArray): String = AmEncoding.toHex(b)

/**
 * Parses a binary PlayReady certificate chain ("CHAI" header followed by one
 * or more "CERT" binary certificates) without authenticating it.
 */
fun parseBCertChain(raw: ByteArray): BCertChain = parseBCertChainInternal(raw, null)

internal fun parseBCertChainInternal(raw: ByteArray, root: P256PublicKey?): BCertChain {
    if (raw.size < 20) throw IllegalArgumentException("playready: BCERT chain too short")
    if (!(raw[0] == 'C'.code.toByte() && raw[1] == 'H'.code.toByte() && raw[2] == 'A'.code.toByte() && raw[3] == 'I'.code.toByte())) {
        throw IllegalArgumentException("playready: invalid BCERT chain magic \"${raw.copyOfRange(0, 4).decodeToString()}\"")
    }
    val version = readU32BE(raw, 4)
    val totalLen = readU32BE(raw, 8)
    val flags = readU32BE(raw, 12)
    val certCount = readU32BE(raw, 16)
    if (totalLen < 20 || totalLen != raw.size.toLong()) {
        throw IllegalArgumentException("playready: invalid BCERT chain length $totalLen (have ${raw.size})")
    }
    if (certCount <= 0 || certCount > (totalLen - 20) / 16 || (root != null && certCount > 6)) {
        throw IllegalArgumentException("playready: invalid BCERT certificate count")
    }

    var at = 20
    val certs = ArrayList<BCert>(certCount.toInt())
    for (i in 0 until certCount.toInt()) {
        if (at + 16 > totalLen) throw IllegalArgumentException("playready: truncated BCERT header at index $i")
        if (!(raw[at] == 'C'.code.toByte() && raw[at + 1] == 'E'.code.toByte() &&
                raw[at + 2] == 'R'.code.toByte() && raw[at + 3] == 'T'.code.toByte())
        ) {
            throw IllegalArgumentException("playready: invalid BCERT magic \"${raw.copyOfRange(at, at + 4).decodeToString()}\" at index $i")
        }
        val certTotalLen = readU32BE(raw, at + 8)
        if (certTotalLen < 16 || certTotalLen > totalLen - at) {
            throw IllegalArgumentException("playready: invalid BCERT length $certTotalLen at index $i")
        }
        val cert = try {
            parseBCert(raw.copyOfRange(at, at + certTotalLen.toInt()), root != null)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("playready: BCERT[$i]: ${e.message}")
        }
        certs.add(cert)
        at += certTotalLen.toInt()
    }
    if (at.toLong() != totalLen) throw IllegalArgumentException("playready: trailing BCERT data")
    if (root != null) {
        if (version != 1L) throw IllegalArgumentException("playready: unsupported BCERT chain version")
        verifyBCertIssuers(certs, root)
    }
    return BCertChain(version, flags, certs)
}

private fun parseBCert(raw: ByteArray, verify: Boolean): BCert {
    val version = readU32BE(raw, 4)
    val signedLen = readU32BE(raw, 12)
    if (signedLen < 16 || signedLen > raw.size) throw IllegalArgumentException("playready: invalid signed_length $signedLen")

    var certId = ByteArray(0)
    var securityLevel = 0
    var certType = 0
    var expirationDate = 0L
    var clientId = ByteArray(0)
    var manufacturer = ManufacturerInfo()
    val keys = ArrayList<BCertKey>()
    var signature: ByteArray? = null
    var issuerKey: P256PublicKey? = null

    var hasBasic = false
    var extKey: ByteArray? = null
    var extData: ByteArray? = null
    var extPresent = false
    var at = 16
    while (at < raw.size) {
        if (at + 8 > raw.size) throw IllegalArgumentException("playready: truncated BCERT object header")
        val objType = readU16BE(raw, at + 2)
        val objLen = readU32BE(raw, at + 4)
        if (objLen < 8 || objLen > raw.size - at) {
            throw IllegalArgumentException("playready: invalid BCERT object 0x${objType.toString(16).padStart(4, '0')} length $objLen")
        }
        if (verify) {
            when (objType) {
                BCERT_OBJ_SIGNATURE -> {
                    if (at.toLong() != signedLen || objLen != 144L || readU16BE(raw, at + 8) != 1) {
                        throw IllegalArgumentException("playready: invalid P-256 signature boundary or type")
                    }
                }
                BCERT_OBJ_EXT_DATA_CONTAINER -> {
                    if (extData != null || (at + objLen > signedLen && (signature == null || at + objLen != raw.size.toLong()))) {
                        throw IllegalArgumentException("playready: invalid extension boundary")
                    }
                    extData = raw.copyOfRange(at + 8, at + objLen.toInt())
                }
                else -> if (at + objLen > signedLen) throw IllegalArgumentException("playready: unsigned BCERT object")
            }
        }
        val payload = raw.copyOfRange(at + 8, at + objLen.toInt())
        at += objLen.toInt()

        when (objType) {
            BCERT_OBJ_BASIC -> {
                if (hasBasic) throw IllegalArgumentException("playready: duplicate BasicInfo")
                if (payload.size < 80) throw IllegalArgumentException("playready: truncated BasicInfo object")
                certId = payload.copyOfRange(0, 16)
                securityLevel = readU32BE(payload, 16).toInt()
                extPresent = (readU32BE(payload, 20) and 1L) != 0L
                certType = readU32BE(payload, 24).toInt()
                // payload[28:60] digest value (32 bytes)
                expirationDate = readU32BE(payload, 60)
                clientId = payload.copyOfRange(64, 80)
                hasBasic = true
            }
            BCERT_OBJ_EXT_DATA_SIGN_KEY -> {
                if (extKey != null) throw IllegalArgumentException("playready: duplicate extension key")
                extKey = payload
            }
            BCERT_OBJ_KEY -> keys.addAll(parseBCertKeys(payload))
            BCERT_OBJ_MANUFACTURER -> manufacturer = parseBCertManufacturer(payload)
            BCERT_OBJ_SIGNATURE -> {
                val (sig, issuer) = parseBCertSignature(payload)
                signature = sig
                issuerKey = issuer
            }
        }
    }
    if (!hasBasic) throw IllegalArgumentException("playready: missing BasicInfo object")
    if (verify) {
        if (version != 1L || !verifyEcdsaRaw(issuerKey, raw.copyOfRange(0, signedLen.toInt()), signature ?: ByteArray(0))) {
            throw IllegalArgumentException("playready: invalid BCERT version or signature")
        }
        if (extPresent || extData != null) {
            if (!extPresent || !verifyExtension(extKey, extData)) {
                throw IllegalArgumentException("playready: invalid BCERT extension signature")
            }
        }
    }
    return BCert(
        version = version,
        certId = certId,
        securityLevel = securityLevel,
        certType = certType,
        expirationDate = expirationDate,
        clientId = clientId,
        manufacturer = manufacturer,
        keys = keys,
        signature = signature ?: ByteArray(0),
        issuerKey = issuerKey,
    )
}

private fun parseBCertKeys(payload: ByteArray): List<BCertKey> {
    if (payload.size < 4) throw IllegalArgumentException("playready: truncated Key object")
    val count = readU32BE(payload, 0)
    var at = 4
    if (count > (payload.size - 4).toLong() / 12) throw IllegalArgumentException("playready: invalid BCERT key count")
    val keys = ArrayList<BCertKey>(count.toInt())
    for (i in 0 until count.toInt()) {
        if (at + 8 > payload.size) throw IllegalArgumentException("playready: truncated BCERT key entry header")
        val keyType = readU16BE(payload, at)
        val keyLenBits = readU16BE(payload, at + 2)
        val flags = readU32BE(payload, at + 4)
        at += 8

        // ECC-256 public keys are 512 bits (X||Y); some generators write 256 bits.
        var keyBytes = keyLenBits / 8
        if (keyType == 1 && keyLenBits == 256) keyBytes = P256_POINT_SIZE
        if (keyBytes <= 0 || at + keyBytes + 4 > payload.size) {
            throw IllegalArgumentException("playready: invalid BCERT key length $keyLenBits bits")
        }
        val keyRaw = payload.copyOfRange(at, at + keyBytes)
        at += pad4(keyBytes)
        if (at + 4 > payload.size) throw IllegalArgumentException("playready: truncated BCERT key usage count")
        val usageCount = readU32BE(payload, at)
        at += 4
        if (usageCount > (payload.size - at).toLong() / 4) throw IllegalArgumentException("playready: truncated BCERT key usages")
        val usages = ArrayList<Long>(usageCount.toInt())
        repeat(usageCount.toInt()) {
            usages.add(readU32BE(payload, at))
            at += 4
        }

        var pub: P256PublicKey? = null
        if (keyType == 1) {
            pub = try {
                decodeP256Point(keyRaw)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("playready: BCERT key[$i]: ${e.message}")
            }
        }
        keys.add(BCertKey(keyType, flags, pub, usages))
    }
    return keys
}

private fun parseBCertManufacturer(payload: ByteArray): ManufacturerInfo {
    if (payload.size < 4) throw IllegalArgumentException("playready: truncated Manufacturer object")
    var at = 4 // skip flags
    fun readPaddedStr(): String {
        if (at + 4 > payload.size) throw IllegalArgumentException("playready: truncated Manufacturer string length")
        val n = readU32BE(payload, at)
        at += 4
        val padded = pad4Long(n)
        if (n > payload.size - at || padded > payload.size - at) {
            throw IllegalArgumentException("playready: truncated Manufacturer string data")
        }
        val s = payload.copyOfRange(at, at + n.toInt()).decodeToString().trimEnd('\u0000')
        at += padded.toInt()
        return s
    }
    val mfg = readPaddedStr()
    val model = readPaddedStr()
    val num = readPaddedStr()
    return ManufacturerInfo(manufacturer = mfg, modelName = model, modelNumber = num)
}

private fun parseBCertSignature(payload: ByteArray): Pair<ByteArray, P256PublicKey> {
    if (payload.size < 4) throw IllegalArgumentException("playready: truncated Signature object")
    val sigLen = readU16BE(payload, 2)
    var at = 4
    if (sigLen == 0 || at + pad4(sigLen) + 4 > payload.size) {
        throw IllegalArgumentException("playready: truncated Signature bytes")
    }
    val sig = payload.copyOfRange(at, at + sigLen)
    at += pad4(sigLen)
    val keyLenBits = readU32BE(payload, at)
    at += 4
    var keyBytes = keyLenBits / 8
    if (keyLenBits == 256L) keyBytes = P256_POINT_SIZE.toLong()
    if ((keyLenBits != 256L && keyLenBits != 512L) || at + keyBytes != payload.size.toLong()) {
        throw IllegalArgumentException("playready: invalid Signature issuer key")
    }
    val issuerKey = decodeP256Point(payload.copyOfRange(at, at + keyBytes.toInt()))
    return Pair(sig, issuerKey)
}

/** Microsoft PlayReady public root issuer (X || Y), independent of any device key. */
internal val playReadyRootIssuer: P256PublicKey by lazy {
    decodeP256Point(
        AmEncoding.fromHex(
            "864d61cff2256e422c568b3c28001cfb3e1527658584ba0521b79b1828d936de" +
                "1d826a8fc3e6e7fa7a90d5ca2946f1f64a2efb9f5dcffe7e434eb44293fac5ab"
        )
    )
}

/**
 * Parses a CHAI blob and checks all certificate signatures, issuer relationships,
 * expiration and the Microsoft root. Callers must still check the leaf's type
 * and key usages for their operation. No revocation lookup is performed.
 */
fun verifyBCertChain(raw: ByteArray): BCertChain = parseBCertChainInternal(raw, playReadyRootIssuer)

private fun verifyBCertIssuers(certs: List<BCert>, root: P256PublicKey) {
    val now = dev.mochiplay.applemusic.internal.platform.amCurrentTimeMillis() / 1000L
    for (i in certs.indices) {
        val c = certs[i]
        if (c.expirationDate <= now) throw IllegalArgumentException("playready: BCERT[$i] expired")
        if (i + 1 == certs.size) {
            if (c.issuerKey != root) throw IllegalArgumentException("playready: untrusted BCERT root issuer")
            break
        }
        val parent = certs[i + 1]
        if (parent.certType != CERT_TYPE_ISSUER || parent.securityLevel < c.securityLevel) {
            throw IllegalArgumentException("playready: invalid issuer for BCERT[$i]")
        }
        var matched = false
        for (key in parent.keys) {
            if (key.publicKey != null && key.publicKey == c.issuerKey && mayIssue(key, c.certType)) {
                matched = true
                break
            }
        }
        if (!matched) throw IllegalArgumentException("playready: no authorized issuer key for BCERT[$i]")
    }
}

private fun mayIssue(k: BCertKey, child: Int): Boolean {
    if (k.hasUsage(KEY_USAGE_ISSUER_ALL)) return true
    return when (child) {
        CERT_TYPE_ISSUER -> k.hasUsage(KEY_USAGE_ISSUER_LINK)
        CERT_TYPE_DEVICE -> k.hasUsage(KEY_USAGE_ISSUER_DEVICE)
        CERT_TYPE_SERVER -> k.hasUsage(KEY_USAGE_ISSUER_SERVER)
        CERT_TYPE_LICENSE_SIGNER -> k.hasUsage(KEY_USAGE_ISSUER_LICENSE_SIGNER)
        else -> false
    }
}

/**
 * Authenticates an optional hardware-ID extension record using the extension
 * public key embedded in the issuer-signed prefix. Only the single-record
 * layout is accepted.
 */
internal fun verifyExtension(key: ByteArray?, data: ByteArray?): Boolean {
    if (key == null || data == null) return false
    if (key.size != 72 || readU16BE(key, 0) != 1 || readU16BE(key, 2) != 512 || data.size < 12 + 76) return false
    val pub = try {
        decodeP256Point(key.copyOfRange(8, 72))
    } catch (_: Exception) {
        return false
    }
    val n = data.size - 76
    val record = data.copyOfRange(0, n)
    val sig = data.copyOfRange(n, n + 76)
    val size = readU32BE(record, 8)
    if (readU16BE(record, 2) != 14 || readU32BE(record, 4) != n.toLong() ||
        size > (n - 12).toLong() || pad4Long(size) != (n - 12).toLong()
    ) {
        return false
    }
    if (readU16BE(sig, 2) != 13 || readU32BE(sig, 4) != 76L ||
        readU16BE(sig, 8) != 1 || readU16BE(sig, 10) != 64
    ) {
        return false
    }
    return verifyEcdsaRaw(pub, record, sig.copyOfRange(12, 76))
}
