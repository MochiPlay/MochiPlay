package dev.mochiplay.applemusic.fairplay

// ExtDeviceAuthBlock body construction/verification and sample layout helpers, port of fields.go.

internal val extAuthKey = hexDecode("f715c8febb21243c64c45613cf9242d5")
internal val extAuthIV = hexDecode("3a27b20fcb62675af49a43a879178f67")
internal val extAuthConst8 = hexDecode("0a0e000000000006")

/** Builds the 80-byte encrypted ExtDeviceAuthBlock[8:88] body. */
fun buildExtDeviceAuthBody(certDER: ByteArray, nonce16: ByteArray?, tail32: ByteArray?, rng: FairPlayRandom?): ByteArray {
    val leaf = SelectLeafCert(certDER)
    val nonce = nonce16 ?: fillRandom(rng, 16)
    val tail = tail32 ?: fillRandom(rng, 32)
    if (nonce.size != 16) fail("kotone: nonce16 must be 16 bytes, got ${nonce.size}")
    if (tail.size != 32) fail("kotone: tail32 must be 32 bytes, got ${tail.size}")

    val pt80 = ByteArray(80)
    nonce.copyInto(pt80, 0, 0, 16)
    extAuthConst8.copyInto(pt80, 16, 0, 8)
    leaf.SHA1.copyInto(pt80, 24, 0, 20)
    putU32BE(pt80, 44, 32)
    tail.copyInto(pt80, 48, 0, 32)
    return aesCBCEncrypt(extAuthKey, extAuthIV, pt80)
}

/** Decrypts and validates an 80-byte ExtDeviceAuthBlock body. */
fun verifyExtDeviceAuthBody(body80: ByteArray, expectedCertDER: ByteArray) {
    if (body80.size != 80) fail("kotone: ExtDeviceAuthBlock body must be 80 bytes, got ${body80.size}")
    val pt80 = aesCBCDecrypt(extAuthKey, extAuthIV, body80)
    if (!pt80.copyOfRange(16, 24).contentEquals(extAuthConst8)) {
        fail("kotone: ExtDeviceAuthBlock const8 mismatch")
    }
    if (getU32BE(pt80, 44) != 32) fail("kotone: ExtDeviceAuthBlock tail_len != 32")
    if (expectedCertDER.isNotEmpty()) {
        val leaf = SelectLeafCert(expectedCertDER)
        if (!pt80.copyOfRange(24, 44).contentEquals(leaf.SHA1)) {
            fail("kotone: ExtDeviceAuthBlock certHash mismatch")
        }
    }
}

internal fun randByte(r: FairPlayRandom?): Int = u8(fillRandom(r, 1)[0])

internal fun sampleSemanticPadLen(vlen: Int, r: FairPlayRandom?): Int {
    val b = randByte(r)
    val extraBlocks = b % 12
    val basePad = 16 - (vlen % 16)
    return basePad + 16 * extraBlocks
}

internal fun sampleGapDecoys(r: FairPlayRandom?): List<PaddingBlockSpec> {
    val b = randByte(r)
    val budgetBlocks = b % 25
    if (budgetBlocks < 2) return emptyList()
    val remByte = randByte(r)
    val rem = remByte % 16
    var remBlocks = budgetBlocks
    val out = ArrayList<PaddingBlockSpec>()
    while (remBlocks >= 2) {
        val maxBody = remBlocks - 1
        val totalBlocks: Int
        if (remBlocks <= 3) {
            totalBlocks = maxBody
        } else {
            val rb = randByte(r)
            var k = 1 + rb % maxBody
            if (remBlocks - (1 + k) == 1) k = maxBody
            totalBlocks = k
        }
        val vb = randByte(r)
        val vlenBlocks = vb % totalBlocks
        out.add(PaddingBlockSpec(Total = totalBlocks * 16, VLen = vlenBlocks * 16 + rem))
        remBlocks -= 1 + totalBlocks
    }
    return out
}

/** Builds a realistic streamLayout for all 19 semantic TLLVs + 20 gaps. */
fun sampleDefaultLayout(keyURILen: Int, r: FairPlayRandom?): StreamLayout {
    val semVLens = intArrayOf(
        20,        // 00 SecurityLevelReport
        16,        // 01 AntiReplaySeed
        keyURILen, // 02 AssetID
        8,         // 03 TransactionID
        4,         // 04 ProtocolVersionUsed
        4,         // 05 ProtocolVersionsSupported
        16,        // 06 ExtClientVersion
        88,        // 07 ExtDeviceAuthBlock
        64,        // 08 ReturnRequest (3 fixed + 5 decoys)
        8,         // 09 StreamingIndicator
        8,         // 10 ExtBuildCapability
        16,        // 11 MediaPlaybackState
        8,         // 12 ExtSessionNonce
        40,        // 13 OfflineSync
        16,        // 14 ClientCapabilities
        16,        // 15 DeviceInfo
        16,        // 16 SessionKeyR1Integrity
        112,       // 17 SessionKeyR1
        21,        // 18 R2
    )
    val semanticTotals = HashMap<Long, Int>(19)
    val gapsBefore = MutableList(19) { mutableListOf<PaddingBlockSpec>() }
    var tailGap: List<PaddingBlockSpec> = emptyList()
    var padsBeforeRR = 0

    for (idx in allSemanticTags.indices) {
        val tag = allSemanticTags[idx]
        val vl = semVLens[idx]
        val padLen = sampleSemanticPadLen(vl, r)
        semanticTotals[tag] = vl + padLen
        var gapPads = sampleGapDecoys(r).toMutableList()
        if (idx == 7) {
            while (padsBeforeRR + gapPads.size < 5) {
                var more = sampleGapDecoys(r)
                if (more.isEmpty()) {
                    val rb = randByte(r)
                    more = listOf(PaddingBlockSpec(Total = 32, VLen = rb % 16))
                }
                gapPads.addAll(more)
            }
        }
        if (idx < 18) {
            gapsBefore[idx + 1] = gapPads
        } else {
            tailGap = gapPads
        }
        if (idx < 8) padsBeforeRR += gapPads.size
    }
    return StreamLayout(
        SemanticTotals = semanticTotals,
        GapsBefore = gapsBefore,
        TailGap = tailGap,
        ReturnRequestDecoyCount = 5,
    )
}
