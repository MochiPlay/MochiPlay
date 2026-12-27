package dev.mochiplay.applemusic.account

import java.security.MessageDigest

const val provStateSize: Int = 384
const val provStorePktLen: Int = 260
const val provGSAPktLen: Int = 276
const val provChallengeMin: Int = 324
val provPTMMarker: UInt = 0xED9281D8u

val platformMac: UInt = 1u
val platformWindows: UInt = 2u
val platformAndroid: UInt = 4u

/** 84 random bytes embedded in a provisioning start body. */
class BodyEntropy(
    val sessionRandom: ByteArray, // 32B
    val firstNonce: ByteArray,    // 20B
    val secondNonce: ByteArray,   // 20B
    val padding: ByteArray,       // 12B
) {
    fun validateLengths() {
        if (sessionRandom.size != 32 || firstNonce.size != 20 || secondNonce.size != 20 || padding.size != 12) {
            throw IllegalArgumentException("auth: invalid bodyEntropy lengths")
        }
    }
}
/** Reference (Go) lowercase type name. */
typealias bodyEntropy = BodyEntropy

class ProvMatrixColumn(val sourceByte: Int, val rowMask: Int, val columnMap: ByteArray)
class ProvMatrixCodec(val offset: Int, val basisOffset: ByteArray, val columns: Array<ProvMatrixColumn>)

class ResponseKeyParams(
    val inputMatrixCodecs: Array<ProvMatrixCodec>,
    val encodedKeyMaps: Array<ByteArray>,
    val decodedKeyMaps: Array<ByteArray>,
    val roundKeyMasks: ByteArray,
)

class SpimParams(val key: ByteArray, val iv: ByteArray)
typealias spimParams = SpimParams

class SelectorParams(val key: ByteArray, val iv: ByteArray, val inputMask: ByteArray)

class ProvStartParams(
    val selector: SelectorParams,
    val hardware: ByteArray,
    val spim: SpimParams,
    val responseKey: ResponseKeyParams,
    val hashSuffix: ByteArray,
    val digestKey: ByteArray,
)

class ProvEndParams(
    val spim: SpimParams,
    val responseKey: ResponseKeyParams,
    val keyDerivationKey: ByteArray,
    val authKey: ByteArray,
)

private fun readProvMatrixCodec(r: ParamReader): ProvMatrixCodec {
    val offset = r.readByte()
    val basisOffset = r.read(8)
    val columns = Array(8) {
        val sourceByte = r.readByte()
        val rowMask = r.readByte()
        val columnMap = r.read(8)
        ProvMatrixColumn(sourceByte, rowMask, columnMap)
    }
    return ProvMatrixCodec(offset, basisOffset, columns)
}

private fun readResponseKeyParams(r: ParamReader): ResponseKeyParams {
    val codecs = Array(4) { readProvMatrixCodec(r) }
    val encoded = Array(4) { r.read(8) }
    val decoded = Array(4) { r.read(8) }
    val masks = r.read(176)
    return ResponseKeyParams(codecs, encoded, decoded, masks)
}

fun parseProvStartParams(): ProvStartParams {
    val r = ParamReader(AccountTables.adiParamRequestData)
    val key = r.read(16)
    val iv = r.read(16)
    val inputMask = r.read(16)
    val hardware = r.read(272)
    val spim = SpimParams(r.read(16), r.read(16))
    val responseKey = readResponseKeyParams(r)
    val hashSuffix = r.read(24)
    val digestKey = r.read(16)
    if (r.cursor != 988) throw IllegalArgumentException("auth: request params cursor ${r.cursor} != 988")
    return ProvStartParams(SelectorParams(key, iv, inputMask), hardware, spim, responseKey, hashSuffix, digestKey)
}

fun parseProvEndParams(): ProvEndParams {
    val r = ParamReader(AccountTables.adiParamEndData)
    val spim = SpimParams(r.read(16), r.read(16))
    val responseKey = readResponseKeyParams(r)
    val keyDerivationKey = r.read(16)
    val authKey = r.read(16)
    if (r.cursor != r.data.size) throw IllegalArgumentException("auth: unread bytes in end parameters")
    return ProvEndParams(spim, responseKey, keyDerivationKey, authKey)
}

