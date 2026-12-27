@file:OptIn(kotlin.ExperimentalUnsignedTypes::class)

package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive

/** Hiro device.json profile selector for the GrandSlam (Mac/Windows/Android) profiles. */
const val profileGrandSlam: ULong = 0xFFFFFFFFFFFFFFFEuL

// Type-accessible aliases for the two profile selectors. (The plain name `ProfileStore`
// is the pre-existing jvmMain profile-file helper object in ProfileStore.kt.)
const val PROFILE_STORE: ULong = 0xFFFFFFFFFFFFFFFFuL
const val PROFILE_GRANDSLAM: ULong = profileGrandSlam
const val ProfileStoreSelector: ULong = PROFILE_STORE

private val counterModuli: IntArray by lazy {
    AdiAes.xorshiftDecode32(intArrayOf(0xBFD6E222.toInt(), 0xAB5D4239.toInt(), 0x854D91DA.toInt(), 0xBDB8F5EE.toInt()), 0x3C0D2741u)
}
private val storeWordMask: ByteArray by lazy {
    AdiAes.xorshiftDecode8(byteArrayOf(0x7E, 0x20, 0xB9.toByte(), 0x8B.toByte()), 0xC84575C4u)
}

/** JSON representation compatible with Hiro's device.json (adi.go stateBodyJSON). */
@Serializable
data class StateBodyJson(
    @SerialName("profile") val profile: ULong,
    @SerialName("profile_data") val profileData: String,
    @SerialName("secondary") val secondary: String,
    @SerialName("encrypted_seed") val encryptedSeed: String,
    @SerialName("extra_data") val extraData: String,
    @SerialName("option") val option: Int? = null,
)

/** ADI profile state persisted inside Hiro device.json (adi.go StateBody). */
data class StateBody(
    val profile: ULong,
    val profileData: ByteArray,
    val secondary: ByteArray,
    val encryptedSeed: ByteArray,
    val extraData: ByteArray,
    val option: Int? = null,
) {
    /** Verifies StateBody invariants; throws IllegalArgumentException on mismatch. */
    fun validate() {
        when (profile) {
            PROFILE_STORE -> require(secondary.size == 272) {
                "auth: store profile requires 272-byte secondary, got ${secondary.size}"
            }
            profileGrandSlam -> require(secondary.size == 208 || secondary.size == 384 || secondary.size == 400) {
                "auth: grandslam profile requires 208, 384, or 400-byte secondary, got ${secondary.size}"
            }
            else -> throw IllegalArgumentException("auth: unsupported ADI profile 0x${profile.toString(16)}")
        }
        require(profileData.size == 60) { "auth: profile_data must be 60 bytes, got ${profileData.size}" }
        require(encryptedSeed.size == 32) { "auth: encrypted_seed must be 32 bytes, got ${encryptedSeed.size}" }
        require(extraData.size == 8) { "auth: extra_data must be 8 bytes, got ${extraData.size}" }
    }

    fun Validate() = validate()

    /** Decrypts the 32-byte ADI seed from [encryptedSeed]. */
    fun seed(): ByteArray {
        val p = getStateParams().seedCipher
        return decodeStateSeed(encryptedSeed, p.key, p.iv)
    }

    fun Seed(): ByteArray = seed()

    /** Converts StateBody to its Hiro-compatible JSON struct. */
    fun toJson(): StateBodyJson = StateBodyJson(
        profile = profile,
        profileData = AmEncoding.toHex(profileData),
        secondary = AmEncoding.toHex(secondary),
        encryptedSeed = AmEncoding.toHex(encryptedSeed),
        extraData = AmEncoding.toHex(extraData),
        option = option,
    )

    fun ToJSON(): StateBodyJson = toJson()
}

/** Parses a Hiro-compatible stateBodyJSON (adi.go stateBodyFromJSON). */
fun stateBodyFromJson(j: StateBodyJson): StateBody {
    val pd = decodeHexField(j.profileData, "profile_data")
    val sec = decodeHexField(j.secondary, "secondary")
    val seed = decodeHexField(j.encryptedSeed, "encrypted_seed")
    val extra = decodeHexField(j.extraData, "extra_data")
    return StateBody(j.profile, pd, sec, seed, extra, j.option).also { it.validate() }
}

fun StateBodyFromJson(j: StateBodyJson): StateBody = stateBodyFromJson(j)

/**
 * Parses the raw JSON token for `profile` the way Go's adiProfileID.UnmarshalJSON does:
 * null/blank => 0, a quoted string accepts Go base-0 integers (0x... hex, 0... octal,
 * plain decimal), an unquoted integer is decimal. Returns a ULong or throws
 * IllegalArgumentException with the reference error wording.
 */
