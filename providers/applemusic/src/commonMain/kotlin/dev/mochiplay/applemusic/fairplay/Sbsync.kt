package dev.mochiplay.applemusic.fairplay

import dev.mochiplay.applemusic.internal.platform.amCurrentTimeMillis

// 708-byte sbsync packet generation/decryption, port of sbsync.go.

const val SyncTypeTrack: Int = 302
const val SyncTypeLease: Int = 308

const val PacketLen: Int = 708
const val PlaintextLen: Int = 672
internal const val bootstrapPacketLen = 628
internal const val bootstrapPlaintextLen = 592
private const val fsiExpiryWindowSecond = 30 * 86400
private const val provBlobDefaultLen = 103

val Header4B = byteArrayOf(0x04, 0x02, 0x00, 0x01)

private val macKeyMask20B = hexDecode("298b81fbf2218cfdf4dafd4f09990ea5c67a26c1")
private val wb3MasterKey = hexDecode("7a957c7bca06e4622d6ceaaac939c690")
private val innerIV16B = hexDecode("26ec5af12f71ab6ad2943eae684dd8c3")
private val tlv2Const42 = byteArrayOf(0x00, 0x00, 0x00, 0x42)
private val tlv3Const0 = byteArrayOf(0x00, 0x00, 0x00, 0x00)
private val tlv4Version = byteArrayOf(0x01, 0x49, 0x00, 0x00)
private val tlv12Const = byteArrayOf(
    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
)
private val tlv13Const = byteArrayOf(
    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x05, 0x00, 0x00, 0x02,
)
private val bootstrapTLV10 = byteArrayOf(
    0x00, 0x00, 0x00, 0x00, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x0e, 0x0f, 0x10,
)
private val bootstrapTLV13 = byteArrayOf(0, 0, 0, 0)

internal class TlvSpec(
    val name: String,
    val tag: ByteArray,
    val paddedLen: Int,
    val defaultVLen: Int,
)

internal val tlvSpecs: List<TlvSpec> = listOf(
    TlvSpec("sync_type", hexDecode("0fce6514f2ff4860"), 16, 4),
    TlvSpec("dsid", hexDecode("8e338ed8f25c1ca1"), 16, 8),
    TlvSpec("const_42", hexDecode("5fcac2ce0b03ac4a"), 16, 4),
    TlvSpec("const_0", hexDecode("31aec49c4e24b122"), 16, 4),
    TlvSpec("version_0149", hexDecode("991cf04adddb793e"), 16, 4),
    TlvSpec("unix_ts", hexDecode("191244a82046603d"), 16, 8),
    TlvSpec("in_payload_60", hexDecode("7cec558d741cf3f5"), 64, 60),
    TlvSpec("nonce_4b", hexDecode("2c23cac3ac541d05"), 16, 4),
    TlvSpec("token_48b", hexDecode("9c89d589224c9b38"), 64, 48),
    TlvSpec("field_16b", hexDecode("5581caa1d0a845b3"), 32, 16),
    TlvSpec("prov_blob_103", hexDecode("8ae076c3bcdfd5d8"), 112, 103),
    TlvSpec("fsi_expiry", hexDecode("38ed5984ca76529d"), 16, 8),
    TlvSpec("const_16b", hexDecode("c48273000e5f4895"), 32, 16),
    TlvSpec("const_12b", hexDecode("bdc367843cf56853"), 16, 12),
)

/** Extracts the 18-byte machine ID from the 36-hex first segment of a GUID. */
fun MachineID18FromGUID(guid: String): ByteArray {
    val trimmed = guid.trim()
    if (trimmed.isEmpty()) fail("sbsync: guid must be non-empty")
    val first = trimmed.substringBefore('.')
    if (first.length != 36) fail("sbsync: guid first segment must be 36 hex chars, got ${first.length}")
    val raw = try {
        hexDecode(first)
    } catch (e: Exception) {
        throw IllegalArgumentException("sbsync: invalid hex in guid first segment: ${e.message}", e)
    }
    if (raw.size != 18) fail("sbsync: machine_id18 must be 18 bytes, got ${raw.size}")
    return raw
}

