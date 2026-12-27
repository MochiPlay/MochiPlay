package dev.mochiplay.applemusic.fairplay

import dev.mochiplay.applemusic.internal.platform.amHex

import dev.mochiplay.applemusic.internal.platform.AmByteArrayOutputStream
import dev.mochiplay.applemusic.internal.crypto.AmRsaPrivateKey

// SPC v3 container, Kotone 0.2.0 TLLV client profiles and ExtDeviceAuth codecs,
// port of spc_v3.go.

const val spcv3Version: Int = 3
const val spcv3Reserved: Int = 0
const val spcv3HeaderLen: Int = 328
const val spcv3IntegrityTagLen: Int = 16
const val spcv3MinLen: Int = spcv3HeaderLen + spcv3IntegrityTagLen
const val spcv3WrappedKeyLen: Int = 256
const val spcv3CertHashLen: Int = 32

const val extDeviceAuthVersion: Long = 2
const val extDeviceAuthBodyLen: Int = 80
const val extDeviceAuthTotalLen: Int = 88
const val extDeviceAuthNonceLen: Int = 16
const val extDeviceAuthCertSHA1Len: Int = 20
const val extDeviceAuthSessionMaterialLen: Int = 32
const val extDeviceAuthFlags: Long = 0x14080100
const val extDeviceAuthType: Long = 4
const val extDeviceAuthTypeMacOS: Long = 2

const val macOSDeviceIdentityLen: Int = 36
const val macOSPlatformExtLen: Int = 8
const val appleSiliconChipIDLen: Int = 28
const val skr1v3MaxLen: Int = 256
const val skr1v3StdLen: Int = 96
const val r2v3MaxLen: Int = 64
const val r2v3StdLen: Int = 21

const val securityLevelAudio: Long = 0x17D99D574EED567D
const val securityLevelBaseline: Long = 0x32F0004966A5C4F8L
const val securityLevelMain: Long = 0x4E7FD92421D588B4L

const val capabilitiesBaseline: Long = 0x5F
const val capabilitiesMain: Long = 0x7F

const val deviceTypeAndroid: Long = 0x61F568A4799CEF9BL
const val deviceTypeMac: Long = 0x358C41B1EC78F599L
val deviceTypeIOS: Long = 0x8551FD5E31F479B3uL.toLong()
val deviceTypeTV: Long = 0xC1500767C86C1FAEuL.toLong()
val deviceTypeWindows: Long = 0xFFFFFFFFF1832AC9uL.toLong()
const val keyFormatV1EncryptedCK: Long = 0x58B38165AF0E3D5A
val keyFormatExtendedAlt: Long = 0xC548FE97476B5220uL.toLong()
val keyFormatVideoExtended: Long = 0x657F8B8DA628EF83uL.toLong()
val keyFormatV1EncryptedCKWindows: Long = 0xFFFFFFFFAF0E3D5AuL.toLong()
const val keyFormatExtendedAltWindows: Long = 0x00000000476B5220L
val keyFormatVideoExtendedWindows: Long = 0xFFFFFFFFA628EF83uL.toLong()
val streamingIndicatorDefault: Long = 0xABB0256A31843974uL.toLong()
val streamingIndicatorAlt: Long = 0xB25E8ADBEE01F4D5uL.toLong()
val streamingIndicatorAirPlay: Long = streamingIndicatorDefault
val streamingIndicatorAVAdapter: Long = streamingIndicatorAlt

const val windowsExtContextMagic: Long = 0x87E5AC08

private val spcv3ProtocolVersionUUID = hexDecode("6644ff2ba87c99b6ff9655270cd068a6")
private val spcv3EncryptionKeySeed = hexDecode("70d1e6c34f07e849b3a624340f4f176d")
private val spcv3IntegrityKeySeed = hexDecode("96d3435f6ef08d7d121fa86b253e4ac9")
private val spcv3EncryptionIVSeed = hexDecode("c11b3ed1a3803f4e1322a08803145ac6")
private val skr1v3VersionUUID = hexDecode("6de84b4dcbe428b1c3d5a6cc0dcfaa34")

val defaultSupportedKeyFormats: List<Long> = listOf(
    keyFormatV1EncryptedCK,
    keyFormatExtendedAlt,
    keyFormatVideoExtended,
)
val windowsSupportedKeyFormats: List<Long> = listOf(
    keyFormatV1EncryptedCKWindows,
    keyFormatExtendedAltWindows,
    keyFormatVideoExtendedWindows,
)
val macOSProtocolVersionsSupported: List<Int> = listOf(1, 2, 4)
val windowsProtocolVersionsSupported: List<Int> = listOf(1, 2, 4)

data class SPCV3Keys(
    val EncryptionKey: ByteArray,
    val EncryptionIV: ByteArray,
    val IntegrityKey: ByteArray,
)

/** Derives (encryptionKey, encryptionIV, integrityKey) from a 16-byte SPC v3 master key. */
fun deriveSPCV3Keys(masterKey: ByteArray): SPCV3Keys {
    if (masterKey.size != 16) fail("kotone: masterKey must be 16 bytes, got ${masterKey.size}")
    return SPCV3Keys(
        EncryptionKey = aesECBEncrypt(masterKey, spcv3EncryptionKeySeed),
        EncryptionIV = aesECBEncrypt(masterKey, spcv3EncryptionIVSeed),
        IntegrityKey = aesECBEncrypt(masterKey, spcv3IntegrityKeySeed),
    )
}

