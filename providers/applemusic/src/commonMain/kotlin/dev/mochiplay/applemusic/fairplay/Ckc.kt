package dev.mochiplay.applemusic.fairplay

import dev.mochiplay.applemusic.internal.platform.amHex

// FairPlay Streaming CKC parsing and unwrapping, port of ckc.go.

val CKCTagR1: Long = 0xEA74C4645D5EFEE9uL.toLong()
const val CKCTagEncryptedCK: Long = 0x58B38165AF0E3D5A
val ckcTagExtendedCK: Long = 0x657F8B8DA628EF83uL.toLong()
const val ckcTagSessionKeyVersionUsed: Long = 0x42CA089E8E9FA924
const val CKCTagDurationCK: Long = 0x47ACF6A418CD091A
const val CKCTagHDCP: Long = 0x2E52F1530D8DDB4A
const val ckcTagSecurityLevelRequired: Long = 0x644CB1DAC0313250
const val ckcTagOfflineKey: Long = 0x6375D9727060218C

const val sessionKeyGeneric: Long = 0x182B0BB9F37383D1
const val sessionKeyVideo: Long = 0x02A69D25F4B94C7C

val hdcpNotRequired: Long = 0xEF72894CA7895B78uL.toLong()
const val hdcpType0: Long = 0x40791AC78BD5C571
const val hdcpType1: Long = 0x285A0863BBA8E1D3

const val extendedCKPrimaryLen: Long = 0x20
const val extendedCKHeaderLen = 32
const val ckcHeaderLen = 28
const val ckcSlabHeaderLen = 16

private val ckcSlabNames: Map<Long, String> = mapOf(
    CKCTagR1 to "R1",
    CKCTagEncryptedCK to "EncryptedCK",
    ckcTagExtendedCK to "ExtendedCK",
    ckcTagSessionKeyVersionUsed to "SessionKeyVersionUsed",
    CKCTagDurationCK to "DurationCK",
    CKCTagHDCP to "HDCPEnforcement",
    ckcTagSecurityLevelRequired to "SecurityLevelRequired",
    ckcTagOfflineKey to "OfflineKey",
)

private val sessionKeyNames: Map<Long, String> = mapOf(
    sessionKeyGeneric to "generic",
    sessionKeyVideo to "video",
)

private val hdcpNames: Map<Long, String> = mapOf(
    hdcpNotRequired to "none",
    hdcpType0 to "type-0",
    hdcpType1 to "type-1",
)

private val securityLevelNames: Map<Long, String> = mapOf(
    securityLevelAudio to "audio",
    securityLevelBaseline to "baseline",
    securityLevelMain to "main",
)

/** A parsed FairPlay Streaming CKC response container. */
data class CKCMessage(
    val Version: Long,
    val Reserved: Long,
    val IV: ByteArray,
    val Payload: ByteArray,
)

/** One TLV block inside a decrypted CKC payload. */
data class CKCSlab(
    val Tag: Long,
    val Value: ByteArray,
    val Total: Long,
) {
    /** Returns the known symbolic slab name for this tag, or its hex representation. */
    fun Name(): String = ckcSlabNames[Tag] ?: "0x${amHex(Tag)}"
}

/** A parsed SessionKeyVersionUsed CKC TLV block. */
data class SessionKeyVersionInfo(
    val Version: Long,
    val Reserved: Long,
    val Value: Long,
) {
    /** Returns the symbolic session key kind ("generic", "video", or hex). */
    fun Kind(): String = sessionKeyNames[Value] ?: "0x${amHex(Value)}"
}

/** A parsed extended video content-key TLV (0x657f8b8da628ef83). */
data class ExtendedCKPayload(
    val PrimaryLen: Long,
    val ExtendedLen: Long,
    val ContentIV: ByteArray,
    val WrappedKey: ByteArray,
    val HeaderVersion: Long,
    val HeaderMagic: Long,
    val HeaderExtra: ByteArray,
    val ExtendedBlob: ByteArray,
)

/** Structured policy and key-format metadata parsed from CKC slabs. */
data class CKCMetadata(
    val KeyFormatTag: Long,
    val SessionKeyVersion: SessionKeyVersionInfo?,
    val HDCPLevel: String,
    val SecurityLevelRequired: String,
    val ExtendedCK: ExtendedCKPayload?,
)

/** The unwrapped AES-128 content key and IV from a CKC. */
data class CKCKey(
    val Key: ByteArray,
    val IV: ByteArray,
    val R1: ByteArray,
    val Slabs: List<CKCSlab>,
)

/** Parses a 16-byte SessionKeyVersionUsed CKC TLV value. */
fun ParseSessionKeyVersion(value: ByteArray): SessionKeyVersionInfo {
    if (value.size != 16) fail("kotone: SessionKeyVersionUsed must be 16 bytes, got ${value.size}")
    return SessionKeyVersionInfo(
        Version = u32Long(getU32BE(value, 0)),
        Reserved = u32Long(getU32BE(value, 4)),
        Value = getU64BE(value, 8),
    )
}