data class SBSyncKeys(
    val H20: ByteArray,
    val MACKey: ByteArray,
    val RawK16: ByteArray,
)

/** Computes H20, MAC key (20B), and AES-128 session key (16B). */
fun DeriveSBSyncKeys(context12: ByteArray, dsid: Long, machineID18: ByteArray): SBSyncKeys {
    if (context12.size != 12 || machineID18.size != 18) {
        fail("sbsync: context must be 12B and machineID18 must be 18B")
    }
    val msg42 = ByteArray(42)
    Header4B.copyInto(msg42, 0, 0, 4)
    machineID18.copyInto(msg42, 4, 0, 18)
    putU64BE(msg42, 22, dsid)
    context12.copyInto(msg42, 30, 0, 12)

    val h20 = sha1(msg42)
    val macKey = ByteArray(20)
    for (i in 0 until 20) macKey[i] = (u8(h20[i]) xor u8(macKeyMask20B[i])).toByte()
    val rawK16 = aesECBEncrypt(wb3MasterKey, h20.copyOfRange(0, 16))
    return SBSyncKeys(h20, macKey, rawK16)
}

internal fun deriveSBSyncKeys(context12: ByteArray, dsid: Long, machineID18: ByteArray): SBSyncKeys =
    DeriveSBSyncKeys(context12, dsid, machineID18)

/** Holds optional overrides for deterministic Generate calls. */
data class SBSyncOptions(
    val Context: ByteArray? = null,
    val Timestamp: Long = 0L, // 0 -> current Unix time
    val Nonce4: ByteArray? = null,
    val TLV8: ByteArray? = null,
    val TLV9: ByteArray? = null,
    val TLV10: ByteArray? = null,
    val TLV11: ByteArray? = null,
    val TLV12: ByteArray? = null,
    val TLV13: ByteArray? = null,
    val TLVPads: List<ByteArray>? = null,
    val Rand: FairPlayRandom? = null,
    val Bootstrap: Boolean = false,
)

/**
 * Creates a 708-byte sbsync packet (or a 628-byte bootstrap packet when
 * opts.Bootstrap is set) bound to dsid, syncType, 60-byte profile data (in60),
 * and 18-byte machine ID.
 */