/** Inverts an 8x8 GF(2) linear map given by its basis images. */
fun invertByteMap(basis: ByteArray): ByteArray {
    val rows = IntArray(8)
    for (row in 0 until 8) {
        var value = 1 shl (8 + row)
        for (col in 0 until 8) {
            if ((basis[col].adiU8() and (1 shl row)) != 0) value = value or (1 shl col)
        }
        rows[row] = value
    }
    for (col in 0 until 8) {
        var pivot = col
        while (pivot < 8 && (rows[pivot] and (1 shl col)) == 0) pivot++
        if (pivot == 8) throw IllegalArgumentException("auth: singular linear map")
        val tmp = rows[col]; rows[col] = rows[pivot]; rows[pivot] = tmp
        for (row in 0 until 8) {
            if (row != col && (rows[row] and (1 shl col)) != 0) rows[row] = rows[row] xor rows[col]
        }
    }
    val inv = ByteArray(8)
    for (col in 0 until 8) {
        for (row in 0 until 8) {
            if ((rows[row] and (1 shl (8 + col))) != 0) {
                inv[col] = (inv[col].adiU8() or (1 shl row)).toByte()
            }
        }
    }
    return inv
}

/**
 * Decodes the 240-byte SPIM material, verifies the round keys form an AES-128 schedule,
 * and returns the 16-byte response key.
 */
fun decodeResponseKey(material: ByteArray, p: ResponseKeyParams): ByteArray {
    require(material.size == 240) { "auth: expected 240B SPIM material, got ${material.size}" }
    val encMat = material.copyOfRange(176, 240)
    val inverses = Array(4) { ByteArray(8) }
    for (idx in 0 until 4) {
        val mc = p.inputMatrixCodecs[idx]
        val basis = mc.basisOffset.copyOf()
        for (col in mc.columns) {
            if (col.sourceByte >= encMat.size) throw IllegalArgumentException("auth: invalid SPIM matrix source byte")
            val img = AdiAes.applyLinear(col.columnMap, encMat[col.sourceByte].adiU8())
            for (bit in 0 until 8) {
                if (((col.rowMask ushr bit) and 1) != 0) {
                    basis[bit] = ((basis[bit].adiU8()) xor img).toByte()
                }
            }
        }
        inverses[idx] = invertByteMap(basis)
    }
    val sched = Array(11) { ByteArray(16) }
    for (pos in 0 until 176) {
        val row = pos % 4
        val encoded = AdiAes.applyLinear(p.encodedKeyMaps[row], material[pos].adiU8()) xor p.roundKeyMasks[pos].adiU8()
        val decoded = AdiAes.applyLinear(inverses[row], encoded)
        sched[pos / 16][pos % 16] = AdiAes.applyLinear(p.decodedKeyMaps[row], decoded).toByte()
    }
    val expanded = AdiAes.expandAES128Key(sched[0])
    for (r in 0 until 11) {
        for (i in 0 until 16) {
            if (expanded[r][i] != sched[r][i]) {
                throw IllegalArgumentException("auth: SPIM response round keys do not form an AES-128 schedule")
            }
        }
    }
    return sched[0]
}

/** Decrypts the 240-byte SPIM ciphertext with the CBC-style XOR feedback. */
fun decodeSPIMMaterial(ct: ByteArray, p: SpimParams): ByteArray {
    require(ct.size == 240) { "auth: expected 240B SPIM ciphertext, got ${ct.size}" }
    var prev = p.iv.copyOf()
    val out = ByteArray(240)
    for (off in 0 until 240 step 16) {
        val blk = ct.copyOfRange(off, off + 16)
        val pt = AdiAes.aesBlockDecrypt(p.key, blk)
        for (i in 0 until 16) out[off + i] = (pt[i].adiU8() xor prev[i].adiU8()).toByte()
        prev = blk
    }
    return out
}

/** In-place 1536-step provisioning state mixer. */
fun provMixState(state: ByteArray, distanceForward: Boolean) {
    require(state.size == provStateSize) { "auth: expected $provStateSize-byte provisioning state" }
    for (i in 0 until 1536) {
        val first: Int
        val second: Int
        val third: Int
        if (distanceForward) {
            first = state[(i + provStateSize - 13) % provStateSize].adiU8()
            second = state[(i + provStateSize - 57) % provStateSize].adiU8()
            third = state[(i + provStateSize - 155) % provStateSize].adiU8()
        } else {
            // Go: (uint32(i)-13)%384 etc. — uint32 underflow is part of the reference.
            val u = i.toUInt()
            first = state[((u - 13u) % provStateSize.toUInt()).toInt()].adiU8()
            second = state[((u - 57u) % provStateSize.toUInt()).toInt()].adiU8()
            third = state[((u - 155u) % provStateSize.toUInt()).toInt()].adiU8()
        }
        val slot = i % provStateSize
        val v = state[slot].adiU8()
        val next = ((v xor provRotl8(first, 3)) + provRotl8(second, 5) - provRotl8(third, 7)) and 0xFF
        state[slot] = next.toByte()
    }
}

