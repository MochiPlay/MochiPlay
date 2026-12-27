package dev.mochiplay.applemusic.fairplay

// Session key (DASk / SessionKeyR1) derivation, port of session_key.go.

private val dfuncTail27 = hexDecode(
    "80d35ce97a0fa845e68b34e1924700bd7e430cd9aa7f583516fbe4",
)

private val dfuncStage3Init = intArrayOf(
    0x05, 0x06, 0x89, 0x9e, 0xdf, 0xbe, 0x48, 0x1c, 0x97, 0x4f, 0x0a, 0xdd, 0x1b, 0x18, 0x72, 0xa5,
)

private val dfuncK3 = intArrayOf(
    0x2c, 0x27, 0x2c, 0xab, 0x2d, 0x8c, 0x32, 0xfc, 0xac, 0xb3, 0xa4, 0xaa, 0x37, 0x53, 0x45, 0x63,
)

private val dfuncStage3Sbox = intArrayOf(
    0xFD, 0x64, 0x21, 0x0E, 0xBA, 0x8C, 0xBF, 0xD7, 0xEE, 0x79, 0x86, 0x63, 0x16, 0x2B, 0xCD, 0x7A,
    0xF5, 0x25, 0xC0, 0x14, 0xA5, 0x80, 0x52, 0x0B, 0xDC, 0xD8, 0xB7, 0x13, 0x7E, 0xC1, 0x2F, 0x2A,
    0x56, 0x04, 0x1B, 0x4C, 0xF8, 0x54, 0x2E, 0xCE, 0x3B, 0xA8, 0xE8, 0xF1, 0x03, 0x6B, 0xED, 0xFE,
    0x58, 0x37, 0x87, 0xDA, 0x93, 0xB6, 0xC9, 0x50, 0x0F, 0xA1, 0x35, 0x60, 0x66, 0x72, 0x6A, 0xDF,
    0x32, 0x94, 0x42, 0xE3, 0x78, 0xE5, 0x5F, 0xB0, 0x19, 0xD9, 0xF0, 0x15, 0x17, 0xB1, 0xEA, 0xA9,
    0x71, 0x73, 0x0D, 0x77, 0x31, 0x92, 0xCC, 0x44, 0xE2, 0xF9, 0x7C, 0x05, 0x9E, 0x97, 0x9D, 0xC8,
    0xC3, 0x06, 0x5D, 0x43, 0x5C, 0x85, 0x6F, 0xBC, 0x3D, 0xF3, 0xD2, 0xAB, 0x09, 0x00, 0x5B, 0x51,
    0x1C, 0xB8, 0x5A, 0xE4, 0x83, 0x38, 0xC2, 0xD3, 0xA7, 0x26, 0x8E, 0x70, 0xC7, 0x18, 0xCB, 0xBD,
    0x74, 0x2D, 0xBE, 0x7F, 0xEF, 0x57, 0xD1, 0x99, 0xE6, 0x6D, 0xE9, 0xD0, 0x9B, 0x40, 0xA3, 0xDD,
    0xCF, 0x90, 0x69, 0xCA, 0x48, 0xD4, 0xA6, 0xB9, 0x11, 0x8F, 0xB4, 0xAC, 0x7B, 0xD5, 0x59, 0xB2,
    0x84, 0x55, 0x67, 0x65, 0x91, 0x1E, 0x3F, 0x82, 0x1F, 0x1D, 0x07, 0x9F, 0x45, 0x8D, 0x34, 0xEB,
    0xE7, 0xC6, 0x88, 0x68, 0x36, 0x75, 0x53, 0x46, 0xAE, 0x89, 0xF7, 0x02, 0xF4, 0x41, 0x33, 0x98,
    0xC5, 0x12, 0xA4, 0xA2, 0xAD, 0x0A, 0x4D, 0x10, 0xB5, 0xFB, 0x08, 0xE0, 0x01, 0x95, 0x22, 0x3C,
    0xAF, 0x3E, 0x96, 0x29, 0x23, 0xFF, 0x49, 0xF6, 0xBB, 0xFA, 0xEC, 0x24, 0x9A, 0x0C, 0xE1, 0x20,
    0x6C, 0x61, 0x28, 0x9C, 0x2C, 0x76, 0xFC, 0xD6, 0x4E, 0xC4, 0x8B, 0xF2, 0x4F, 0x47, 0xDB, 0x4B,
    0x27, 0x4A, 0xDE, 0x30, 0x8A, 0xAA, 0x6E, 0xB3, 0x5E, 0x3A, 0xA0, 0x81, 0x39, 0x62, 0x7D, 0x1A,
)