fun GenerateSBSync(
    dsid: Long,
    syncType: Int,
    in60: ByteArray,
    machineID18: ByteArray,
    opts: SBSyncOptions? = null,
): ByteArray {
    if (in60.size != 60) fail("sbsync: in60 must be 60 bytes, got ${in60.size}")
    if (machineID18.size != 18) fail("sbsync: machineID18 must be 18 bytes, got ${machineID18.size}")
    val o = opts ?: SBSyncOptions()
    val r = o.Rand ?: SecureRandomSource

    val ctx = o.Context ?: fillRandom(r, 12)
    if (ctx.size != 12) fail("sbsync: context must be 12 bytes, got ${ctx.size}")

    val ts = if (o.Timestamp == 0L) amCurrentTimeMillis() / 1000L else o.Timestamp
    val n4 = o.Nonce4 ?: fillRandom(r, 4)
    val t8 = o.TLV8 ?: fillRandom(r, 48)
    val t9: ByteArray
    val t10: ByteArray
    val t11: ByteArray
    val t12: ByteArray
    val t13: ByteArray
    if (o.Bootstrap) {
        t9 = ByteArray(16)
        t10 = bootstrapTLV10
        t11 = ByteArray(8)
        t12 = tlv12Const
        t13 = bootstrapTLV13
    } else {
        t9 = o.TLV9 ?: ByteArray(16).also { putU64BE(it, 8, ts) }
        t10 = o.TLV10 ?: fillRandom(r, provBlobDefaultLen)
        t11 = o.TLV11 ?: ByteArray(8).also {
            val exp = if (syncType == 303) ts else ts + fsiExpiryWindowSecond
            putU64BE(it, 0, exp)
        }
        t12 = o.TLV12 ?: tlv12Const
        t13 = o.TLV13 ?: tlv13Const
    }
    if (n4.size != 4 || t8.size != 48 || t9.size != 16 || t10.isEmpty() || t10.size > 112 ||
        t11.size != 8 || t12.size != 16 || t13.isEmpty() || t13.size > 16
    ) {
        fail("sbsync: invalid TLV field lengths")
    }

    val syncBuf = ByteArray(4).also { putU32BE(it, 0, syncType) }
    val dsidBuf = ByteArray(8).also { putU64BE(it, 0, dsid) }
    val tsBuf = ByteArray(8).also { putU64BE(it, 0, ts) }

    val values: List<ByteArray> = listOf(
        syncBuf, dsidBuf, tlv2Const42, tlv3Const0, tlv4Version, tsBuf,
        in60, n4, t8, t9, t10, t11, t12, t13,
    )
    if (o.TLVPads != null && o.TLVPads.size != 14) {
        fail("sbsync: TLVPads must have 14 entries, got ${o.TLVPads.size}")
    }

    val plainCap = if (o.Bootstrap) bootstrapPlaintextLen else PlaintextLen
    val plain = ByteArray(plainCap)
    var pos = 0
    for (i in tlvSpecs.indices) {
        val spec = tlvSpecs[i]
        val value = values[i]
        val paddedLen = if (o.Bootstrap && i == 10) 32 else spec.paddedLen
        val padLen = paddedLen - value.size
        if (padLen < 0) fail("sbsync: TLV #$i value len ${value.size} exceeds padded len $paddedLen")
        val pad: ByteArray
        if (o.TLVPads != null) {
            pad = o.TLVPads[i]
            if (pad.size != padLen) fail("sbsync: TLV #$i pad len ${pad.size} != $padLen")
        } else if (padLen > 0) {
            pad = fillRandom(r, padLen)
        } else {
            pad = ByteArray(0)
        }
        val hdr = ByteArray(16)
        spec.tag.copyInto(hdr, 0, 0, 8)
        putU32BE(hdr, 8, paddedLen)
        putU32BE(hdr, 12, value.size)
        hdr.copyInto(plain, pos, 0, 16); pos += 16
        value.copyInto(plain, pos, 0, value.size); pos += value.size
        pad.copyInto(plain, pos, 0, pad.size); pos += pad.size
    }
    if (pos != plainCap) fail("sbsync: internal plaintext length $pos != $plainCap")

    val keys = deriveSBSyncKeys(ctx, dsid, machineID18)
    val ct = aesCBCEncrypt(keys.RawK16, innerIV16B, plain)

    val pktLen = 4 + 12 + plain.size + 20
    val pkt = ByteArray(pktLen)
    Header4B.copyInto(pkt, 0, 0, 4)
    ctx.copyInto(pkt, 4, 0, 12)
    ct.copyInto(pkt, 16, 0, ct.size)
    val mac = hmacSha1(keys.MACKey, pkt.copyOfRange(0, pktLen - 20))
    mac.copyInto(pkt, pktLen - 20, 0, 20)
    return pkt
}

/** One parsed TLV entry from a decrypted sbsync plaintext. */
data class DecodedSBSyncTLV(
    val Index: Int,
    val Name: String,
    val TagOK: Boolean,
    val PlenOK: Boolean,
    val VlenDefaultOK: Boolean,
    val Value: ByteArray,
    val Pad: ByteArray,
)