private fun cmacLeftShiftOne(input: ByteArray): ByteArray {
    val out = ByteArray(16)
    var carry = 0
    for (i in 15 downTo 0) {
        val v = u8(input[i])
        out[i] = ((v shl 1) or carry).toByte()
        carry = v ushr 7
    }
    return out
}

/** Computes the RFC 4493 16-byte AES-128-CMAC tag over data. */
fun computeSPCV3CMAC(integrityKey: ByteArray, data: ByteArray): ByteArray {
    if (integrityKey.size != 16) fail("kotone: integrityKey must be 16 bytes, got ${integrityKey.size}")
    val zero = ByteArray(16)
    val l = aesECBEncrypt(integrityKey, zero)
    val k1 = cmacLeftShiftOne(l)
    if (u8(l[0]) and 0x80 != 0) k1[15] = (u8(k1[15]) xor 0x87).toByte()
    val k2 = cmacLeftShiftOne(k1)
    if (u8(k1[0]) and 0x80 != 0) k2[15] = (u8(k2[15]) xor 0x87).toByte()

    var n = (data.size + 15) / 16
    var complete = data.isNotEmpty() && data.size % 16 == 0
    if (n == 0) {
        n = 1
        complete = false
    }

    val last = ByteArray(16)
    if (complete) {
        data.copyInto(last, 0, (n - 1) * 16, (n - 1) * 16 + 16)
        for (i in 0 until 16) last[i] = (u8(last[i]) xor u8(k1[i])).toByte()
    } else {
        val rem = data.copyOfRange((n - 1) * 16, data.size)
        rem.copyInto(last, 0, 0, rem.size)
        last[rem.size] = 0x80.toByte()
        for (i in 0 until 16) last[i] = (u8(last[i]) xor u8(k2[i])).toByte()
    }

    var x = ByteArray(16)
    val y = ByteArray(16)
    for (i in 0 until n - 1) {
        val chunk = data.copyOfRange(i * 16, (i + 1) * 16)
        for (j in 0 until 16) y[j] = (u8(x[j]) xor u8(chunk[j])).toByte()
        x = aesECBEncrypt(integrityKey, y.copyOf())
    }
    for (j in 0 until 16) y[j] = (u8(x[j]) xor u8(last[j])).toByte()
    return aesECBEncrypt(integrityKey, y)
}

data class SPCV3BuildResult(
    val spcBytes: ByteArray,
    val masterKey: ByteArray,
    val encIV: ByteArray,
)

/** Wraps a 16-byte-aligned TLLV stream into an SPC v3 container. */
fun buildSPCV3Container(
    plaintextTLLV: ByteArray,
    certDER: ByteArray,
    masterKey: ByteArray?,
    protocolVersionUUID: ByteArray?,
): SPCV3BuildResult {
    if (plaintextTLLV.isEmpty() || plaintextTLLV.size % 16 != 0) {
        fail("kotone: SPC v3 plaintext TLLV must be non-empty and 16-byte aligned, got ${plaintextTLLV.size}")
    }
    var uuidBytes: ByteArray = spcv3ProtocolVersionUUID
    if (protocolVersionUUID != null && protocolVersionUUID.isNotEmpty()) {
        if (protocolVersionUUID.size != 16) {
            fail("kotone: protocolVersionUUID must be 16 bytes, got ${protocolVersionUUID.size}")
        }
        uuidBytes = protocolVersionUUID
    }
    val mk: ByteArray
    if (masterKey == null || masterKey.isEmpty()) {
        mk = fillRandom(null, 16)
    } else {
        if (masterKey.size != 16) fail("kotone: masterKey must be 16 bytes, got ${masterKey.size}")
        mk = masterKey.copyOf()
    }
    val leaf = SelectLeafCert(certDER)
    val wrapped = try {
        rsaEncryptOaepSha256(leaf.PublicKey, mk)
    } catch (e: Exception) {
        throw IllegalArgumentException("kotone: RSA-OAEP wrap masterKey: ${e.message}", e)
    }
    if (wrapped.size != spcv3WrappedKeyLen) fail("kotone: wrapped master key must be 256 bytes, got ${wrapped.size}")
    val certHash256 = sha256(leaf.DER)
    val keys = deriveSPCV3Keys(mk)
    val encPayload = aesCBCEncrypt(keys.EncryptionKey, keys.EncryptionIV, plaintextTLLV)
    val lenField = ByteArray(16)
    putU32BE(lenField, 12, encPayload.size)

    val cmacIn = AmByteArrayOutputStream()
    cmacIn.write(wrapped)
    cmacIn.write(certHash256)
    cmacIn.write(lenField)
    cmacIn.write(encPayload)
    val tag = computeSPCV3CMAC(keys.IntegrityKey, cmacIn.toByteArray())

    val raw = AmByteArrayOutputStream()
    val hdr8 = ByteArray(8)
    putU32BE(hdr8, 0, spcv3Version)
    putU32BE(hdr8, 4, spcv3Reserved)
    raw.write(hdr8)
    raw.write(uuidBytes)
    raw.write(cmacIn.toByteArray())
    raw.write(tag)
    return SPCV3BuildResult(raw.toByteArray(), mk, keys.EncryptionIV)
}

