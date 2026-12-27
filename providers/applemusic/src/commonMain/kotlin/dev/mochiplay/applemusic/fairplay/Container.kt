package dev.mochiplay.applemusic.fairplay

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmRsaPrivateKey
import dev.mochiplay.applemusic.internal.crypto.AmRsaPublicKey
import dev.mochiplay.applemusic.internal.crypto.AmX509Certificate
import dev.mochiplay.applemusic.internal.crypto.amParseX509Certificate
import dev.mochiplay.applemusic.internal.crypto.amRsaOaepDecrypt
import dev.mochiplay.applemusic.internal.crypto.amRsaOaepEncrypt

const val SPCv2Version: Int = 2
const val SPCv2Reserved: Int = 0
const val SPCv2HeaderLen: Int = 304

internal const val lenDataIV = 16
internal const val lenSPCK = 16
internal const val lenWrappedKey = 256
internal const val lenCertHash = 20

/** Holds the selected RSA-2048 leaf certificate from an FPS bundle. */
class LeafCertInfo(
    val Index: Int,
    val Offset: Int,
    val DER: ByteArray,
    val SHA1: ByteArray,
    val Cert: AmX509Certificate,
    val PublicKey: AmRsaPublicKey,
)

/** Splits one or more concatenated X.509 DER certificates. */
fun splitDERCerts(bundle: ByteArray): Pair<List<ByteArray>, List<Int>> {
    if (bundle.isEmpty()) fail("kotone: empty certificate buffer")
    val certs = ArrayList<ByteArray>()
    val offsets = ArrayList<Int>()
    var off = 0
    val total = bundle.size
    while (off < total) {
        if (off + 2 > total || u8(bundle[off]) != 0x30) {
            fail("kotone: expected ASN.1 SEQUENCE (0x30) at offset $off")
        }
        val lenByte = u8(bundle[off + 1])
        val elemLen: Int
        if (lenByte and 0x80 != 0) {
            val numOctets = lenByte and 0x7F
            if (numOctets == 0 || numOctets > 4 || off + 2 + numOctets > total) {
                fail("kotone: invalid DER length at offset $off")
            }
            var bodyLen = 0
            for (i in 0 until numOctets) {
                bodyLen = (bodyLen shl 8) or u8(bundle[off + 2 + i])
            }
            elemLen = 2 + numOctets + bodyLen
        } else {
            elemLen = 2 + lenByte
        }
        if (elemLen <= 2 || elemLen < 0 || off + elemLen > total) {
            fail("kotone: DER certificate at offset $off extends beyond buffer")
        }
        certs.add(bundle.copyOfRange(off, off + elemLen))
        offsets.add(off)
        off += elemLen
    }
    return Pair(certs, offsets)
}

/** Selects the RSA-2048 leaf certificate from a single DER or concatenated bundle. */
fun SelectLeafCert(bundle: ByteArray): LeafCertInfo {
    val (raws, offsets) = splitDERCerts(bundle)
    var chosen: LeafCertInfo? = null
    for (i in raws.indices) {
        val raw = raws[i]
        val cert: AmX509Certificate = try {
            amParseX509Certificate(raw)
        } catch (e: Exception) {
            throw IllegalArgumentException("kotone: parse X.509 cert[$i]: ${e.message}", e)
        }
        val pub = cert.publicKey
        if (pub == null || pub.bitLength != 2048) continue
        chosen = LeafCertInfo(
            Index = i,
            Offset = offsets[i],
            DER = raw.copyOf(),
            SHA1 = sha1(raw),
            Cert = cert,
            PublicKey = pub,
        )
    }
    return chosen ?: fail("kotone: no RSA-2048 leaf certificate found in bundle")
}

internal fun rsaEncryptOaepSha256(publicKey: AmRsaPublicKey, message: ByteArray): ByteArray =
    amRsaOaepEncrypt(publicKey, message, AmCrypto::sha256, 32)

internal fun rsaDecryptOaepSha256(privateKey: AmRsaPrivateKey, ciphertext: ByteArray): ByteArray =
    amRsaOaepDecrypt(privateKey, ciphertext, AmCrypto::sha256, 32)