/** Derives the 80..256-byte provisioning hardware seed from the 20-byte hash and 128-byte params. */
fun makeProvisioningHardwareSeed(hwHash: ByteArray, params: ByteArray): ByteArray {
    require(hwHash.size == 20) { "auth: expected 20B hardware hash" }
    require(params.size == 128) { "auth: expected 128B hardware seed params" }
    var lenSum = 43
    for (i in 0 until 146) {
        lenSum = (lenSum + 14 * (hwHash[i % 20].adiU8() % 177)) % 177
    }
    val out = ByteArray(80 + lenSum) { 0xE5.toByte() }
    val state = ByteArray(provStateSize) { hwHash[it % 20] }
    provMixState(state, true)
    adjustHardwareSeed(state, out, params)
    val size = out.size
    for (i in 0 until provStateSize) out[i % size] = (out[i % size].adiU8() xor state[i].adiU8()).toByte()
    for (i in 0 until 256) {
        val first = out[(i + size - (7 % size)) % size].adiU8()
        val second = out[(i + size - (37 % size)) % size].adiU8()
        val third = out[(i + size - (177 % size)) % size].adiU8()
        out[i % size] = (out[i % size].adiU8() xor provRotl8(first, 1) xor provRotl8(second, 6) xor
            provRotl8(third, 5)).toByte()
    }
    for (i in out.indices) out[i] = (out[i].adiU8() - 0x92).toByte()
    return out
}

/** Mixes the 80..256-byte seed into 20..60 bytes using the 128-byte hardware mixer params. */
fun mixProvisioningHardwareSeed(data: ByteArray, params: ByteArray): ByteArray {
    require(data.size in 80..256) { "auth: expected 80..256B seed" }
    require(params.size == 128) { "auth: expected 128B hardware mixer params" }
    val n = data.size
    var lenSum = 11
    for (i in 0 until n + 172) {
        val dec = (data[i % n].adiU8() + 0x92) and 0xFF
        lenSum = (lenSum + 34 * (dec % 41)) % 41
    }
    val out = ByteArray(20 + lenSum) { 0x87.toByte() }
    val state = ByteArray(provStateSize) { ((data[it % n].adiU8() + 0x92) and 0xFF).toByte() }
    provMixState(state, false)
    adjustHardwareMixer(state, out, params)
    val size = out.size
    for (i in 0 until provStateSize) out[i % size] = (out[i % size].adiU8() xor state[i].adiU8()).toByte()
    for (i in 0 until 256) {
        val u = i.toUInt()
        val first = out[((u - 7u) % size.toUInt()).toInt()].adiU8()
        val second = out[((u - 37u) % size.toUInt()).toInt()].adiU8()
        val third = out[((u - 177u) % size.toUInt()).toInt()].adiU8()
        out[i % size] = (out[i % size].adiU8() xor provRotl8(first, 1) xor provRotl8(second, 6) xor
            provRotl8(third, 5)).toByte()
    }
    return out
}

/** Computes the 20-byte hardware digest from hardwareHash and 256-byte params. */
fun makeProvisioningHardwareDigest(hwHash: ByteArray, params256: ByteArray): ByteArray {
    require(params256.size == 256) { "auth: expected 256B hardware params" }
    val seed = makeProvisioningHardwareSeed(hwHash, params256.copyOfRange(0, 128))
    val mixed = mixProvisioningHardwareSeed(seed, params256.copyOfRange(128, 256))
    return MessageDigest.getInstance("SHA-1").digest(mixed)
}

/** Encrypts the 32-byte provisioning input with CBC + input mask. */
fun encryptProvInput(data: ByteArray, key: ByteArray, iv: ByteArray, inputMask: ByteArray): ByteArray {
    require(data.size == 32) { "auth: expected 32B provisioning input" }
    require(iv.size >= 16 && inputMask.size >= 16) { "auth: expected 16B IV and input mask" }
    var prev = iv.copyOfRange(0, 16)
    val out = ByteArray(32)
    for (off in 0 until 32 step 16) {
        val blk = ByteArray(16) { i ->
            (data[off + i].adiU8() xor inputMask[i].adiU8() xor prev[i].adiU8()).toByte()
        }
        val enc = AdiAes.aesBlockEncrypt(key, blk)
        prev = enc
        enc.copyInto(out, off)
    }
    return out
}