/** Decoded fields and verification status of an SPC v3 message. */
data class ParsedSPCV3(
    val Valid: Boolean,
    val Version: Long,
    val Reserved: Long,
    val ProtocolVersionUUID: ByteArray,
    val WrappedKey: ByteArray,
    val CertHash256: ByteArray,
    val PayloadLength: Long,
    val IntegrityTag: ByteArray?,
    val MasterKey: ByteArray?,
    val EncryptionKey: ByteArray?,
    val DataIV: ByteArray?,
    val IntegrityKey: ByteArray?,
    val PlaintextTLLV: ByteArray?,
    val Checks: Map<String, Boolean>,
)

/**
 * Parses and validates an SPC v3 container, optionally verifying CMAC and
 * decrypting its plaintext TLLV payload when masterKey or privKey is supplied.
 */
fun parseSPCV3Container(
    spcBytes: ByteArray,
    expectedCertDER: ByteArray?,
    masterKey: ByteArray?,
    privKey: AmRsaPrivateKey?,
): ParsedSPCV3 {
    val checks = LinkedHashMap<String, Boolean>()
    if (spcBytes.size < spcv3MinLen) {
        checks["min_length"] = false
        return ParsedSPCV3(
            Valid = false, Version = 0, Reserved = 0,
            ProtocolVersionUUID = ByteArray(0), WrappedKey = ByteArray(0), CertHash256 = ByteArray(0),
            PayloadLength = 0, IntegrityTag = null, MasterKey = null, EncryptionKey = null,
            DataIV = null, IntegrityKey = null, PlaintextTLLV = null, Checks = checks,
        )
    }
    checks["min_length"] = true

    val ver = u32Long(getU32BE(spcBytes, 0))
    val res = u32Long(getU32BE(spcBytes, 4))
    val protoUUID = spcBytes.copyOfRange(8, 24)
    val wrapped = spcBytes.copyOfRange(24, 280)
    val certHash256 = spcBytes.copyOfRange(280, 312)
    val resPad = spcBytes.copyOfRange(312, 324)
    val payloadLen = u32Long(getU32BE(spcBytes, 324))
    val expectedTotal = spcv3HeaderLen.toLong() + payloadLen + spcv3IntegrityTagLen

    checks["version_is_3"] = ver == spcv3Version.toLong()
    checks["reserved_zero"] = res == spcv3Reserved.toLong()
    checks["protocol_version_uuid"] = protoUUID.contentEquals(spcv3ProtocolVersionUUID)
    checks["reserved_pad_zero"] = resPad.contentEquals(ByteArray(12))
    checks["payload_aligned_16"] = payloadLen > 0 && payloadLen % 16L == 0L
    checks["length_matches"] = spcBytes.size.toLong() == expectedTotal

    if (expectedCertDER != null && expectedCertDER.isNotEmpty()) {
        val leaf = SelectLeafCert(expectedCertDER)
        val wantHash = sha256(leaf.DER)
        checks["cert_hash_matches"] = constantTimeEquals(certHash256, wantHash)
    }

    var encPayload: ByteArray? = null
    var tag: ByteArray? = null
    if (checks["length_matches"] == true) {
        val plen = payloadLen.toInt()
        encPayload = spcBytes.copyOfRange(spcv3HeaderLen, spcv3HeaderLen + plen)
        tag = spcBytes.copyOfRange(spcv3HeaderLen + plen, spcBytes.size)
    }

    var mkResolved: ByteArray? = null
    if (masterKey != null && masterKey.isNotEmpty()) {
        if (masterKey.size != 16) fail("kotone: masterKey must be 16 bytes, got ${masterKey.size}")
        mkResolved = masterKey.copyOf()
    } else if (privKey != null && checks["length_matches"] == true) {
        val dec = try {
            rsaDecryptOaepSha256(privKey, wrapped)
        } catch (_: Exception) {
            null
        }
        if (dec != null && dec.size >= 16) {
            mkResolved = dec.copyOfRange(0, 16)
            checks["rsa_decrypt_ok"] = true
        } else {
            checks["rsa_decrypt_ok"] = false
        }
    }

    var encKey: ByteArray? = null
    var encIV: ByteArray? = null
    var intKey: ByteArray? = null
    var plain: ByteArray? = null
    if (mkResolved != null && mkResolved.size == 16 && checks["length_matches"] == true &&
        checks["payload_aligned_16"] == true
    ) {
        val keys = deriveSPCV3Keys(mkResolved)
        encKey = keys.EncryptionKey
        encIV = keys.EncryptionIV
        intKey = keys.IntegrityKey
        val calcCMAC = computeSPCV3CMAC(intKey, spcBytes.copyOfRange(24, spcv3HeaderLen + payloadLen.toInt()))
        checks["cmac_valid"] = constantTimeEquals(calcCMAC, tag!!)
        if (checks["cmac_valid"] == true) {
            plain = aesCBCDecrypt(encKey, encIV, encPayload!!)
        }
    }

    var valid = true
    for (ok in checks.values) {
        if (!ok) {
            valid = false
            break
        }
    }
    return ParsedSPCV3(
        Valid = valid,
        Version = ver,
        Reserved = res,
        ProtocolVersionUUID = protoUUID,
        WrappedKey = wrapped,
        CertHash256 = certHash256,
        PayloadLength = payloadLen,
        IntegrityTag = tag,
        MasterKey = mkResolved,
        EncryptionKey = encKey,
        DataIV = encIV,
        IntegrityKey = intKey,
        PlaintextTLLV = plain,
        Checks = checks,
    )
}