/** Wraps a 16-byte-aligned plaintext TLLV stream into an SPC v2 message. */
fun buildSPCContainer(
    tllvBytes: ByteArray,
    certDER: ByteArray,
    spckIn: ByteArray? = null,
    dataIVIn: ByteArray? = null,
): ByteArray {
    if (tllvBytes.isEmpty() || tllvBytes.size % 16 != 0) {
        fail("kotone: tllv length ${tllvBytes.size} must be positive multiple of 16")
    }
    val spck = spckIn ?: fillRandom(null, lenSPCK)
    val dataIV = dataIVIn ?: fillRandom(null, lenDataIV)
    if (spck.size != lenSPCK || dataIV.size != lenDataIV) {
        fail("kotone: spck and dataIV must be 16 bytes each")
    }
    val leaf = SelectLeafCert(certDER)
    val wrappedKey = try {
        rsaEncryptOaepSha256(leaf.PublicKey, spck)
    } catch (e: Exception) {
        throw IllegalArgumentException("kotone: RSA-OAEP wrap SPCK: ${e.message}", e)
    }
    if (wrappedKey.size != lenWrappedKey) fail("kotone: unexpected wrappedKey length ${wrappedKey.size}")
    val payload = aesCBCEncrypt(spck, dataIV, tllvBytes)
    val out = ByteArray(SPCv2HeaderLen + payload.size)
    putU32BE(out, 0x00, SPCv2Version)
    putU32BE(out, 0x04, SPCv2Reserved)
    dataIV.copyInto(out, 0x08, 0, lenDataIV)
    wrappedKey.copyInto(out, 0x18, 0, lenWrappedKey)
    leaf.SHA1.copyInto(out, 0x118, 0, lenCertHash)
    putU32BE(out, 0x12C, payload.size)
    payload.copyInto(out, 0x130)
    return out
}

/** Holds the validated fields of a parsed SPC v2 message. */
class ParsedSPCContainer(
    val Version: Int,
    val Reserved: Int,
    val DataIV: ByteArray,
    val WrappedKey: ByteArray,
    val CertHash: ByteArray,
    val PayloadLen: Long,
    val Payload: ByteArray,
    val UnwrappedSPCK: ByteArray?,
    val PlaintextTLLV: ByteArray?,
)

/** Parses and validates an SPC v2 container. */
fun parseSPCContainer(
    data: ByteArray,
    expectedCertDER: ByteArray?,
    spck: ByteArray?,
    privKey: AmRsaPrivateKey?,
): ParsedSPCContainer {
    if (data.size < SPCv2HeaderLen) fail("kotone: SPC buffer too short (${data.size} < $SPCv2HeaderLen)")
    val version = getU32BE(data, 0x00)
    val reserved = getU32BE(data, 0x04)
    val dataIV = data.copyOfRange(0x08, 0x18)
    val wrappedKey = data.copyOfRange(0x18, 0x118)
    val certHash = data.copyOfRange(0x118, 0x12C)
    val payloadLen = getU32BE(data, 0x12C).toLong() and 0xFFFFFFFFL
    val payload = data.copyOfRange(0x130, data.size)

    if (version != SPCv2Version) fail("kotone: unsupported SPC version $version")
    if (reserved != SPCv2Reserved) fail("kotone: non-zero SPC reserved field $reserved")
    if (payloadLen == 0L || payloadLen % 16L != 0L) fail("kotone: invalid SPC payload length $payloadLen")
    if (payloadLen != payload.size.toLong()) fail("kotone: SPC payload length mismatch ($payloadLen != ${payload.size})")
    if (expectedCertDER != null && expectedCertDER.isNotEmpty()) {
        val leaf = SelectLeafCert(expectedCertDER)
        if (!certHash.contentEquals(leaf.SHA1)) fail("kotone: SPC certHash does not match leaf certificate")
    }

    var unwrapped: ByteArray? = null
    if (privKey != null) {
        val dec = try {
            rsaDecryptOaepSha256(privKey, wrappedKey)
        } catch (e: Exception) {
            throw IllegalArgumentException("kotone: RSA-OAEP unwrap SPCK: ${e.message}", e)
        }
        if (dec.size != lenSPCK) fail("kotone: unwrapped SPCK length ${dec.size} != 16")
        if (spck != null && spck.isNotEmpty() && !dec.contentEquals(spck)) fail("kotone: unwrapped SPCK mismatch")
        unwrapped = dec
    }

    val decryptKey = unwrapped ?: spck
    var plain: ByteArray? = null
    if (decryptKey != null && decryptKey.isNotEmpty()) {
        plain = aesCBCDecrypt(decryptKey, dataIV, payload)
    }

    return ParsedSPCContainer(
        Version = version,
        Reserved = reserved,
        DataIV = dataIV,
        WrappedKey = wrappedKey,
        CertHash = certHash,
        PayloadLen = payloadLen,
        Payload = payload,
        UnwrappedSPCK = unwrapped,
        PlaintextTLLV = plain,
    )
}
