package dev.mochiplay.applemusic.fairplay

import dev.mochiplay.applemusic.internal.platform.AmByteArrayOutputStream

// Semantic SPC v2 TLLV tags in exact emission order.
val TagSecurityLevelReport: Long = 0xB18EE16EA50F6C02uL.toLong()
val TagAntiReplaySeed: Long = 0x89C90F12204106B2uL.toLong()
const val TagAssetID: Long = 0x1BF7F53F5D5D5A1F
const val TagTransactionID: Long = 0x47AA7AD3440577DE
const val TagProtocolVersionUsed: Long = 0x5D81BCBCC7F61703
const val TagProtocolVersionsSupported: Long = 0x67B8FB79ECCE1A13
val TagExtClientVersion: Long = 0x90AC153DACFF0416uL.toLong()
val TagExtDeviceAuthBlock: Long = 0x82C2A59E989CD817uL.toLong()
const val TagReturnRequest: Long = 0x19F9D4E5AB7609CB
val TagStreamingIndicator: Long = 0xABB0256A31843974uL.toLong()
val TagExtBuildCapability: Long = 0xA8F47E43AF7E84E8uL.toLong()
val TagMediaPlaybackState: Long = 0xEB8EFDF2B25AB3A0uL.toLong()
val TagExtSessionNonce: Long = 0xC392EC5891EFA7D0uL.toLong()
const val TagOfflineSync: Long = 0x77966DE1DC1083AD
val TagClientCapabilities: Long = 0x9C02AF3253C07FB2uL.toLong()
val TagDeviceInfo: Long = 0xD43FC6ABC596AAE7uL.toLong()
val TagSessionKeyR1Integrity: Long = 0xB349D4809E910687uL.toLong()
const val TagSessionKeyR1: Long = 0x3D1A10B8BFFAC2EC
const val TagR2: Long = 0x71B5595AC1521133

// Extended / client-profile semantic tags (Kotone 0.2.0 / SPC v3).
val tagSupportedKeyFormats: Long = 0x8D8E84FA6CC35EB7uL.toLong()
const val tagKextDenyList: Long = 0x70ECA6573388E329
val tagDeviceIdentity: Long = 0x94C17CD676C69B59uL.toLong()
const val tagSKR1V3: Long = 0x697AF6213858562F
val tagR2V3: Long = 0xDB30B89DCB5834B3uL.toLong()
val tagWindowsExtContext: Long = 0xC7C67FDBAF10FB7EuL.toLong()
val tagWindowsExtFlags: Long = 0xCDE1413EB749A58CuL.toLong()
const val tagMacOSPlatformExt: Long = 0x44D4A37A8E2A749E
const val tagAppleSiliconAttestation: Long = 0x43EFAE046D5449A5
const val tagAppleSiliconChipID: Long = 0x756440E240499F70

val PlaybackStateReadyToStart: Int = 0xF4DEE5A2.toInt()
const val PlaybackStateUnregistered: Int = 0x5991BF20

/** All 19 SPC v2 semantic tags in exact emission order. */
val allSemanticTags: List<Long> = listOf(
    TagSecurityLevelReport,
    TagAntiReplaySeed,
    TagAssetID,
    TagTransactionID,
    TagProtocolVersionUsed,
    TagProtocolVersionsSupported,
    TagExtClientVersion,
    TagExtDeviceAuthBlock,
    TagReturnRequest,
    TagStreamingIndicator,
    TagExtBuildCapability,
    TagMediaPlaybackState,
    TagExtSessionNonce,
    TagOfflineSync,
    TagClientCapabilities,
    TagDeviceInfo,
    TagSessionKeyR1Integrity,
    TagSessionKeyR1,
    TagR2,
)