private fun encodeExtDeviceAuthValue(body: ByteArray, version0: Long): ByteArray {
    if (body.isEmpty()) fail("kotone: ext_device_auth body must not be empty")
    val version = if (version0 == 0L) extDeviceAuthVersion else version0
    val out = ByteArray(8 + body.size)
    putU32BE(out, 0, version.toInt())
    putU32BE(out, 4, body.size)
    body.copyInto(out, 8)
    return out
}

/** Configures [encodeExtDeviceAuthPlaintext] / [encodeExtDeviceAuthBlock]. */
data class ExtDeviceAuthOptions(
    val CertSHA1: ByteArray? = null,
    val CertDER: ByteArray? = null,
    val Nonce: ByteArray? = null,
    val SessionMaterial: ByteArray? = null,
    val PlaintextBody: ByteArray? = null,
    val Flags: Long = 0L,
    val AuthType: Long = 0L,
    val Version: Long = 0L,
)

/** Decrypted fields of an 88-byte ExtDeviceAuthBlock. */
data class DecodedExtDeviceAuth(
    val Version: Long,
    val BodyLen: Long,
    val Nonce: ByteArray,
    val Flags: Long,
    val AuthType: Long,
    val CertSHA1: ByteArray,
    val SessionMaterialLen: Long,
    val SessionMaterial: ByteArray,
    val PlaintextBody: ByteArray,
)

/** Builds the 80-byte plaintext body of an ExtDeviceAuthBlock. */
fun encodeExtDeviceAuthPlaintext(opts: ExtDeviceAuthOptions): ByteArray {
    val nonce = if (opts.Nonce != null && opts.Nonce.isNotEmpty()) opts.Nonce else fillRandom(null, extDeviceAuthNonceLen)
    if (nonce.size != extDeviceAuthNonceLen) fail("kotone: nonce must be $extDeviceAuthNonceLen bytes, got ${nonce.size}")

    val digest: ByteArray
    if (opts.CertSHA1 != null && opts.CertSHA1.isNotEmpty()) {
        if (opts.CertSHA1.size != extDeviceAuthCertSHA1Len) {
            fail("kotone: cert_sha1 must be $extDeviceAuthCertSHA1Len bytes, got ${opts.CertSHA1.size}")
        }
        digest = opts.CertSHA1
    } else if (opts.CertDER != null && opts.CertDER.isNotEmpty()) {
        var leaf: LeafCertInfo? = null
        var leafErr: Exception? = null
        try {
            leaf = SelectLeafCert(opts.CertDER)
        } catch (e: Exception) {
            leafErr = e
        }
        if (leaf != null) {
            digest = leaf.SHA1
        } else {
            val certs: List<ByteArray>
            try {
                certs = splitDERCerts(opts.CertDER).first
            } catch (_: Exception) {
                throw leafErr!!
            }
            if (certs.isEmpty()) throw leafErr!!
            digest = sha1(certs[0])
        }
    } else {
        fail("kotone: either CertSHA1 or CertDER is required for ExtDeviceAuthBlock")
    }
    return encodeExtDeviceAuthBody(opts, nonce, digest)
}

private fun encodeExtDeviceAuthBody(opts: ExtDeviceAuthOptions, nonce: ByteArray, digest: ByteArray): ByteArray {
    val mat = if (opts.SessionMaterial != null && opts.SessionMaterial.isNotEmpty()) {
        opts.SessionMaterial
    } else {
        fillRandom(null, extDeviceAuthSessionMaterialLen)
    }
    if (mat.size != extDeviceAuthSessionMaterialLen) {
        fail("kotone: session_material must be $extDeviceAuthSessionMaterialLen bytes, got ${mat.size}")
    }
    val flags = if (opts.Flags == 0L) extDeviceAuthFlags else opts.Flags
    val authType = if (opts.AuthType == 0L) extDeviceAuthType else opts.AuthType
    val out = ByteArray(extDeviceAuthBodyLen)
    nonce.copyInto(out, 0, 0, 16)
    putU32BE(out, 16, flags.toInt())
    putU32BE(out, 20, authType.toInt())
    digest.copyInto(out, 24, 0, 20)
    putU32BE(out, 44, mat.size)
    mat.copyInto(out, 48, 0, 32)
    return out
}

internal fun encodeExtDeviceAuthValue(body: ByteArray, version: Int): ByteArray = encodeExtDeviceAuthValue(body, version.toLong())

/** Encodes an 88-byte ExtDeviceAuthBlock (header + AES-128-CBC body). */
fun encodeExtDeviceAuthBlock(opts: ExtDeviceAuthOptions): ByteArray {
    val bodyPlain: ByteArray
    if (opts.PlaintextBody != null && opts.PlaintextBody.isNotEmpty()) {
        if (opts.PlaintextBody.size != extDeviceAuthBodyLen) {
            fail("kotone: plaintext_body must be $extDeviceAuthBodyLen bytes, got ${opts.PlaintextBody.size}")
        }
        bodyPlain = opts.PlaintextBody
    } else {
        bodyPlain = encodeExtDeviceAuthPlaintext(opts)
    }
    val enc = aesCBCEncrypt(extAuthKey, extAuthIV, bodyPlain)
    return encodeExtDeviceAuthValue(enc, opts.Version)
}

