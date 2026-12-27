package dev.mochiplay.applemusic.fairplay

import dev.mochiplay.applemusic.internal.platform.amCurrentTimeMillis

// SPC v2/v3 request builder and session material extraction, port of spc.go.

/** Configures SPC v2/v3 generation. Only CertDER and KeyURI are required. */
data class SPCRequest(
    val CertDER: ByteArray,
    val KeyURI: String,
    val AdamID: Long = 0L,
    val MovieID: Long = 0L,
    val Now: Long = 0L,
    val SPCK: ByteArray? = null,
    val DataIV: ByteArray? = null,
    val Config: String = "",
    // Optional Kotone 0.2.0 TLLV alignment options and container version (0 or 2 -> SPC v2, 3 -> SPC v3).
    val TLLVOptions: SPCTLLVOptions? = null,
    val ContainerVersion: Int = 0,
    // Optional overrides for testing/deterministic builds.
    val R2: ByteArray? = null,
    val SK: ByteArray? = null,
    val HU: ByteArray? = null,
    val R1: ByteArray? = null,
    val R1IV: ByteArray? = null,
    val SessionKeyR1: ByteArray? = null,
    val SessionKeyR1Integrity: ByteArray? = null,
    val ExtDeviceAuthBody: ByteArray? = null,
    val ExtNonce16: ByteArray? = null,
    val ExtTail32: ByteArray? = null,
    val Rand: FairPlayRandom? = null,
)

/** Holds everything needed to unwrap the server's CKC reply for an SPC. */
data class SPCMaterials(
    val SPCK: ByteArray,
    val DataIV: ByteArray,
    val AntiReplaySeed: ByteArray,
    val R2: ByteArray,
    val DASk: ByteArray,
    val SK: ByteArray,
    val HU: ByteArray,
    val R1: ByteArray,
    val R1Integrity: ByteArray,
    val AssetID: String,
    val MediaPlaybackHex: String,
)

/** Finished, self-verified SPC message and its key materials. */
data class SPCArtifact(
    val Data: ByteArray,
    val TLLV: ByteArray,
    val Materials: SPCMaterials,
)

/** Generates a complete, self-verified SPC v2/v3 message and extracts the session materials required to unwrap the CKC. */
fun BuildSPC(req: SPCRequest): SPCArtifact {
    if (req.KeyURI.isEmpty()) fail("kotone: key_uri must not be empty")
    if (req.CertDER.isEmpty()) fail("kotone: cert_der must not be empty")
    val r = req.Rand ?: SecureRandomSource

    val r2 = req.R2 ?: fillRandom(r, 21)
    if (r2.size != 21) fail("kotone: r2 must be 21 bytes, got ${r2.size}")

    var skr1: ByteArray
    var r1Int: ByteArray?
    if (req.SessionKeyR1 != null) {
        skr1 = req.SessionKeyR1
        if (skr1.size != 112) fail("kotone: session_key_r1 must be 112 bytes, got ${skr1.size}")
        r1Int = req.SessionKeyR1Integrity
        if (r1Int == null) {
            val dask = dFunc(r2)
            val pt96 = aesCBCDecrypt(dask, skr1.copyOfRange(0, 16), skr1.copyOfRange(16, 112))
            r1Int = pt96.copyOfRange(80, 96)
        }
    } else {
        var hu = req.HU
        if (hu == null && req.Config.isNotEmpty()) hu = deriveHUFromConfig(req.Config)
        val built = buildSessionKeyR1(
            r2,
            SessionKeyR1Params(
                SK = req.SK,
                HU = hu,
                R1 = req.R1,
                IV = req.R1IV,
                Integrity = req.SessionKeyR1Integrity,
                Rand = r,
            ),
        )
        skr1 = built.SessionKeyR1
        r1Int = built.Integrity
    }
    val r1Check = verifySessionKeyR1(r2, skr1, r1Int)
    if (!r1Check.Valid) {
        fail("kotone: SessionKeyR1 self-check failed: integral mismatch")
    }

    val spck = req.SPCK ?: fillRandom(r, lenSPCK)
    if (spck.size != lenSPCK) fail("kotone: spck must be 16 bytes, got ${spck.size}")
    val dataIV = req.DataIV ?: fillRandom(r, lenDataIV)
    if (dataIV.size != lenDataIV) fail("kotone: data_iv must be 16 bytes, got ${dataIV.size}")
    val movieID = if (req.MovieID == 0L) generateMovieID() else req.MovieID
    val nowTS = if (req.Now == 0L) amCurrentTimeMillis() / 1000L else req.Now

    val ext80 = req.ExtDeviceAuthBody ?: buildExtDeviceAuthBody(req.CertDER, req.ExtNonce16, req.ExtTail32, r)
    try {
        verifyExtDeviceAuthBody(ext80, req.CertDER)
    } catch (e: Exception) {
        throw IllegalArgumentException("kotone: ExtDeviceAuthBlock self-check failed: ${e.message}", e)
    }

    val layout = sampleDefaultLayout(req.KeyURI.encodeToByteArray().size, r)
    var tllvBytes = buildTLLVStream(
        TllvStreamParams(
            KeyURI = req.KeyURI,
            AdamID = req.AdamID,
            MovieID = movieID,
            Now = nowTS,
            Rand = r,
            Layout = layout,
            ExtDeviceAuthBody = ext80,
            SessionKeyR1Integrity = r1Int,
            SessionKeyR1 = skr1,
            R2 = r2,
        ),
    )

    if (req.TLLVOptions != null) {
        tllvBytes = transformTLLVStream(tllvBytes, req.TLLVOptions, r)
    }

    val version = if (req.ContainerVersion == 0) SPCv2Version else req.ContainerVersion
    if (version != SPCv2Version && version != spcv3Version) {
        fail("kotone: unsupported SPC container version $version")
    }

    val spcBytes: ByteArray
    if (version == spcv3Version) {
        val built = buildSPCV3Container(tllvBytes, req.CertDER, spck, null)
        spcBytes = built.spcBytes
        val parsedV3 = parseSPCV3Container(spcBytes, req.CertDER, spck, null)
        if (!parsedV3.Valid || !(parsedV3.PlaintextTLLV?.contentEquals(tllvBytes) ?: false)) {
            fail("kotone: SPC v3 AES-128-CBC/CMAC round-trip mismatch")
        }
    } else {
        spcBytes = buildSPCContainer(tllvBytes, req.CertDER, spck, dataIV)
        val parsed = try {
            parseSPCContainer(spcBytes, req.CertDER, spck, null)
        } catch (e: Exception) {
            throw IllegalArgumentException("kotone: container self-check failed: ${e.message}", e)
        }
        if (!(parsed.PlaintextTLLV?.contentEquals(tllvBytes) ?: false)) {
            fail("kotone: SPC AES-128-CBC round-trip mismatch")
        }
    }

    val materials = parseSPCMaterials(spcBytes, spck)
    return SPCArtifact(Data = spcBytes, TLLV = tllvBytes, Materials = materials)
}