/** Computes the 16-byte DASk = D(R2) from the 21-byte R2 value. */
fun dFunc(r2: ByteArray): ByteArray {
    if (r2.size != 21) fail("kotone: R2 must be 21 bytes, got ${r2.size}")
    val buf48 = ByteArray(48)
    r2.copyInto(buf48, 0, 0, 21)
    dfuncTail27.copyInto(buf48, 21)

    // Stage 1: H16 = SHA-1(R2 || TAIL27)[:16]
    val h16 = sha1(buf48).copyOfRange(0, 16)

    // Stage 3: 47-round 16-lane S-box state machine + final-byte XOR
    val st = dfuncStage3Init.copyOf()
    for (i in 0 until 47) {
        val c = u8(buf48[i])
        for (j in st.indices) st[j] = dfuncStage3Sbox[st[j] xor c]
    }
    val last = u8(buf48[47])
    for (j in st.indices) st[j] = st[j] xor last

    // Stage 5: AES-128-ECB(K3, H16) ^ S3
    val y = aesECBEncrypt(dfuncK3.map { it.toByte() }.toByteArray(), h16)
    val dask = ByteArray(16)
    for (i in 0 until 16) dask[i] = (u8(y[i]) xor st[i]).toByte()
    return dask
}

/** Derives 20-byte HU = SHA-1(config or default). */
fun deriveHUFromConfig(configHex: String): ByteArray {
    if (configHex.isNotEmpty()) {
        val cleaned = configHex.trim().lowercase().removePrefix("0x")
        return sha1(cleaned.uppercase().toByteArray(Charsets.UTF_8))
    }
    return sha1("0123456789ABCDEF".toByteArray(Charsets.UTF_8))
}

/** Holds optional overrides for [buildSessionKeyR1]. */
data class SessionKeyR1Params(
    val SK: ByteArray? = null,
    val HU: ByteArray? = null,
    val R1: ByteArray? = null,
    val IV: ByteArray? = null,
    val Integrity: ByteArray? = null,
    val Rand: FairPlayRandom? = null,
)

data class SessionKeyR1Pair(val SessionKeyR1: ByteArray, val Integrity: ByteArray)

/** Builds the 112-byte SessionKeyR1 and 16-byte SessionKeyR1Integrity. */
fun buildSessionKeyR1(r2: ByteArray, params: SessionKeyR1Params = SessionKeyR1Params()): SessionKeyR1Pair {
    if (r2.size != 21) fail("kotone: R2 must be 21 bytes, got ${r2.size}")
    val sk = params.SK ?: fillRandom(params.Rand, 16)
    val hu = params.HU ?: fillRandom(params.Rand, 20)
    val r1 = params.R1 ?: fillRandom(params.Rand, 44)
    val iv = params.IV ?: fillRandom(params.Rand, 16)
    val integ = params.Integrity ?: fillRandom(params.Rand, 16)
    if (sk.size != 16 || hu.size != 20 || r1.size != 44 || iv.size != 16 || integ.size != 16) {
        fail("kotone: invalid SessionKeyR1 component lengths")
    }

    val dask = dFunc(r2)
    val pt96 = ByteArray(96)
    sk.copyInto(pt96, 0, 0, 16)
    hu.copyInto(pt96, 16, 0, 20)
    r1.copyInto(pt96, 36, 0, 44)
    integ.copyInto(pt96, 80, 0, 16)

    val ct96 = aesCBCEncrypt(dask, iv, pt96)
    val out = ByteArray(112)
    iv.copyInto(out, 0, 0, 16)
    ct96.copyInto(out, 16)
    return SessionKeyR1Pair(out, integ.copyOf())
}

/** Holds the decrypted SessionKeyR1 fields. */
data class SessionKeyR1Decoded(
    val Valid: Boolean,
    val DASk: ByteArray,
    val SK: ByteArray,
    val HU: ByteArray,
    val R1: ByteArray,
    val Integrity: ByteArray,
)

/** Decrypts SessionKeyR1 with D(R2) and verifies trailing 16 bytes == integrity. */
fun verifySessionKeyR1(r2: ByteArray, skr1: ByteArray, integrity: ByteArray): SessionKeyR1Decoded {
    if (skr1.size != 112) fail("kotone: SessionKeyR1 must be 112 bytes, got ${skr1.size}")
    if (integrity.size != 16) fail("kotone: SessionKeyR1Integrity must be 16 bytes, got ${integrity.size}")
    val dask = dFunc(r2)
    val pt96 = aesCBCDecrypt(dask, skr1.copyOfRange(0, 16), skr1.copyOfRange(16, 112))
    return SessionKeyR1Decoded(
        Valid = pt96.copyOfRange(80, 96).contentEquals(integrity),
        DASk = dask,
        SK = pt96.copyOfRange(0, 16),
        HU = pt96.copyOfRange(16, 36),
        R1 = pt96.copyOfRange(36, 80),
        Integrity = pt96.copyOfRange(80, 96),
    )
}