/** Decrypts and parses an 88-byte ExtDeviceAuthBlock. */
fun decodeExtDeviceAuthBlock(raw: ByteArray): DecodedExtDeviceAuth {
    if (raw.size != extDeviceAuthTotalLen) fail("kotone: ExtDeviceAuthBlock must be 88 bytes, got ${raw.size}")
    val ver = u32Long(getU32BE(raw, 0))
    val bodyLen = u32Long(getU32BE(raw, 4))
    if (bodyLen != extDeviceAuthBodyLen.toLong()) fail("kotone: ExtDeviceAuthBlock body length must be 80 bytes, got $bodyLen")
    val plain = aesCBCDecrypt(extAuthKey, extAuthIV, raw.copyOfRange(8, 88))
    return DecodedExtDeviceAuth(
        Version = ver,
        BodyLen = bodyLen,
        Nonce = plain.copyOfRange(0, 16),
        Flags = u32Long(getU32BE(plain, 16)),
        AuthType = u32Long(getU32BE(plain, 20)),
        CertSHA1 = plain.copyOfRange(24, 44),
        SessionMaterialLen = u32Long(getU32BE(plain, 44)),
        SessionMaterial = plain.copyOfRange(48, 80),
        PlaintextBody = plain,
    )
}

/** Fields of a 36-byte compact macOS DeviceIdentity TLLV. */
data class DecodedMacOSDeviceIdentity(
    val Version: Long,
    val Flags: Long,
    val PlatformUUID: ByteArray,
    val PlatformUUIDStr: String,
    val Reserved: LongArray,
    val OSVersion: Long,
)

/** Encodes the 36-byte compact macOS DeviceIdentity TLLV value. */
fun encodeMacOSDeviceIdentityValue(platformUUID: ByteArray, version0: Long, flags: Long, osVersion: Long): ByteArray {
    if (platformUUID.size != 16) fail("kotone: platform_uuid must be 16 bytes, got ${platformUUID.size}")
    val version = if (version0 == 0L) 1L else version0
    val out = ByteArray(macOSDeviceIdentityLen)
    putU32BE(out, 0, version.toInt())
    putU32BE(out, 4, flags.toInt())
    platformUUID.copyInto(out, 8, 0, 16)
    putU32BE(out, 32, osVersion.toInt())
    return out
}

/** Parses a canonical IOPlatformUUID string and encodes it. */
fun encodeMacOSDeviceIdentityFromUUID(ioPlatformUUID: String, version: Long, flags: Long, osVersion: Long): ByteArray {
    val clean = ioPlatformUUID.trim().replace("-", "")
    if (clean.length != 32) fail("kotone: io_platform_uuid must be a valid UUID string")
    val raw = try {
        hexDecode(clean)
    } catch (e: Exception) {
        fail("kotone: io_platform_uuid must be a valid UUID string")
    }
    if (raw.size != 16) fail("kotone: io_platform_uuid must be a valid UUID string")
    return encodeMacOSDeviceIdentityValue(raw, version, flags, osVersion)
}

/** Decodes a 36-byte compact macOS DeviceIdentity TLLV value. */
fun decodeMacOSDeviceIdentityValue(raw: ByteArray): DecodedMacOSDeviceIdentity {
    if (raw.size != macOSDeviceIdentityLen) fail("kotone: device_identity must be 36 bytes, got ${raw.size}")
    val u = raw.copyOfRange(8, 24)
    val hx = hexEncode(u).uppercase()
    val uuidStr = hx.substring(0, 8) + "-" + hx.substring(8, 12) + "-" + hx.substring(12, 16) + "-" +
        hx.substring(16, 20) + "-" + hx.substring(20, 32)
    return DecodedMacOSDeviceIdentity(
        Version = u32Long(getU32BE(raw, 0)),
        Flags = u32Long(getU32BE(raw, 4)),
        PlatformUUID = u,
        PlatformUUIDStr = uuidStr,
        Reserved = longArrayOf(u32Long(getU32BE(raw, 24)), u32Long(getU32BE(raw, 28))),
        OSVersion = u32Long(getU32BE(raw, 32)),
    )
}

/** Encodes a Windows extension context (0xc7c67fdbaf10fb7e) TLLV value. */
fun encodeWindowsExtContextValue(valueU64: Long, magic0: Long, reserved: Long, trailing: ByteArray): ByteArray {
    val magic = if (magic0 == 0L) windowsExtContextMagic else magic0
    val out = ByteArray(20 + trailing.size)
    putU32BE(out, 0, magic.toInt())
    putU32BE(out, 4, reserved.toInt())
    putU64BE(out, 8, valueU64)
    putU32BE(out, 16, trailing.size)
    trailing.copyInto(out, 20)
    return out
}

