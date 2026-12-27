package dev.mochiplay.applemusic.playready

/** One decrypted PlayReady content key extracted from an XMR license. */
data class PlayReadyKey(
    val kid: ByteArray, // canonical 16-byte UUID (big-endian)
    val kidString: String, // hyphenated UUID string
    val key: ByteArray, // 16-byte content encryption key (CK)
    val integrityKey: ByteArray, // 16-byte content integrity key (CI)
    val keyType: Int, // e.g. XMR_KEY_TYPE_AES_CTR, XMR_KEY_TYPE_AES_CBC
    val cipherType: Int, // e.g. XMR_CIPHER_ECC256, XMR_CIPHER_ECC256_VIA_SYMMETRIC
)

/** Protocol constant XORed with the wrapped key during ECC-256-via-symmetric unwrap. */
private val xmrMagicConstantZero = byteArrayOf(
    0x7e, 0xe9.toByte(), 0xed.toByte(), 0x4a, 0xf7.toByte(), 0x73, 0x22, 0x4f,
    0x00, 0xb8.toByte(), 0xea.toByte(), 0x7e, 0xfb.toByte(), 0x02, 0x7c, 0xbb.toByte(),
)

/**
 * Parses a binary PlayReady XMR license and decrypts its ECC-P256
 * ElGamal-wrapped content keys using [encKey].
 */
fun parseXMR(raw: ByteArray, encKey: P256PrivateKey): List<PlayReadyKey> = parseXMR(raw, encKey, false)

internal fun parseXMR(raw: ByteArray, encKey: P256PrivateKey, allowPadding: Boolean): List<PlayReadyKey> {
    val result = scanXmr(raw, allowPadding)
    val scan = result.scan
    val deviceKeyRaw = scan.deviceKeyRaw ?: throw IllegalArgumentException("playready: XMR license missing ECCDeviceKey object")
    val deviceKey = try {
        decodeP256Point(deviceKeyRaw)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("playready: XMR ECCDeviceKey: ${e.message}")
    }
    if (scan.contentKeys.isEmpty()) throw IllegalArgumentException("playready: XMR license contains no content keys")
    if (deviceKey != encKey.public) {
        throw IllegalArgumentException("playready: XMR ECCDeviceKey does not match device encryption key")
    }
    val signature = scan.signature ?: throw IllegalArgumentException("playready: XMR license missing Signature object")
    if (scan.sigOffset < 0 || scan.sigOffset > raw.size) {
        throw IllegalArgumentException("playready: invalid XMR signature offset")
    }
    val prefix = raw.copyOfRange(0, scan.sigOffset)
    val keys = ArrayList<PlayReadyKey>(scan.contentKeys.size)
    for (ck in scan.contentKeys) {
        keys.add(decryptXmrContentKey(prefix, signature, scan.auxKey, ck, encKey))
    }
    return keys
}

private fun decryptXmrContentKey(
    prefix: ByteArray,
    signature: ByteArray,
    auxKey: ByteArray?,
    ck: PrXmrContentKey,
    encKey: P256PrivateKey,
): PlayReadyKey {
    when (ck.cipherType) {
        XMR_CIPHER_ECC256, XMR_CIPHER_ECC256_WITH_KZ, XMR_CIPHER_ECC256_VIA_SYMMETRIC -> Unit
        else -> throw IllegalArgumentException(
            "playready: unsupported XMR cipher_type 0x${ck.cipherType.toString(16).padStart(4, '0')}"
        )
    }
    if (ck.encrypted.size < 128) throw IllegalArgumentException("playready: truncated XMR ElGamal ciphertext")
    val decrypted = try {
        elgamalDecrypt(encKey, ck.encrypted.copyOfRange(0, 128))
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("playready: unwrap XMR content key: ${e.message}")
    }
    if (decrypted.size != 32) throw IllegalArgumentException("playready: unexpected XMR decrypted key length")
    var ci = decrypted.copyOfRange(0, 16)
    var contentKey = decrypted.copyOfRange(16, 32)

    if (auxKey != null) {
        ci = deinterleaveEven(decrypted)
        contentKey = deinterleaveOdd(decrypted)
    }
    if (ck.cipherType == XMR_CIPHER_ECC256_VIA_SYMMETRIC) {
        if (auxKey == null) throw IllegalArgumentException("playready: ECC_256_VIA_SYMMETRIC license missing AuxKey object")
        if (ck.encrypted.size < 176) throw IllegalArgumentException("playready: truncated XMR symmetric wrapped content key")
        val ck0 = contentKey
        val rgbKey = xorBytes(ck0, xmrMagicConstantZero)
        val contentKeyPrime = prAesEcbEncrypt(ck0, rgbKey)
        val uplinkXKey = prAesEcbEncrypt(contentKeyPrime, auxKey)
        val secondaryKey = prAesEcbEncrypt(ck0, ck.encrypted.copyOfRange(128, 144))
        var leaf = ck.encrypted.copyOfRange(144, 176)
        leaf = prAesEcbEncrypt(uplinkXKey, leaf)
        leaf = prAesEcbEncrypt(secondaryKey, leaf)
        ci = leaf.copyOfRange(0, 16)
        contentKey = leaf.copyOfRange(16, 32)
    }

    val wantMac = prAesCmac(ci, prefix)
    if (!wantMac.contentEquals(signature)) {
        throw IllegalArgumentException("playready: XMR integrity signature mismatch")
    }

    val kid = swapGuidEndian(ck.kidLe)
    return PlayReadyKey(
        kid = kid,
        kidString = formatUuid(kid),
        key = contentKey.copyOf(),
        integrityKey = ci.copyOf(),
        keyType = ck.keyType,
        cipherType = ck.cipherType,
    )
}

private fun deinterleaveEven(b: ByteArray): ByteArray {
    val out = ByteArray(16)
    for (i in out.indices) out[i] = b[2 * i]
    return out
}

private fun deinterleaveOdd(b: ByteArray): ByteArray {
    val out = ByteArray(16)
    for (i in out.indices) out[i] = b[2 * i + 1]
    return out
}

private fun xorBytes(a: ByteArray, b: ByteArray): ByteArray {
    val out = ByteArray(a.size)
    for (i in a.indices) {
        val bb = if (i < b.size) b[i].toInt() else 0
        out[i] = (a[i].toInt() xor bb).toByte()
    }
    return out
}