/** Holds the result of sbsync decryption. */
data class DecodedSBSyncPacket(
    val HeaderOK: Boolean,
    val MACOK: Boolean,
    val Bootstrap: Boolean,
    val Context: ByteArray,
    val H20: ByteArray,
    val MACKey: ByteArray,
    val RawK16: ByteArray,
    val Plain672: ByteArray,
    val Plaintext: ByteArray,
    val TLVs: List<DecodedSBSyncTLV>,
)

/**
 * Verifies the HMAC-SHA1 and decrypts a 628-byte bootstrap or 708-byte sbsync packet.
 */
fun DecryptSBSync(pkt: ByteArray, dsid: Long, machineID18: ByteArray): DecodedSBSyncPacket {
    val plainLen: Int
    val bootstrap: Boolean
    when (pkt.size) {
        bootstrapPacketLen -> {
            plainLen = bootstrapPlaintextLen
            bootstrap = true
        }
        PacketLen -> {
            plainLen = PlaintextLen
            bootstrap = false
        }
        else -> fail("sbsync: packet must be 628 or 708 bytes, got ${pkt.size}")
    }
    val pktLen = pkt.size
    val ctx = pkt.copyOfRange(4, 16)
    val keys = deriveSBSyncKeys(ctx, dsid, machineID18)
    val mac = hmacSha1(keys.MACKey, pkt.copyOfRange(0, pktLen - 20))
    val macOK = constantTimeEquals(mac, pkt.copyOfRange(pktLen - 20, pktLen))

    val plain = aesCBCDecrypt(keys.RawK16, innerIV16B, pkt.copyOfRange(16, 16 + plainLen))
    var tlvs: List<DecodedSBSyncTLV> = emptyList()
    try {
        tlvs = parsePlaintext(plain, bootstrap)
    } catch (e: Exception) {
        if (macOK) throw e
    }
    return DecodedSBSyncPacket(
        HeaderOK = pkt.copyOfRange(0, 4).contentEquals(Header4B),
        MACOK = macOK,
        Bootstrap = bootstrap,
        Context = ctx,
        H20 = keys.H20,
        MACKey = keys.MACKey,
        RawK16 = keys.RawK16,
        Plain672 = plain,
        Plaintext = plain,
        TLVs = tlvs,
    )
}

internal fun parsePlaintext(plain: ByteArray, bootstrap: Boolean): List<DecodedSBSyncTLV> {
    val wantLen = if (bootstrap) bootstrapPlaintextLen else PlaintextLen
    if (plain.size != wantLen) fail("sbsync: plaintext must be $wantLen bytes")
    val out = ArrayList<DecodedSBSyncTLV>(tlvSpecs.size)
    var off = 0
    for (i in tlvSpecs.indices) {
        val spec = tlvSpecs[i]
        if (off + 16 > wantLen) fail("sbsync: TLV #$i truncated")
        val tag = plain.copyOfRange(off, off + 8)
        val plen = getU32BE(plain, off + 8)
        val vlen = getU32BE(plain, off + 12)
        if (vlen > plen || plen < 0 || vlen < 0 || off + 16 + plen > wantLen) {
            fail("sbsync: TLV #$i invalid plen=$plen vlen=$vlen")
        }
        val expPlen = if (bootstrap && i == 10) 32 else spec.paddedLen
        val expVlen = if (bootstrap) {
            when (i) {
                10 -> bootstrapTLV10.size
                13 -> bootstrapTLV13.size
                else -> spec.defaultVLen
            }
        } else {
            spec.defaultVLen
        }
        out.add(
            DecodedSBSyncTLV(
                Index = i,
                Name = spec.name,
                TagOK = tag.contentEquals(spec.tag),
                PlenOK = plen == expPlen,
                VlenDefaultOK = vlen == expVlen,
                Value = plain.copyOfRange(off + 16, off + 16 + vlen),
                Pad = plain.copyOfRange(off + 16 + vlen, off + 16 + plen),
            ),
        )
        off += 16 + plen
    }
    if (off != wantLen) fail("sbsync: trailing bytes at offset $off")
    return out
}