/** Takes the first 32 nonzero bytes as provisioning selector entropy. */
fun takeSelectorEntropy(randomBytes: ByteArray): ByteArray {
    val out = ByteArray(32)
    var count = 0
    for (b in randomBytes) {
        if (b != 0.toByte()) {
            out[count++] = b
            if (count == 32) return out
        }
    }
    throw IllegalArgumentException("auth: provisioning selector needs 32 nonzero random bytes")
}

/** True when pkt has one of the four valid PTM endpoints sizes/framing markers. */
fun hasEndPacketFormat(pkt: ByteArray): Boolean {
    when (pkt.size) {
        311, 375, 487, 503 -> {}
        else -> return false
    }
    val ver = adiReadU32BE(pkt, 0)
    val payloadSize = adiReadU32BE(pkt, 20)
    val marker = adiReadU32BE(pkt, pkt.size - 31)
    return ver == 4u && payloadSize.toLong() == (pkt.size - 55).toLong() && marker == provPTMMarker
}

/** AES-encrypts the first 16 bytes of a 20-byte SHA-1 digest; appends the remaining 4 bytes. */
fun transformEndDigest(digest: ByteArray, key: ByteArray): ByteArray {
    require(digest.size >= 20) { "auth: end digest must be at least 20 bytes" }
    val enc = AdiAes.aesBlockEncrypt(key, digest.copyOfRange(0, 16))
    val out = ByteArray(20)
    enc.copyInto(out, 0)
    digest.copyInto(out, 16, 16, 20)
    return out
}

/** Verifies the PTM packet's framing and trailing 20-byte authentication tag. */
fun verifyEndPacket(pkt: ByteArray, authKey: ByteArray): Boolean {
    if (!hasEndPacketFormat(pkt)) return false
    val sum = MessageDigest.getInstance("SHA-1").digest(pkt.copyOfRange(4, pkt.size - 27))
    val exp = try {
        transformEndDigest(sum, authKey)
    } catch (_: IllegalArgumentException) {
        return false
    }
    return adiConstantTimeEquals(exp, pkt.copyOfRange(pkt.size - 27, pkt.size - 7))
}

internal fun adiConstantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var diff = 0
    for (i in a.indices) diff = diff or ((a[i].adiU8()) xor (b[i].adiU8()))
    return diff == 0
}

/** Verifies the 347-byte SPIM challenge framing and its trailing authentication tag. */
fun verifyChallenge(spim: ByteArray, authKey: ByteArray): Boolean {
    if (spim.size != 347) return false
    if (adiReadU32BE(spim, 0) != 4u || adiReadU32BE(spim, 4) != 240u ||
        adiReadU32BE(spim, 264) != 52u || adiReadU32BE(spim, 268) != 4u ||
        adiReadU32BE(spim, 320) != provPTMMarker) return false
    val sum = MessageDigest.getInstance("SHA-1").digest(spim.copyOfRange(4, 324))
    val tag = try {
        transformEndDigest(sum, authKey)
    } catch (_: IllegalArgumentException) {
        return false
    }
    return adiConstantTimeEquals(tag, spim.copyOfRange(324, 344))
}

private fun sha256Parts(vararg parts: ByteArray): ByteArray {
    val md = MessageDigest.getInstance("SHA-256")
    for (p in parts) md.update(p)
    return md.digest()
}

private fun decryptCbcXor(ptm: ByteArray, payloadKey: ByteArray): ByteArray {
    val size = ptm.size - 55
    val payload = ByteArray(size)
    var prev = ptm.copyOfRange(4, 20)
    for (off in 0 until size step 16) {
        val blk = ptm.copyOfRange(24 + off, 24 + off + 16)
        val pt = AdiAes.aesBlockDecrypt(payloadKey, blk)
        val n = minOf(16, size - off)
        for (i in 0 until n) payload[off + i] = (pt[i].adiU8() xor prev[i].adiU8()).toByte()
        prev = blk
    }
    return payload
}