val knownTagNames: Map<Long, String> = mapOf(
    TagSecurityLevelReport to "SecurityLevelReport",
    TagAntiReplaySeed to "AntiReplaySeed",
    TagAssetID to "AssetID",
    TagTransactionID to "TransactionID",
    TagProtocolVersionUsed to "ProtocolVersionUsed",
    TagProtocolVersionsSupported to "ProtocolVersionsSupported",
    TagExtClientVersion to "ExtClientVersion",
    TagExtDeviceAuthBlock to "ExtDeviceAuthBlock",
    TagReturnRequest to "ReturnRequest",
    TagStreamingIndicator to "StreamingIndicator",
    TagExtBuildCapability to "ExtBuildCapability",
    TagMediaPlaybackState to "MediaPlaybackState",
    TagExtSessionNonce to "ExtSessionNonce",
    TagOfflineSync to "OfflineSync",
    TagClientCapabilities to "ClientCapabilities",
    TagDeviceInfo to "DeviceInfo",
    TagSessionKeyR1Integrity to "SessionKeyR1Integrity",
    TagSessionKeyR1 to "SessionKeyR1",
    TagR2 to "R2",
    tagSupportedKeyFormats to "SupportedKeyFormats",
    tagKextDenyList to "KextDenyList",
    tagDeviceIdentity to "DeviceIdentity",
    tagSKR1V3 to "SessionKeyR1V3",
    tagR2V3 to "R2V3",
    tagWindowsExtContext to "WindowsExtContext",
    tagWindowsExtFlags to "WindowsExtFlags",
    tagMacOSPlatformExt to "MacosPlatformExt",
    tagAppleSiliconAttestation to "AppleSiliconAttestation",
    tagAppleSiliconChipID to "AppleSiliconChipId",
)

val semanticTagSet: Set<Long> = allSemanticTags.toSet()

private val constSecurityLevelReport: ByteArray = ByteArray(20).also {
    putU32BE(it, 0, 1)
    putU32BE(it, 4, 0)
    putU64BE(it, 8, 0x32F0004966A5C4F8L)
    putU32BE(it, 16, 0)
}
private val constProtocolVersionUsed = byteArrayOf(0, 0, 0, 1)
private val constProtocolVersionsSupported = byteArrayOf(0, 0, 0, 1)
private val constExtClientVersion = ByteArray(16).also {
    putU64BE(it, 0, 1L)
    putU32BE(it, 8, 0)
    putU32BE(it, 12, 10)
}
private val constExtDeviceAuthHeader = byteArrayOf(0, 0, 0, 2, 0, 0, 0, 0x50)
private val constReturnRequestFixed = ByteArray(24).also {
    putU64BE(it, 0, TagAssetID)
    putU64BE(it, 8, TagTransactionID)
    putU64BE(it, 16, TagExtSessionNonce)
}
private val constExtBuildCapability = ByteArray(8).also {
    putU64BE(it, 0, 0x000000018A447B20L)
}
private val constOfflineSyncVersion = byteArrayOf(0, 0, 0, 0)
private val constClientCapabilities = ByteArray(16).also {
    putU64BE(it, 0, 0L)
    putU64BE(it, 8, 0x5FL)
}
private val constDeviceInfo = ByteArray(16).also {
    putU64BE(it, 0, 0x61F568A4799CEF9BL)
    putU64BE(it, 8, 1L)
}

/** Geometry of one padding/decoy TLLV block. */
data class PaddingBlockSpec(
    val Total: Int,
    val VLen: Int,
    val Tag: Long = 0L,
)

/** Controls block total lengths and inter-semantic padding blocks. */
data class StreamLayout(
    val SemanticTotals: Map<Long, Int>,
    val GapsBefore: List<List<PaddingBlockSpec>>,
    val TailGap: List<PaddingBlockSpec> = emptyList(),
    val ReturnRequestDecoyCount: Int = 0,
)

/** One parsed TLLV entry from a plaintext SPC stream. */
data class TLLVBlock(
    val Index: Int,
    val Offset: Int,
    val Tag: Long,
    val Name: String,
    val IsSemantic: Boolean,
    val Total: Int,
    val VLen: Int,
    val Value: ByteArray,
    val Pad: ByteArray,
)

fun align16Min(vlen: Int): Int = if (vlen == 0) 16 else (vlen + 15) and 15.inv()

internal fun randU32(r: FairPlayRandom?): Int = getU32BE(fillRandom(r, 4), 0)
internal fun randU64(r: FairPlayRandom?): Long = getU64BE(fillRandom(r, 8), 0)

internal fun randIntRange(r: FairPlayRandom?, lo: Int, hi: Int): Int {
    val span = hi - lo + 1
    if (span <= 1) return lo
    val u = randU32(r)
    return lo + (((u.toLong() and 0xFFFFFFFFL) % span).toInt())
}