/** Configures SPC TLLV field alignment matching Kotone 0.2.0 client profiles. */
data class SPCTLLVOptions(
    val SecurityLevel: Long = 0L,
    val SecurityLevelKDL: Long = 0L,
    val CapabilitiesLow: Long = 0L,
    val CapabilitiesHigh: Long = 0L,
    val ProtocolVersionUsed: Long = 0L,
    val ProtocolVersionsSupported: List<Int> = emptyList(),
    val SupportedKeyFormats: List<Long> = emptyList(),
    val DeviceType: Long? = null,
    val DeviceOSVersion: Long = 0L,
    val DeviceClass: Long = 0L,
    val KextDenyListVersion: Long? = null,
    val StreamingIndicator: Long? = null,
    val WindowsExtFlags: Long? = null,
    val WindowsExtContext: ByteArray? = null,
    val ExtDeviceAuth: ByteArray? = null,
    val DeviceIdentity: ByteArray? = null,
    val R2V3: ByteArray? = null,
    val SKR1V3: ByteArray? = null,
    val MacOSPlatformExt: ByteArray? = null,
    val AppleSiliconAttestation: ByteArray? = null,
    val AppleSiliconChipID: ByteArray? = null,
)

/** Returns options aligned with the reference macOS/Main client profile. */
fun referenceClientTLLVOptions(): SPCTLLVOptions = SPCTLLVOptions(
    SecurityLevel = securityLevelMain,
    CapabilitiesLow = capabilitiesMain,
    ProtocolVersionUsed = 1,
    ProtocolVersionsSupported = listOf(1, 2),
    SupportedKeyFormats = defaultSupportedKeyFormats.toList(),
    DeviceType = deviceTypeMac,
    DeviceOSVersion = 0x000F0000L,
    DeviceClass = 1,
)

/** Returns options aligned with the Windows desktop client SPC profile. */
fun windowsClientTLLVOptions(): SPCTLLVOptions = SPCTLLVOptions(
    SecurityLevel = securityLevelMain,
    CapabilitiesLow = capabilitiesMain,
    ProtocolVersionUsed = 1,
    ProtocolVersionsSupported = windowsProtocolVersionsSupported.toList(),
    SupportedKeyFormats = windowsSupportedKeyFormats.toList(),
    DeviceType = deviceTypeWindows,
    DeviceOSVersion = 0,
    DeviceClass = 1,
    WindowsExtFlags = 0L,
)

/** Returns Windows Main/4K options for SPC v3 video requests. */
fun windowsV3VideoTLLVOptions(
    protocolVersionUsed: Long,
    extDeviceAuth: ByteArray?,
    deviceIdentity: ByteArray?,
    r2V3: ByteArray?,
    skR1V3: ByteArray?,
    windowsExtContext: ByteArray?,
): SPCTLLVOptions {
    val pvu = if (protocolVersionUsed == 0L) 2L else protocolVersionUsed
    return windowsClientTLLVOptions().copy(
        ProtocolVersionUsed = pvu,
        ExtDeviceAuth = extDeviceAuth,
        DeviceIdentity = deviceIdentity,
        R2V3 = r2V3,
        SKR1V3 = skR1V3,
        WindowsExtContext = windowsExtContext,
    )
}

/** Returns options aligned with the macOS desktop client SPC profile. */
fun macOSClientTLLVOptions(mainProfile: Boolean): SPCTLLVOptions = SPCTLLVOptions(
    SecurityLevel = if (mainProfile) securityLevelMain else securityLevelBaseline,
    CapabilitiesLow = if (mainProfile) capabilitiesMain else capabilitiesBaseline,
    ProtocolVersionUsed = 1,
    ProtocolVersionsSupported = macOSProtocolVersionsSupported.toList(),
    SupportedKeyFormats = defaultSupportedKeyFormats.toList(),
    DeviceType = deviceTypeMac,
    DeviceOSVersion = 0x001A0703L,
    DeviceClass = 1,
    KextDenyListVersion = 0L,
)

/** Returns Baseline options matching legacy SPC v2 defaults. */
fun baselineTLLVOptions(): SPCTLLVOptions = SPCTLLVOptions(
    SecurityLevel = securityLevelBaseline,
    CapabilitiesLow = capabilitiesBaseline,
    ProtocolVersionUsed = 1,
    ProtocolVersionsSupported = listOf(1),
)

data class TllvPair(val tag: Long, val value: ByteArray)

data class SPCTLLVPlan(
    val overrides: Map<Long, ByteArray>,
    val insertions: Map<Long, List<TllvPair>>,
    val overrideOrder: List<Long>,
)