private fun derivePayloadKey(end: ProvEndParams, material: ByteArray, trustKey: ByteArray): ByteArray {
    val respKey = decodeResponseKey(material, end.responseKey)
    val inter = AdiAes.aesBlockEncrypt(respKey, trustKey)
    return AdiAes.aesBlockEncrypt(end.keyDerivationKey, inter)
}

/** StartProvisioning -> EndProvisioning handshake that builds a 272-byte Store ADI StateBody. */
class StoreProvisioningSession internal constructor(
    private val challenge: ByteArray,
    private val startBody: ByteArray,
    private val packet: ByteArray,
) {
    /** Returns a copy of the 260-byte clientData packet for amd-finish-provisioning. */
    fun request(): ByteArray = packet.copyOf()
    fun Request(): ByteArray = request()

    /** Decrypts settingInfo (PTM) with transportKey (trustKey) and returns a Store StateBody. */
    fun finish(ptm: ByteArray, trustKey: ByteArray): StateBody {
        require(trustKey.size == 16) { "auth: transport key must be 16 bytes" }
        val end = parseProvEndParams()
        if (!verifyEndPacket(ptm, end.authKey)) throw IllegalArgumentException("auth: PTM packet framing or authentication is invalid")
        val material = decodeSPIMMaterial(challenge.copyOfRange(8, 248), end.spim)
        val payloadKey = derivePayloadKey(end, material, trustKey)
        val payload = decryptCbcXor(ptm, payloadKey)
        require(payload.size == 320) { "auth: unsupported store provisioning payload length ${payload.size}" }
        if (adiReadU32BE(payload, 0) != 272u || adiReadU32BE(payload, 276) != 32u) {
            throw IllegalArgumentException("auth: unsupported store provisioning payload fields")
        }
        if (!adiConstantTimeEquals(startBody.copyOfRange(40, 72), payload.copyOfRange(280, 312))) {
            throw IllegalArgumentException("auth: store response belongs to a different start session")
        }
        val sb = StateBody(
            PROFILE_STORE,
            startBody.copyOfRange(72, 132),
            payload.copyOfRange(4, 276),
            startBody.copyOfRange(4, 36),
            ByteArray(8),
        )
        sb.validate()
        return sb
    }

    fun Finish(ptm: ByteArray, trustKey: ByteArray): StateBody = finish(ptm, trustKey)
}

/** Creates a Store provisioning session and its 260-byte clientData request. */
fun newStoreProvisioningSession(
    challenge: ByteArray,
    selectorRandom: ByteArray,
    hwHash: ByteArray,
    entropy: BodyEntropy,
    nonce: ByteArray,
    unixSeconds: UInt,
): StoreProvisioningSession {
    require(nonce.size == 16 && hwHash.size == 20) { "auth: nonce must be 16B and hardware_hash 20B" }
    entropy.validateLengths()
    require(challenge.size >= provChallengeMin) { "auth: provisioning challenge truncated" }
    if (adiReadU32BE(challenge, 0) != 4u || adiReadU32BE(challenge, 4) != 240u ||
        adiReadU32BE(challenge, 264) != 52u || adiReadU32BE(challenge, 268) != 4u) {
        throw IllegalArgumentException("auth: unsupported provisioning challenge layout")
    }
    val start = parseProvStartParams()
    val sourceKey = AccountTables.adiParamRequestData.copyOfRange(988, 1004)
    val sourceIV = AccountTables.adiParamRequestData.copyOfRange(1004, 1020)
    val selected = takeSelectorEntropy(selectorRandom)
    val zeroMask = ByteArray(16)
    val selIn = encryptProvInput(selected, sourceKey, sourceIV, zeroMask)
    for (i in selIn.indices) selIn[i] = (selIn[i].adiU8() xor start.selector.inputMask[i % 16].adiU8()).toByte()
    val encMat = encryptProvInput(selIn, start.selector.key, start.selector.iv, start.selector.inputMask)
    val hwDigest = makeProvisioningHardwareDigest(hwHash, start.hardware.copyOfRange(0, 256))
    val hwEnc = AdiAes.aesBlockEncrypt(start.hardware.copyOfRange(256, 272), hwDigest.copyOfRange(0, 16))
    val hwTag = ByteArray(20)
    hwEnc.copyInto(hwTag, 0)
    hwDigest.copyInto(hwTag, 16, 16, 20)

    val startBody = ByteArray(160)
    adiWriteU32BE(startBody, 0, 32u)
    encMat.copyInto(startBody, 4)
    adiWriteU32BE(startBody, 36, 32u)
    entropy.sessionRandom.copyInto(startBody, 40)
    hwTag.copyInto(startBody, 72)
    entropy.firstNonce.copyInto(startBody, 92)
    entropy.secondNonce.copyInto(startBody, 112)
    for (i in 0 until 8) startBody[132 + i] = 0xFF.toByte() // dsid = -1
    adiWriteU32BE(startBody, 140, unixSeconds)
    adiWriteU32BE(startBody, 144, 2u) // platform = 2
    entropy.padding.copyInto(startBody, 148)

    val material = decodeSPIMMaterial(challenge.copyOfRange(8, 248), start.spim)
    val respKey = decodeResponseKey(material, start.responseKey)
    var prev = nonce.copyOf()
    val ct = ByteArray(144)
    for (off in 0 until 144 step 16) {
        val blk = ByteArray(16) { i -> (prev[i].adiU8() xor startBody[off + i].adiU8()).toByte() }
        prev = AdiAes.aesBlockEncrypt(respKey, blk)
        prev.copyInto(ct, off)
    }
    val digParam = AdiAes.aesBlockDecrypt(start.digestKey, challenge.copyOfRange(248, 264))
    val tag = sha256Parts(ct, digParam, start.hashSuffix)

    val pkt = ByteArray(provStorePktLen)
    pkt[3] = 4
    nonce.copyInto(pkt, 4)
    pkt[23] = 144.toByte()
    ct.copyInto(pkt, 24)
    tag.copyInto(pkt, 168)
    challenge.copyInto(pkt, 200, 264, 324)
    return StoreProvisioningSession(challenge.copyOf(), startBody, pkt)
}