/** Extracts session materials needed to unwrap a CKC from an SPC v2 or v3 and its SPCK/masterKey. */
fun parseSPCMaterials(spcBytes: ByteArray, spck: ByteArray): SPCMaterials {
    if (spck.size != lenSPCK) fail("kotone: spck must be 16 bytes, got ${spck.size}")
    val plainTLLV: ByteArray
    val dataIV: ByteArray
    if (spcBytes.size >= 4 && getU32BE(spcBytes, 0) == spcv3Version) {
        val parsedV3 = parseSPCV3Container(spcBytes, null, spck, null)
        if (!parsedV3.Valid || parsedV3.PlaintextTLLV == null || parsedV3.PlaintextTLLV!!.isEmpty()) {
            fail("kotone: SPC v3 failed validation")
        }
        plainTLLV = parsedV3.PlaintextTLLV!!
        dataIV = parsedV3.DataIV ?: ByteArray(0)
    } else {
        val parsed = parseSPCContainer(spcBytes, null, spck, null)
        plainTLLV = parsed.PlaintextTLLV ?: ByteArray(0)
        dataIV = parsed.DataIV
    }
    val blocks = parseTLLVStream(plainTLLV)
    val sem = HashMap<Long, ByteArray>(24)
    for (b in blocks) {
        if (b.IsSemantic) sem[b.Tag] = b.Value
    }
    val antiReplay = sem[TagAntiReplaySeed]
    val skr1 = sem[TagSessionKeyR1]
    val r2 = sem[TagR2]
    val r1Int = sem[TagSessionKeyR1Integrity]
    if (antiReplay == null || antiReplay.size != 16 || skr1 == null || skr1.size != 112 ||
        r2 == null || r2.size != 21 || r1Int == null || r1Int.size != 16
    ) {
        fail("kotone: SPC missing required session TLLVs")
    }
    val dec = verifySessionKeyR1(r2, skr1, r1Int)
    if (!dec.Valid) fail("kotone: SessionKeyR1 integrity mismatch")
    return SPCMaterials(
        SPCK = spck.copyOf(),
        DataIV = dataIV,
        AntiReplaySeed = antiReplay,
        R2 = r2,
        DASk = dec.DASk,
        SK = dec.SK,
        HU = dec.HU,
        R1 = dec.R1,
        R1Integrity = dec.Integrity,
        AssetID = (sem[TagAssetID] ?: ByteArray(0)).decodeToString(),
        MediaPlaybackHex = hexEncode(sem[TagMediaPlaybackState] ?: ByteArray(0)),
    )
}