fun SPCTLLVOptions.toOverridesAndInsertions(): SPCTLLVPlan {
    if (ProtocolVersionUsed == 0L) fail("kotone: protocol_version_used must be positive")
    if (ProtocolVersionsSupported.isEmpty()) fail("kotone: protocol_versions_supported must not be empty")

    val secBuf = ByteArray(20)
    putU32BE(secBuf, 0, 1)
    putU64BE(secBuf, 8, SecurityLevel)
    putU32BE(secBuf, 16, SecurityLevelKDL.toInt())

    val capBuf = ByteArray(16)
    putU64BE(capBuf, 0, CapabilitiesHigh)
    putU64BE(capBuf, 8, CapabilitiesLow)

    val pvuBuf = ByteArray(4)
    putU32BE(pvuBuf, 0, ProtocolVersionUsed.toInt())

    val pvsBuf = ByteArray(4 * ProtocolVersionsSupported.size)
    for (i in ProtocolVersionsSupported.indices) {
        putU32BE(pvsBuf, i * 4, ProtocolVersionsSupported[i])
    }

    val overrides = HashMap<Long, ByteArray>()
    val overrideOrder = ArrayList<Long>()
    overrides[TagSecurityLevelReport] = secBuf
    overrides[TagClientCapabilities] = capBuf
    overrides[TagProtocolVersionUsed] = pvuBuf
    overrides[TagProtocolVersionsSupported] = pvsBuf
    overrideOrder.addAll(listOf(TagSecurityLevelReport, TagClientCapabilities, TagProtocolVersionUsed, TagProtocolVersionsSupported))
    if (DeviceType != null) {
        val devBuf = ByteArray(16)
        putU64BE(devBuf, 0, DeviceType)
        putU32BE(devBuf, 8, DeviceOSVersion.toInt())
        putU32BE(devBuf, 12, DeviceClass.toInt())
        overrides[TagDeviceInfo] = devBuf
        overrideOrder.add(TagDeviceInfo)
    }
    if (StreamingIndicator != null) {
        val siBuf = ByteArray(8)
        putU64BE(siBuf, 0, StreamingIndicator)
        overrides[TagStreamingIndicator] = siBuf
        overrideOrder.add(TagStreamingIndicator)
    }
    if (ExtDeviceAuth != null) {
        if (ExtDeviceAuth.isEmpty()) fail("kotone: ext_device_auth must not be empty when configured")
        overrides[TagExtDeviceAuthBlock] = ExtDeviceAuth.copyOf()
        overrideOrder.add(TagExtDeviceAuthBlock)
    }

    val insertions = HashMap<Long, MutableList<TllvPair>>()
    fun insert(anchor: Long, pair: TllvPair) {
        insertions.getOrPut(anchor) { ArrayList() }.add(pair)
    }

    if (SupportedKeyFormats.isNotEmpty()) {
        val skf = ByteArray(12 + 8 * SupportedKeyFormats.size)
        putU32BE(skf, 0, 1)
        putU32BE(skf, 8, SupportedKeyFormats.size)
        for (i in SupportedKeyFormats.indices) {
            putU64BE(skf, 12 + i * 8, SupportedKeyFormats[i])
        }
        insert(TagSecurityLevelReport, TllvPair(tagSupportedKeyFormats, skf))
    }
    if (WindowsExtContext != null) {
        if (WindowsExtContext.isEmpty()) fail("kotone: windows_ext_context must not be empty when configured")
        insert(TagOfflineSync, TllvPair(tagWindowsExtContext, WindowsExtContext))
    }
    if (DeviceIdentity != null) {
        if (DeviceIdentity.isEmpty()) fail("kotone: device_identity must not be empty when configured")
        insert(TagDeviceInfo, TllvPair(tagDeviceIdentity, DeviceIdentity))
    }
    if (KextDenyListVersion != null) {
        val b = ByteArray(4).also { putU32BE(it, 0, KextDenyListVersion.toInt()) }
        insert(TagDeviceInfo, TllvPair(tagKextDenyList, b))
    }
    if (WindowsExtFlags != null) {
        val b = ByteArray(4).also { putU32BE(it, 0, WindowsExtFlags.toInt()) }
        insert(TagDeviceInfo, TllvPair(tagWindowsExtFlags, b))
    }
    if (MacOSPlatformExt != null) {
        if (MacOSPlatformExt.size != macOSPlatformExtLen) fail("kotone: macos_platform_ext must be $macOSPlatformExtLen bytes")
        insert(TagDeviceInfo, TllvPair(tagMacOSPlatformExt, MacOSPlatformExt))
    }
    if (AppleSiliconAttestation != null) {
        if (AppleSiliconAttestation.isEmpty()) fail("kotone: apple_silicon_attestation must not be empty when configured")
        insert(TagDeviceInfo, TllvPair(tagAppleSiliconAttestation, AppleSiliconAttestation))
    }
    if (AppleSiliconChipID != null) {
        if (AppleSiliconChipID.size != appleSiliconChipIDLen) fail("kotone: apple_silicon_chip_id must be $appleSiliconChipIDLen bytes")
        insert(TagDeviceInfo, TllvPair(tagAppleSiliconChipID, AppleSiliconChipID))
    }
    if (R2V3 != null) {
        if (R2V3.isEmpty() || R2V3.size > r2v3MaxLen) fail("kotone: r2_v3 length must be 1..$r2v3MaxLen bytes")
        insert(TagR2, TllvPair(tagR2V3, R2V3))
    }
    if (SKR1V3 != null) {
        if (SKR1V3.isEmpty() || SKR1V3.size > skr1v3MaxLen) fail("kotone: sk_r1_v3 length must be 1..$skr1v3MaxLen bytes")
        insert(TagR2, TllvPair(tagSKR1V3, SKR1V3))
    }
    return SPCTLLVPlan(overrides, insertions, overrideOrder)
}