fun NewStoreProvisioningSession(
    challenge: ByteArray, selectorRandom: ByteArray, hwHash: ByteArray, entropy: BodyEntropy, nonce: ByteArray, unixSeconds: UInt,
): StoreProvisioningSession = newStoreProvisioningSession(challenge, selectorRandom, hwHash, entropy, nonce, unixSeconds)

/** Returns the secondary size for a GrandSlam provisioning platform (1=Mac 400, 2=Windows 208, 4=Android 384). */
fun gsaSecondarySizeForPlatform(platform: UInt): Int? = when (platform) {
    platformMac -> 400
    platformWindows -> windowsSecondarySize
    platformAndroid -> 384
    else -> null
}

/** StartProvisioning -> EndProvisioning handshake that builds a GrandSlam (Mac/Windows/Android) ADI StateBody. */
class GrandSlamProvisioningSession internal constructor(
    private val challenge: ByteArray,
    private val platform: UInt,
    private val startBody: ByteArray,
    private val packet: ByteArray,
) {
    fun request(): ByteArray = packet.copyOf()
    fun Request(): ByteArray = request()

    fun finish(ptm: ByteArray, trustKey: ByteArray): StateBody {
        require(trustKey.size == 16) { "auth: trust key must be 16 bytes" }
        val end = parseProvEndParams()
        if (!verifyEndPacket(ptm, end.authKey)) throw IllegalArgumentException("auth: PTM packet framing or authentication is invalid")
        val material = decodeSPIMMaterial(challenge.copyOfRange(8, 248), end.spim)
        val payloadKey = derivePayloadKey(end, material, trustKey)
        val payload = decryptCbcXor(ptm, payloadKey)
        val platformValue = adiReadU32BE(startBody, 144)
        val secSize = gsaSecondarySizeForPlatform(platformValue)
        if (secSize == null || payload.size != secSize + 48) {
            throw IllegalArgumentException("auth: unsupported GrandSlam provisioning payload length ${payload.size}")
        }
        if (adiReadU32BE(payload, 0) != secSize.toUInt() || adiReadU32BE(payload, secSize + 4) != 32u) {
            throw IllegalArgumentException("auth: unsupported GrandSlam provisioning payload fields")
        }
        if (!adiConstantTimeEquals(startBody.copyOfRange(40, 72), payload.copyOfRange(secSize + 8, secSize + 40))) {
            throw IllegalArgumentException("auth: GrandSlam response belongs to a different start session")
        }
        val sb = StateBody(
            profileGrandSlam,
            startBody.copyOfRange(72, 132),
            payload.copyOfRange(4, 4 + secSize),
            startBody.copyOfRange(4, 36),
            ByteArray(8),
        )
        sb.validate()
        return sb
    }

    fun Finish(ptm: ByteArray, trustKey: ByteArray): StateBody = finish(ptm, trustKey)
}