fun parseAdiProfileId(field: String): ULong {
    val trimmed = field.trim()
    if (trimmed.isEmpty() || trimmed == "null") return 0uL
    if (trimmed.startsWith("\"")) {
        val raw = try {
            Json.parseToJsonElement(trimmed).jsonPrimitive.content.trim()
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("auth: invalid ADI profile $trimmed: ${e.message}", e)
        }
        if (raw.isEmpty()) return 0uL
        return parseGoUint(raw, 0)
            ?: throw IllegalArgumentException("auth: invalid ADI profile \"$raw\"")
    }
    return parseGoUint(trimmed, 10)
        ?: throw IllegalArgumentException("auth: invalid ADI profile $trimmed")
}

private fun parseGoUint(raw: String, base: Int): ULong? {
    var s = raw
    var radix = base
    if (radix == 0) {
        s = s.replace("_", "")
        radix = when {
            s.startsWith("0x", ignoreCase = true) -> { s = s.substring(2); 16 }
            s.startsWith("0b", ignoreCase = true) -> { s = s.substring(2); 2 }
            s.startsWith("0o", ignoreCase = true) -> { s = s.substring(2); 8 }
            s.startsWith("0") && s.length > 1 -> { s = s.substring(1); 8 }
            else -> 10
        }
    }
    if (s.startsWith("+")) s = s.substring(1)
    if (s.isEmpty()) return null
    return try {
        s.toULongOrNull(radix)
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun decodeHexField(hex: String, name: String): ByteArray = try {
    AmEncoding.fromHex(hex)
} catch (e: IllegalArgumentException) {
    throw IllegalArgumentException("auth: decode $name: ${e.message}", e)
}

/** Decrypts a 32-byte encrypted ADI seed using CBC-style block decrypt (adi.go decodeStateSeed). */
fun decodeStateSeed(ciphertext: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
    require(ciphertext.size == 32) { "auth: encrypted seed must be 32 bytes, got ${ciphertext.size}" }
    var prev = iv.copyOfRange(0, 16)
    val out = ByteArray(32)
    for (off in 0 until 32 step 16) {
        val blk = ciphertext.copyOfRange(off, off + 16)
        val pt = AdiAes.aesBlockDecrypt(key, blk)
        for (i in 0 until 16) {
            out[off + i] = ((pt[i].toInt() and 0xFF) xor (prev[i].toInt() and 0xFF)).toByte()
        }
        prev = blk
    }
    return out
}

// ---- Common OTP helpers ----

/** Expands a 20/32-byte digest into 64 bytes with the reference arithmetic byte recurrence. */
fun expandArithmeticDigest(digest: ByteArray): ByteArray {
    val n = digest.size
    require(n > 0) { "auth: empty digest" }
    val out = ByteArray(64)
    for (i in 0 until 64) {
        val left = (5 * i + 7) % n
        val right = (5 * i * i + 9) % n
        out[i] = ((digest[left].toInt() and 0xFF) xor (((digest[right].toInt() and 0xFF) + 42) and 0xFF)).toByte()
    }
    return out
}

/** Builds the 55-byte Store counter message (adi.go storeCounterMessage). */
fun storeCounterMessage(seed: ByteArray, counter: UInt): ByteArray {
    val msg = ByteArray(55)
    for (i in counterModuli.indices) {
        val rem = counter % counterModuli[i].toUInt()
        msg[i * 2] = ((rem shr 8) and 0xFFu).toByte()
        msg[i * 2 + 1] = (rem and 0xFFu).toByte()
    }
    var rolling = 0x6B532D89u
    for (i in 0 until seed.size * 3) {
        val dst = (i + 7) % 55
        val mixed = ((((rolling xor 0x1Au).toInt() and 0xFF) + (seed[(i * 2 + 1) % seed.size].toInt() and 0xFF)) and 0xFF).toByte()
        msg[dst] = ((msg[dst].toInt() and 0xFF) xor (mixed.toInt() and 0xFF)).toByte()
        rolling = rolling xor (msg[dst].adiU8().toUInt() * 0x5D809044u)
    }
    return msg
}

/** Feeds the three 32-byte digests through AES-128 with [deviceKey] (adi.go computeOTPMAC). */
fun computeOTPMAC(hashes: Array<ByteArray>, deviceKey: ByteArray): ByteArray {
    require(deviceKey.size == 16) { "auth: device key must be 16 bytes" }
    require(hashes.size == 3 && hashes.all { it.size == 32 }) { "auth: expected three 32-byte OTP digests" }
    var state = ByteArray(16)
    for (digest in hashes) {
        for (off in 0 until 32 step 16) {
            for (i in 0 until 16) {
                state[i] = ((state[i].toInt() and 0xFF) xor (digest[off + i].toInt() and 0xFF)).toByte()
            }
            state = AdiAes.aesBlockEncrypt(deviceKey, state)
        }
    }
    return state
}

/** Returns the 30-second OTP counter for unixSeconds (adi.go timeCounter). */
fun timeCounter(unixSeconds: Long): UInt {
    require(unixSeconds >= 0 && (unixSeconds / 30).toULong() <= 0xFFFFFFFFuL) {
        "auth: time outside OTP counter range"
    }
    return (unixSeconds / 30).toUInt()
}

/** Encodes a 16-byte Store OTP payload into the X-Apple-AMD header value. */
fun storeOTPHeader(payload: ByteArray): String = encodeOTPHeader(payload, false, 1)

/**
 * Wraps a 16-byte OTP payload into a Store (X-Apple-AMD, version 4) or
 * GrandSlam (X-Apple-I-MD, version 5 + platform byte) base64 header envelope.
 */
fun encodeOTPHeader(payload: ByteArray, grandslam: Boolean, platform: Int): String {
    require(payload.size == 16) { "auth: OTP payload must be 16 bytes, got ${payload.size}" }
    val ver = if (grandslam) 5.toByte() else 4.toByte()
    val buf = ByteArray(if (grandslam) 28 else 24)
    buf[3] = ver
    buf[7] = 16
    payload.copyInto(buf, 8)
    if (grandslam) buf[27] = (platform and 0xFF).toByte()
    return AmEncoding.base64Encode(buf)
}

/** Encodes profile_data into the X-Apple-AMD-M header value. */
fun machineIDHeader(machineID: ByteArray): String = AmEncoding.base64Encode(machineID)

// ---- Store profile (272-byte secondary) + arithmetic_hash ----

fun arithmeticHashRound(st: UIntArray, msg: UInt, constant: UInt): UIntArray {
    val a = st[0]; val b = st[1]; val c = st[2]; val d = st[3]
    val e = st[4]; val f = st[5]; val g = st[6]; val h = st[7]
    val first = h + AdiAes.rotr32(e, 25) + (AdiAes.rotr32(e, 6) xor AdiAes.rotr32(e, 11)) + 2u * g + e + (f xor e) + msg + constant
    val second = c - a - (a xor c) + 2u * b + AdiAes.rotr32(a, 2) - AdiAes.rotr32(a, 13) - AdiAes.rotr32(a, 22)
    return uintArrayOf(first + second, a, b, c, d + first, e, f, g)
}

fun arithmeticHashCompress(initSt: UIntArray, block: ByteArray): UIntArray {
    val words = UIntArray(64)
    for (i in 0 until 16) {
        words[i] = adiReadU32BE(block, i * 4)
    }
    for (i in 16 until 64) {
        val fifteen = words[i - 15]
        val two = words[i - 2]
        val first = AdiAes.rotr32(fifteen, 7) + AdiAes.rotr32(fifteen, 18) - (fifteen shr 3)
        val second = AdiAes.rotr32(two, 17) - AdiAes.rotr32(two, 19) - (two shr 10)
        words[i] = words[i - 7] - words[i - 16] + (first xor second)
    }
    var st = initSt.copyOf()
    for (i in 0 until 64) {
        st = arithmeticHashRound(st, words[i], AccountTables.adiArithHashRoundConsts[i])
    }
    return uintArrayOf(
        st[0] - initSt[0],
        st[1] - initSt[1],
        st[2] - initSt[2],
        st[3] + initSt[3],
        st[4] - initSt[4],
        st[5] + initSt[5],
        st[6] xor initSt[6],
        st[7] xor initSt[7],
    )
}

/** Computes the 32-byte Store arithmetic_hash digest (adi.go arithmeticHash). */
fun arithmeticHash(message: ByteArray): ByteArray {
    var st = AccountTables.adiArithHashInitial.copyOf()
    val complete = message.size - message.size % 64
    for (off in 0 until complete step 64) {
        st = arithmeticHashCompress(st, message.copyOfRange(off, off + 64))
    }
    val tail = ByteArray(128)
    val rem = message.size - complete
    message.copyInto(tail, 0, complete, message.size)
    tail[rem] = 0x80.toByte()
    val padded = if (rem >= 56) 128 else 64
    adiWriteU64BE(tail, padded - 8, message.size.toLong() * 8)
    for (off in 0 until padded step 64) {
        st = arithmeticHashCompress(st, tail.copyOfRange(off, off + 64))
    }
    val out = ByteArray(32)
    for (i in 0 until 8) adiWriteU32BE(out, i * 4, st[i])
    return out
}

/** Decrypts the 272-byte store secondary block (adi.go decodeStoreSecondary). */
fun decodeStoreSecondary(ciphertext: ByteArray): ByteArray {
    require(ciphertext.isNotEmpty() && ciphertext.size % 16 == 0) { "auth: store secondary must be complete AES blocks" }
    val p = getStoreParams().secondaryCipher
    var prev = p.iv.copyOf()
    val out = ByteArray(ciphertext.size)
    for (off in 0 until ciphertext.size step 16) {
        val blk = ciphertext.copyOfRange(off, off + 16)
        val pt = AdiAes.aesBlockDecrypt(p.key, blk)
        for (i in 0 until 16) {
            val value = (pt[i].toInt() and 0xFF) xor (prev[i].toInt() and 0xFF) xor (p.whitening[i].toInt() and 0xFF)
            out[off + (i xor 3)] = p.apply(i, value).toByte()
        }
        prev = blk
    }
    return out
}

/** Derives the 16-byte AES device key from a decoded 272-byte store secondary block. */
fun decodeStoreDeviceKey(decodedSecondary: ByteArray): ByteArray {
    require(decodedSecondary.size == 272) { "auth: expected 272-byte store secondary, got ${decodedSecondary.size}" }
    val params = decodedSecondary.copyOfRange(208, 272)
    val bases = Array(8) { ByteArray(8) }
    for (idx in AccountTables.storeMatrixCodecs.indices) {
        val mc = AccountTables.storeMatrixCodecs[idx]
        val basis = mc.basisOffset.copyOf()
        for (col in mc.columns) {
            val img = AdiAes.applyLinear(col.columnMap, params[col.sourceByte].toInt() and 0xFF)
            for (bit in 0 until 8) {
                if (((col.rowMask ushr bit) and 1) != 0) {
                    basis[bit] = ((basis[bit].toInt() and 0xFF) xor img).toByte()
                }
            }
        }
        bases[idx] = basis
    }
    val wordMask = storeWordMask
    val encodedOffsets = AccountTables.adiEncodedKeyOffsets
    val decodedOffsets = AccountTables.adiDecodedKeyOffsets
    val outputMaps = AccountTables.storeKeyOutputMaps
    val finalRK = ByteArray(16)
    for (i in 0 until 16) {
        val pos = 160 + i
        val encoded = (decodedSecondary[pos].toInt() and 0xFF) xor
            (decodedSecondary[176 + pos % 32].toInt() and 0xFF) xor
            (wordMask[i % 4].toInt() and 0xFF) xor
            (encodedOffsets[i].toInt() and 0xFF)
        val inter = AdiAes.applyLinear(bases[i % 4], encoded)
        val decoded = AdiAes.applyLinear(outputMaps, 8 * (i % 4), inter) xor (decodedOffsets[i].toInt() and 0xFF)
        finalRK[i xor 3] = decoded.toByte()
    }
    return AdiAes.recoverAES128Key(finalRK)
}

/** Computes the 16-byte Store OTP payload. */
fun generateStoreOTP(seed: ByteArray, counter: UInt, deviceKey: ByteArray): ByteArray {
    val seedHash = arithmeticHash(seed)
    val exp = expandArithmeticDigest(seedHash)
    val cnt = storeCounterMessage(seed, counter)
    val hashes = arrayOf(seedHash, arithmeticHash(exp), arithmeticHash(cnt))
    return computeOTPMAC(hashes, deviceKey)
}

/** PascalCase alias for [generateStoreOTP] (reference API name GenerateStoreOTP). */
fun GenerateStoreOTP(seed: ByteArray, counter: UInt, deviceKey: ByteArray): ByteArray = generateStoreOTP(seed, counter, deviceKey)

// ---- shared byte/word helpers used by ADI/SAP/provisioning ports ----

internal fun adiReadU32BE(buf: ByteArray, offset: Int): UInt =
    (((buf[offset].toInt() and 0xFF) shl 24) or
        ((buf[offset + 1].toInt() and 0xFF) shl 16) or
        ((buf[offset + 2].toInt() and 0xFF) shl 8) or
        (buf[offset + 3].toInt() and 0xFF)).toUInt()

internal fun adiWriteU32BE(buf: ByteArray, offset: Int, value: UInt) {
    buf[offset] = ((value shr 24) and 0xFFu).toByte()
    buf[offset + 1] = ((value shr 16) and 0xFFu).toByte()
    buf[offset + 2] = ((value shr 8) and 0xFFu).toByte()
    buf[offset + 3] = (value and 0xFFu).toByte()
}

internal fun adiWriteU64BE(buf: ByteArray, offset: Int, value: Long) {
    for (i in 0 until 8) buf[offset + i] = ((value ushr (56 - 8 * i)) and 0xFF).toByte()
}