private fun parseSessionKeyVersion(value: ByteArray): SessionKeyVersionInfo = ParseSessionKeyVersion(value)

/** Parses an extended video content-key TLV (typically 520 bytes). */
fun ParseExtendedCK(value: ByteArray): ExtendedCKPayload {
    val minLen = 8 + extendedCKPrimaryLen + extendedCKHeaderLen
    if (value.size < minLen) fail("kotone: ExtendedCK block is truncated (${value.size} < $minLen)")
    val primaryLen = u32Long(getU32BE(value, 0))
    val extendedLen = u32Long(getU32BE(value, 4))
    if (primaryLen != extendedCKPrimaryLen) {
        fail("kotone: ExtendedCK primary block length must be 32 bytes, got $primaryLen")
    }
    val expectedLen = 8L + primaryLen + extendedCKHeaderLen + extendedLen
    if (value.size.toLong() != expectedLen) {
        fail("kotone: ExtendedCK length mismatch (declared=$expectedLen actual=${value.size} primary=$primaryLen extended=$extendedLen)")
    }
    val extLenInt = extendedLen.toInt()
    return ExtendedCKPayload(
        PrimaryLen = primaryLen,
        ExtendedLen = extendedLen,
        ContentIV = value.copyOfRange(8, 24),
        WrappedKey = value.copyOfRange(24, 40),
        HeaderVersion = u32Long(getU32BE(value, 40)),
        HeaderMagic = u32Long(getU32BE(value, 44)),
        HeaderExtra = value.copyOfRange(48, 72),
        ExtendedBlob = value.copyOfRange(72, 72 + extLenInt),
    )
}

private fun parseExtendedCK(value: ByteArray): ExtendedCKPayload = ParseExtendedCK(value)

/** Extracts key-format, session-key, HDCP, and security-level metadata from CKC slabs. */
fun InspectCKCSlabs(slabs: List<CKCSlab>): CKCMetadata {
    val byTag = HashMap<Long, CKCSlab>(slabs.size)
    for (s in slabs) byTag[s.Tag] = s
    var keyFormatTag = 0L
    var extended: ExtendedCKPayload? = null
    if (CKCTagEncryptedCK in byTag) {
        keyFormatTag = CKCTagEncryptedCK
    } else if (ckcTagExtendedCK in byTag) {
        keyFormatTag = ckcTagExtendedCK
        extended = parseExtendedCK(byTag.getValue(ckcTagExtendedCK).Value)
    }
    var skVer: SessionKeyVersionInfo? = null
    byTag[ckcTagSessionKeyVersionUsed]?.let { skVer = parseSessionKeyVersion(it.Value) }
    var hdcpLevel = ""
    byTag[CKCTagHDCP]?.let { slab ->
        if (slab.Value.size == 16) {
            val hdcpVal = getU64BE(slab.Value, 0)
            hdcpLevel = hdcpNames[hdcpVal] ?: "0x${amHex(hdcpVal)}"
        }
    }
    var secRequired = ""
    byTag[ckcTagSecurityLevelRequired]?.let { slab ->
        if (slab.Value.size == 16) {
            val secVal = getU64BE(slab.Value, 8)
            secRequired = securityLevelNames[secVal] ?: "0x${amHex(secVal)}"
        }
    }
    return CKCMetadata(
        KeyFormatTag = keyFormatTag,
        SessionKeyVersion = skVer,
        HDCPLevel = hdcpLevel,
        SecurityLevelRequired = secRequired,
        ExtendedCK = extended,
    )
}

internal fun inspectCKCSlabs(slabs: List<CKCSlab>): CKCMetadata = InspectCKCSlabs(slabs)

/** Parses a raw CKC binary message. */
fun ParseCKC(data: ByteArray): CKCMessage {
    if (data.size < ckcHeaderLen) fail("kotone: CKC shorter than header (${data.size} < $ckcHeaderLen)")
    val version = u32Long(getU32BE(data, 0))
    val reserved = u32Long(getU32BE(data, 4))
    val iv = data.copyOfRange(8, 24)
    val payloadLen = u32Long(getU32BE(data, 24))
    if (payloadLen % 16L != 0L) fail("kotone: CKC payload length $payloadLen not 16-byte aligned")
    if (ckcHeaderLen + payloadLen != data.size.toLong()) {
        fail("kotone: CKC declared ${ckcHeaderLen + payloadLen} bytes, got ${data.size}")
    }
    return CKCMessage(
        Version = version,
        Reserved = reserved,
        IV = iv,
        Payload = data.copyOfRange(ckcHeaderLen, data.size),
    )
}