/** Rewrites a plaintext TLLV stream by applying opts overrides and insertions. */
fun transformTLLVStream(plaintextTLLV: ByteArray, opts: SPCTLLVOptions, rng: FairPlayRandom? = null): ByteArray {
    val r = rng ?: SecureRandomSource
    val blocks = parseTLLVStream(plaintextTLLV)
    val plan = opts.toOverridesAndInsertions()
    val overrides = plan.overrides
    val insertions = plan.insertions

    fun packWithMin(tag: Long, value: ByteArray, minTotal: Int): ByteArray {
        var total = align16Min(value.size)
        if (minTotal > total) total = minTotal
        if (total % 16 != 0) total = align16Min(total)
        return packTLLV(tag, value, total, r)
    }

    val out = AmByteArrayOutputStream()
    val seen = HashSet<Long>(blocks.size + overrides.size)
    for (b in blocks) {
        seen.add(b.Tag)
        val ov = overrides[b.Tag]
        if (ov != null) {
            out.write(packWithMin(b.Tag, ov, b.Total))
        } else {
            val hdr = ByteArray(16)
            putU64BE(hdr, 0, b.Tag)
            putU32BE(hdr, 8, b.Total)
            putU32BE(hdr, 12, b.VLen)
            out.write(hdr)
            out.write(b.Value)
            out.write(b.Pad)
        }
        for (ins in insertions[b.Tag] ?: emptyList()) {
            if (!seen.contains(ins.tag)) {
                out.write(packWithMin(ins.tag, ins.value, 0))
                seen.add(ins.tag)
            }
        }
    }
    for (tag in plan.overrideOrder) {
        if (!seen.contains(tag)) {
            out.write(packWithMin(tag, overrides.getValue(tag), 0))
            seen.add(tag)
        }
    }
    for (anchor in listOf(TagSecurityLevelReport, TagOfflineSync, TagDeviceInfo, TagR2)) {
        for (ins in insertions[anchor] ?: emptyList()) {
            if (!seen.contains(ins.tag)) {
                out.write(packWithMin(ins.tag, ins.value, 0))
                seen.add(ins.tag)
            }
        }
    }
    return out.toByteArray()
}

/** Builds an SPC v3 video container message aligned with Windows Main/4K client options. */
fun buildSPCV3Video(req: SPCRequest): SPCArtifact {
    val withOptions = if (req.TLLVOptions == null) {
        req.copy(TLLVOptions = windowsV3VideoTLLVOptions(2, null, null, null, null, null))
    } else {
        req
    }
    return BuildSPC(withOptions.copy(ContainerVersion = spcv3Version))
}

/** One parsed TLLV entry returned by [inspectSPC]. */
data class InspectedTLLV(
    val Index: Int,
    val Offset: Int,
    val Tag: Long,
    val TagHex: String,
    val Name: String,
    val IsSemantic: Boolean,
    val Total: Int,
    val VLen: Int,
    val Value: ByteArray,
    val ValueHex: String,
)

/** Summary of an inspected SPC v2 or v3 container and its optional decrypted TLLV blocks. */
data class SPCInspection(
    val Valid: Boolean,
    val Version: Long,
    val TotalLen: Int,
    val PayloadLen: Int,
    val Decrypted: Boolean,
    val DataIV: ByteArray?,
    val CertHash: ByteArray?,
    val Blocks: List<InspectedTLLV> = emptyList(),
)

/** Parses an SPC v2 or v3 message and optionally decrypts its TLLV blocks. */
fun inspectSPC(
    spcBytes: ByteArray,
    expectedCertDER: ByteArray? = null,
    spck: ByteArray? = null,
    privKey: AmRsaPrivateKey? = null,
): SPCInspection {
    if (spcBytes.size < 4) fail("kotone: SPC buffer too short")
    val ver = getU32BE(spcBytes, 0)
    val valid: Boolean
    val payloadLen: Int
    val dataIV: ByteArray?
    val certHash: ByteArray?
    val plain: ByteArray?
    if (ver == spcv3Version) {
        val p = parseSPCV3Container(spcBytes, expectedCertDER, spck, privKey)
        valid = p.Valid
        payloadLen = p.PayloadLength.toInt()
        dataIV = p.DataIV
        certHash = p.CertHash256
        plain = p.PlaintextTLLV
    } else {
        val p = parseSPCContainer(spcBytes, expectedCertDER, spck, privKey)
        valid = true
        payloadLen = p.PayloadLen.toInt()
        dataIV = p.DataIV
        certHash = p.CertHash
        plain = p.PlaintextTLLV
    }
    var blocks: List<InspectedTLLV> = emptyList()
    if (plain != null && plain.isNotEmpty()) {
        blocks = parseTLLVStream(plain).map { b ->
            InspectedTLLV(
                Index = b.Index,
                Offset = b.Offset,
                Tag = b.Tag,
                TagHex = "0x${amHex(b.Tag, 16)}",
                Name = b.Name,
                IsSemantic = b.IsSemantic,
                Total = b.Total,
                VLen = b.VLen,
                Value = b.Value,
                ValueHex = hexEncode(b.Value),
            )
        }
    }
    return SPCInspection(
        Valid = valid,
        Version = u32Long(ver),
        TotalLen = spcBytes.size,
        PayloadLen = payloadLen,
        Decrypted = plain != null && plain.isNotEmpty(),
        DataIV = dataIV,
        CertHash = certHash,
        Blocks = blocks,
    )
}