/** Creates a GrandSlam provisioning session and its 276-byte CPIM request. */
fun newGrandSlamProvisioningSession(
    challenge: ByteArray,
    selectorRandom: ByteArray,
    hwHash: ByteArray,
    entropy: BodyEntropy,
    nonce: ByteArray,
    unixSeconds: UInt,
    platform: UInt,
): GrandSlamProvisioningSession {
    if (gsaSecondarySizeForPlatform(platform) == null) {
        throw IllegalArgumentException("auth: unsupported GrandSlam provisioning platform $platform")
    }
    require(nonce.size == 16 && hwHash.size == 20) { "auth: nonce must be 16B and hardware_hash 20B" }
    entropy.validateLengths()
    val end = parseProvEndParams()
    if (!verifyChallenge(challenge, end.authKey)) {
        throw IllegalArgumentException("auth: SPIM challenge framing or authentication is invalid")
    }
    val start = parseProvStartParams()
    val sourceKey = AccountTables.adiParamRequestData.copyOfRange(988, 1004)
    val sourceIV = AccountTables.adiParamRequestData.copyOfRange(1004, 1020)
    val selected = takeSelectorEntropy(selectorRandom)
    val zeroMask = ByteArray(16)
    val selIn = encryptProvInput(selected, sourceKey, sourceIV, zeroMask)
    for (i in selIn.indices) selIn[i] = (selIn[i].adiU8() xor start.selector.inputMask[i % 16].adiU8()).toByte()
    val encMat = encryptProvInput(selIn, start.selector.key, start.selector.iv, start.selector.inputMask)
    val hwDigest = makeProvisioningHardwareDigest(hwHash, start.hardware.copyOfRange(0, 256))
    val hwEnc = AdiAes.aesBlockEncrypt(start.hardware.copyOfRange(256, 272), hwDigest.copyOfRange(0, 16))
    val hwTag = ByteArray(20)
    hwEnc.copyInto(hwTag, 0)
    hwDigest.copyInto(hwTag, 16, 16, 20)

    val startBody = ByteArray(160)
    adiWriteU32BE(startBody, 0, 32u)
    encMat.copyInto(startBody, 4)
    adiWriteU32BE(startBody, 36, 32u)
    entropy.sessionRandom.copyInto(startBody, 40)
    hwTag.copyInto(startBody, 72)
    entropy.firstNonce.copyInto(startBody, 92)
    entropy.secondNonce.copyInto(startBody, 112)
    for (i in 0 until 8) startBody[132 + i] = 0xFF.toByte()
    startBody[139] = 0xFE.toByte() // dsid = -2
    adiWriteU32BE(startBody, 140, unixSeconds)
    adiWriteU32BE(startBody, 144, platform)
    entropy.padding.copyInto(startBody, 148)

    val material = decodeSPIMMaterial(challenge.copyOfRange(8, 248), start.spim)
    val respKey = decodeResponseKey(material, start.responseKey)
    var prev = nonce.copyOf()
    val ct = ByteArray(160)
    for (off in 0 until 160 step 16) {
        val blk = ByteArray(16) { i -> (prev[i].adiU8() xor startBody[off + i].adiU8()).toByte() }
        prev = AdiAes.aesBlockEncrypt(respKey, blk)
        prev.copyInto(ct, off)
    }
    val digParam = AdiAes.aesBlockDecrypt(start.digestKey, challenge.copyOfRange(248, 264))
    val tag = sha256Parts(ct, digParam, start.hashSuffix)

    val pkt = ByteArray(provGSAPktLen)
    pkt[3] = 5
    nonce.copyInto(pkt, 4)
    pkt[23] = 160.toByte()
    ct.copyInto(pkt, 24)
    tag.copyInto(pkt, 184)
    challenge.copyInto(pkt, 216, 264, 324)
    return GrandSlamProvisioningSession(challenge.copyOf(), platform, startBody, pkt)
}

fun NewGrandSlamProvisioningSession(
    challenge: ByteArray, selectorRandom: ByteArray, hwHash: ByteArray, entropy: BodyEntropy,
    nonce: ByteArray, unixSeconds: UInt, platform: UInt,
): GrandSlamProvisioningSession =
    newGrandSlamProvisioningSession(challenge, selectorRandom, hwHash, entropy, nonce, unixSeconds, platform)