internal fun parseCKC(data: ByteArray): CKCMessage = ParseCKC(data)

/** Parses a decrypted CKC TLV stream. */
fun parseCKCSlabs(buf: ByteArray): List<CKCSlab> {
    val slabs = ArrayList<CKCSlab>()
    var off = 0
    while (off < buf.size) {
        if (buf.size - off < ckcSlabHeaderLen) fail("kotone: truncated CKC TLV header at offset $off")
        val tag = getU64BE(buf, off)
        val total = u32Long(getU32BE(buf, off + 8))
        val vlen = u32Long(getU32BE(buf, off + 12))
        if (total % 16L != 0L) fail("kotone: CKC TLV ${u64Hex16(tag)} total $total not 16-byte aligned")
        if (vlen > total) fail("kotone: CKC TLV ${u64Hex16(tag)} vlen $vlen > total $total")
        val endL = off.toLong() + ckcSlabHeaderLen + total
        if (endL > buf.size.toLong()) fail("kotone: CKC TLV ${u64Hex16(tag)} overruns buffer at offset $off")
        val end = endL.toInt()
        slabs.add(
            CKCSlab(
                Tag = tag,
                Value = buf.copyOfRange(off + ckcSlabHeaderLen, off + ckcSlabHeaderLen + vlen.toInt()),
                Total = total,
            ),
        )
        off = end
    }
    return slabs
}

/** Computes AES-128-ECB(SHA1(R1)[:16], antiReplaySeed). */
fun ckcWrapKey(r1: ByteArray, antiReplaySeed: ByteArray): ByteArray {
    if (antiReplaySeed.size != 16) fail("kotone: anti-replay seed must be 16 bytes, got ${antiReplaySeed.size}")
    if (r1.isEmpty()) fail("kotone: R1 is empty")
    val sum = sha1(r1)
    return aesECBEncrypt(sum.copyOfRange(0, 16), antiReplaySeed)
}

/** Decrypts msg's payload with the anti-replay wrap key, verifies the R1 echo, and parses its TLV slabs. */
fun decryptCKCSlabs(msg: CKCMessage?, r1: ByteArray, antiReplaySeed: ByteArray): List<CKCSlab> {
    if (msg == null) fail("kotone: nil CKC message")
    val wrapKey = ckcWrapKey(r1, antiReplaySeed)
    val plain = aesCBCDecrypt(wrapKey, msg.IV, msg.Payload)
    val slabs = parseCKCSlabs(plain)
    for (s in slabs) {
        if (s.Tag == CKCTagR1 && !s.Value.contentEquals(r1)) {
            fail("kotone: CKC R1 does not echo the SPC R1")
        }
    }
    return slabs
}

data class UnwrapCKCExtendedResult(
    val ExtendedCK: ExtendedCKPayload,
    val Metadata: CKCMetadata,
    val Slabs: List<CKCSlab>,
)

/** Decrypts a CKC message and parses its extended video key block and metadata. */
fun UnwrapCKCExtended(msg: CKCMessage, r1: ByteArray, antiReplaySeed: ByteArray): UnwrapCKCExtendedResult {
    val slabs = decryptCKCSlabs(msg, r1, antiReplaySeed)
    val meta = inspectCKCSlabs(slabs)
    val ext = meta.ExtendedCK ?: fail("kotone: CKC has no ExtendedCK (0x657f8b8da628ef83) block")
    return UnwrapCKCExtendedResult(ext, meta, slabs)
}

internal fun unwrapCKCExtended(msg: CKCMessage, r1: ByteArray, antiReplaySeed: ByteArray): UnwrapCKCExtendedResult =
    UnwrapCKCExtended(msg, r1, antiReplaySeed)

/**
 * Decrypts a CKC message using the SPC session materials (r1, antiReplaySeed, sk)
 * and unwraps the v1 EncryptedCK content key.
 */