internal fun randDecoyTag(r: FairPlayRandom?, used: MutableSet<Long>): Long {
    for (attempt in 0 until 16) {
        var t = randU64(r)
        if (attempt > 0) {
            t = t xor (attempt.toLong() * 0x9E3779B97F4A7C15uL.toLong())
        }
        if (t == 0L) continue
        if (t in semanticTagSet) continue
        if (t in used) continue
        used.add(t)
        return t
    }
    var t: Long = 0x5A5A5A5A5A5A5A5AL xor used.size.toLong()
    while (true) {
        if (t != 0L && t !in semanticTagSet && t !in used) {
            used.add(t)
            return t
        }
        t += 1L
    }
}

fun packTLLV(tag: Long, value: ByteArray, total: Int, r: FairPlayRandom?): ByteArray {
    val vlen = value.size
    if (total % 16 != 0) fail("kotone: TLLV ${u64Hex16(tag)} total=$total not multiple of 16")
    if (total < vlen) fail("kotone: TLLV ${u64Hex16(tag)} total=$total < vlen=$vlen")
    val out = ByteArray(16 + total)
    putU64BE(out, 0, tag)
    putU32BE(out, 8, total)
    putU32BE(out, 12, vlen)
    value.copyInto(out, 16, 0, vlen)
    if (total > vlen) {
        fillRandom(r, total - vlen).copyInto(out, 16 + vlen)
    }
    return out
}

/** Inputs for [buildTLLVStream]. */
data class TllvStreamParams(
    val KeyURI: String = "",
    val AdamID: Long = 0L,
    val MovieID: Long = 0L,
    val Now: Long = 0L,
    val Rand: FairPlayRandom? = null,
    val Layout: StreamLayout? = null,
    val ExtDeviceAuthBody: ByteArray? = null,
    val SessionKeyR1Integrity: ByteArray? = null,
    val SessionKeyR1: ByteArray? = null,
    val R2: ByteArray? = null,
    val PlaybackState: Long = 0L,
)