fun UnwrapCKC(msg: CKCMessage, r1: ByteArray, antiReplaySeed: ByteArray, sk: ByteArray): CKCKey {
    if (sk.size != 16) fail("kotone: session key must be 16 bytes, got ${sk.size}")
    val slabs = decryptCKCSlabs(msg, r1, antiReplaySeed)
    val byTag = HashMap<Long, CKCSlab>(slabs.size)
    for (s in slabs) byTag[s.Tag] = s
    val encSlab = byTag[CKCTagEncryptedCK]
    if (encSlab == null) {
        if (ckcTagExtendedCK in byTag) {
            val meta = try {
                inspectCKCSlabs(slabs)
            } catch (_: Exception) {
                null
            }
            if (meta != null && meta.ExtendedCK != null) {
                val skKind = meta.SessionKeyVersion?.Kind() ?: ""
                fail(
                    "kotone: CKC uses extended video key format (0x${amHex(ckcTagExtendedCK)}) instead of v1 EncryptedCK " +
                        "(sessionKey=$skKind hdcp=${meta.HDCPLevel} securityLevel=${meta.SecurityLevelRequired} " +
                        "primaryLen=${meta.ExtendedCK.PrimaryLen} extendedLen=${meta.ExtendedCK.ExtendedLen} " +
                        "headerMagic=0x${amHex(meta.ExtendedCK.HeaderMagic)} contentIV=${hexEncode(meta.ExtendedCK.ContentIV)})",
                )
            }
            fail("kotone: CKC uses extended video key format (0x${amHex(ckcTagExtendedCK)}) instead of v1 EncryptedCK")
        }
        fail("kotone: CKC has no EncryptedCK block")
    }
    if (encSlab.Value.size != 32) fail("kotone: EncryptedCK must be 32 bytes, got ${encSlab.Value.size}")
    val contentIV = encSlab.Value.copyOfRange(0, 16)
    val contentKey = aesECBDecrypt(sk, encSlab.Value.copyOfRange(16, 32))
    return CKCKey(Key = contentKey, IV = contentIV, R1 = r1.copyOf(), Slabs = slabs)
}

private fun decryptExtendedBlobPayload(ext: ExtendedCKPayload?, sessionKey: ByteArray): ByteArray {
    val prefix = "fairplay: invalid ExtendedCK payload"
    if (ext == null) {
        throw FairPlayError(FairPlayErrorKind.EXTENDED_CK_PAYLOAD, "$prefix: missing ExtendedCK block")
    }
    if (sessionKey.size != 16) {
        throw FairPlayError(FairPlayErrorKind.EXTENDED_CK_PAYLOAD, "$prefix: session key must be 16 bytes, got ${sessionKey.size}")
    }
    if (ext.WrappedKey.size != 16) {
        throw FairPlayError(
            FairPlayErrorKind.EXTENDED_CK_PAYLOAD,
            "$prefix: ExtendedCK wrapped key (CBC IV) must be 16 bytes, got ${ext.WrappedKey.size}",
        )
    }
    if (ext.ExtendedBlob.isEmpty() || ext.ExtendedBlob.size % 16 != 0) {
        throw FairPlayError(
            FairPlayErrorKind.EXTENDED_CK_PAYLOAD,
            "$prefix: ExtendedCK extended blob must be 16-byte aligned, got ${ext.ExtendedBlob.size}",
        )
    }
    return try {
        aesCBCDecrypt(sessionKey, ext.WrappedKey, ext.ExtendedBlob)
    } catch (e: Exception) {
        throw FairPlayError(FairPlayErrorKind.EXTENDED_CK_PAYLOAD, "$prefix: ${e.message}", e)
    }
}

data class UnwrapCKCVideoResult(
    val Key: CKCKey,
    val Payload: ByteArray,
)

/**
 * Decrypts a CKC message carrying an ExtendedCK block, decrypts its payload
 * with the SPC session key, and derives the 16-byte HLS video AES content key.
 *
 * Messages without an ExtendedCK block throw [FairPlayError] with
 * [FairPlayErrorKind.NO_EXTENDED_CK] (the Go `ErrNoExtendedCK` sentinel).
 */
fun UnwrapCKCVideo(msg: CKCMessage, r1: ByteArray, antiReplaySeed: ByteArray, sk: ByteArray): UnwrapCKCVideoResult {
    if (sk.size != 16) {
        throw FairPlayError(
            FairPlayErrorKind.EXTENDED_CK_PAYLOAD,
            "fairplay: invalid ExtendedCK payload: session key must be 16 bytes, got ${sk.size}",
        )
    }
    val slabs = try {
        decryptCKCSlabs(msg, r1, antiReplaySeed)
    } catch (e: Exception) {
        throw FairPlayError(FairPlayErrorKind.NO_EXTENDED_CK, "${ErrNoExtendedCK.message}: ${e.message}", e)
    }
    val meta = try {
        inspectCKCSlabs(slabs)
    } catch (e: Exception) {
        throw FairPlayError(FairPlayErrorKind.NO_EXTENDED_CK, "${ErrNoExtendedCK.message}: ${e.message}", e)
    }
    val ext = meta.ExtendedCK
        ?: throw FairPlayError(FairPlayErrorKind.NO_EXTENDED_CK, ErrNoExtendedCK.message ?: "fairplay: CKC has no ExtendedCK block")
    val payload = decryptExtendedBlobPayload(ext, sk)
    val key = deriveVideoKey(payload)
    return UnwrapCKCVideoResult(
        Key = CKCKey(
            Key = key,
            IV = ext.ContentIV.copyOf(),
            R1 = r1.copyOf(),
            Slabs = slabs,
        ),
        Payload = payload,
    )
}