/** Builds an SPC plaintext TLLV stream. */
fun buildTLLVStream(p: TllvStreamParams): ByteArray {
    val r = p.Rand ?: SecureRandomSource
    val layout = p.Layout ?: sampleDefaultLayout(p.KeyURI.encodeToByteArray().size, r)
    val rrDecoyCnt = if (layout.ReturnRequestDecoyCount <= 0) 5 else layout.ReturnRequestDecoyCount
    val playbackState = if (p.PlaybackState == 0L) PlaybackStateReadyToStart else p.PlaybackState.toInt()

    val usedTags = HashSet<Long>(64)
    usedTags.addAll(allSemanticTags)

    val rrPos = 8 // index of TagReturnRequest in allSemanticTags
    val renderedGaps = arrayOfNulls<ByteArray>(allSemanticTags.size)
    val decoyTagsBeforeRR = mutableListOf<Long>()

    for (i in allSemanticTags.indices) {
        if (i >= layout.GapsBefore.size) continue
        val buf = AmByteArrayOutputStream()
        for (spec in layout.GapsBefore[i]) {
            var dtag = spec.Tag
            if (dtag == 0L) {
                dtag = randDecoyTag(r, usedTags)
            } else {
                usedTags.add(dtag)
            }
            if (i <= rrPos) decoyTagsBeforeRR.add(dtag)
            val dval = if (spec.VLen > 0) fillRandom(r, spec.VLen) else ByteArray(0)
            buf.write(packTLLV(dtag, dval, spec.Total, r))
        }
        renderedGaps[i] = buf.toByteArray()
    }

    val rrDecoys = mutableListOf<Long>()
    val pool = decoyTagsBeforeRR.toMutableList()
    while (rrDecoys.size < rrDecoyCnt && pool.isNotEmpty()) {
        val pick = randIntRange(r, 0, pool.size - 1)
        rrDecoys.add(pool.removeAt(pick))
    }
    while (rrDecoys.size < rrDecoyCnt) {
        rrDecoys.add(randDecoyTag(r, usedTags))
    }

    val ext80 = p.ExtDeviceAuthBody ?: fillRandom(r, 80)
    if (ext80.size != 80) fail("kotone: ext_device_auth_body must be 80 bytes, got ${ext80.size}")

    val r1Int = p.SessionKeyR1Integrity ?: fillRandom(r, 16)
    if (r1Int.size != 16) fail("kotone: session_key_r1_integrity must be 16 bytes, got ${r1Int.size}")

    val r1Val = p.SessionKeyR1 ?: fillRandom(r, 112)
    if (r1Val.size != 112) fail("kotone: session_key_r1 must be 112 bytes, got ${r1Val.size}")

    val r2Val = p.R2 ?: fillRandom(r, 21)
    if (r2Val.size != 21) fail("kotone: r2 must be 21 bytes, got ${r2Val.size}")

    val antiReplay = fillRandom(r, 16)
    val txID = fillRandom(r, 8)
    val streamInd = fillRandom(r, 8)
    val extNonce = fillRandom(r, 8)
    val offlineRand = fillRandom(r, 36)

    val extAuthBlock = ByteArray(88)
    constExtDeviceAuthHeader.copyInto(extAuthBlock, 0, 0, 8)
    ext80.copyInto(extAuthBlock, 8, 0, 80)

    val rrVal = ByteArray(24 + rrDecoys.size * 8)
    constReturnRequestFixed.copyInto(rrVal, 0, 0, 24)
    for (i in rrDecoys.indices) putU64BE(rrVal, 24 + i * 8, rrDecoys[i])

    val mediaPlayback = ByteArray(16)
    putU32BE(mediaPlayback, 0, p.Now.toInt())
    putU32BE(mediaPlayback, 4, playbackState)
    putU64BE(mediaPlayback, 8, p.MovieID)

    val offlineSync = ByteArray(40)
    constOfflineSyncVersion.copyInto(offlineSync, 0, 0, 4)
    offlineRand.copyInto(offlineSync, 4, 0, 36)

    val semValues = mapOf(
        TagSecurityLevelReport to constSecurityLevelReport,
        TagAntiReplaySeed to antiReplay,
        TagAssetID to p.KeyURI.encodeToByteArray(),
        TagTransactionID to txID,
        TagProtocolVersionUsed to constProtocolVersionUsed,
        TagProtocolVersionsSupported to constProtocolVersionsSupported,
        TagExtClientVersion to constExtClientVersion,
        TagExtDeviceAuthBlock to extAuthBlock,
        TagReturnRequest to rrVal,
        TagStreamingIndicator to streamInd,
        TagExtBuildCapability to constExtBuildCapability,
        TagMediaPlaybackState to mediaPlayback,
        TagExtSessionNonce to extNonce,
        TagOfflineSync to offlineSync,
        TagClientCapabilities to constClientCapabilities,
        TagDeviceInfo to constDeviceInfo,
        TagSessionKeyR1Integrity to r1Int,
        TagSessionKeyR1 to r1Val,
        TagR2 to r2Val,
    )

    val out = AmByteArrayOutputStream()
    for (i in allSemanticTags.indices) {
        val tag = allSemanticTags[i]
        renderedGaps[i]?.let { out.write(it) }
        val value = semValues.getValue(tag)
        var total = layout.SemanticTotals[tag]
        if (total == null) {
            val extra = randIntRange(r, 0, 10)
            total = align16Min(value.size) + extra * 16
        }
        out.write(packTLLV(tag, value, total, r))
    }

    for (spec in layout.TailGap) {
        var dtag = spec.Tag
        if (dtag == 0L) {
            dtag = randDecoyTag(r, usedTags)
        } else {
            usedTags.add(dtag)
        }
        val dval = if (spec.VLen > 0) fillRandom(r, spec.VLen) else ByteArray(0)
        out.write(packTLLV(dtag, dval, spec.Total, r))
    }

    return out.toByteArray()
}

/** Parses a plaintext SPC TLLV stream into blocks. */
fun parseTLLVStream(data: ByteArray): List<TLLVBlock> {
    val blocks = ArrayList<TLLVBlock>()
    var off = 0
    var idx = 0
    while (off < data.size) {
        if (off + 16 > data.size) fail("kotone: truncated TLLV header at offset $off")
        val tag = getU64BE(data, off)
        val total = getU32BE(data, off + 8)
        val vlen = getU32BE(data, off + 12)
        if (total % 16 != 0 || total < 0 || vlen < 0 || total < vlen || off + 16 + total > data.size) {
            fail(
                "kotone: invalid TLLV at offset $off: tag=${u64Hex16(tag)} total=$total vlen=$vlen len=${data.size}",
            )
        }
        val name = knownTagNames[tag] ?: "PaddingDecoy"
        val isSem = tag in semanticTagSet
        val value = data.copyOfRange(off + 16, off + 16 + vlen)
        val pad = data.copyOfRange(off + 16 + vlen, off + 16 + total)
        blocks.add(TLLVBlock(idx, off, tag, name, isSem, total, vlen, value, pad))
        off += 16 + total
        idx++
    }
    return blocks
}
