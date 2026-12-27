@file:OptIn(kotlin.ExperimentalUnsignedTypes::class)

package dev.mochiplay.applemusic.account

// ---- Generic GrandSlam secondary cipher (gsa_adi.go) ----

/**
 * Decrypts a GrandSlam secondary block with the supplied secondary cipher parameters
 * (Android 384-byte / macOS 400-byte / Windows 208-byte profiles).
 */
fun decodeGSASecondary(ciphertext: ByteArray, p: SecondaryCipherParams): ByteArray {
    require(ciphertext.isNotEmpty() && ciphertext.size % 16 == 0) {
        "auth: secondary cipher input must be complete AES blocks"
    }
    var prev = p.iv.copyOf()
    val out = ByteArray(ciphertext.size)
    for (off in 0 until ciphertext.size step 16) {
        val blk = ciphertext.copyOfRange(off, off + 16)
        val pt = AdiAes.aesBlockDecrypt(p.key, blk)
        for (i in 0 until 16) {
            val value = pt[i].adiU8() xor prev[i].adiU8() xor p.whitening[i].adiU8()
            out[off + i] = p.apply(i, value).toByte()
        }
        prev = blk
    }
    return out
}

fun secondaryParamsFromBytes(data: ByteArray): SecondaryCipherParams {
    require(data.size == 80) { "auth: expected 80-byte secondary cipher block, got ${data.size}" }
    val r = ParamReader(data)
    return readSecondaryCipher(r)
}

// ---- Android GrandSlam (384-byte secondary) ----

fun androidSecondaryParams(): SecondaryCipherParams = secondaryParamsFromBytes(GsaTables.androidSecondaryCipher)

fun mixAndroidKeyState(state: ByteArray): ByteArray {
    require(state.size == 384) { "auth: expected 384-byte android opaque state" }
    val value = ByteArray(384) { i -> (state[i].adiU8() xor 0x46).toByte() }
    var feedback = (value[378].adiU8() + value[286].adiU8() + value[106].adiU8() + value[93].adiU8()) and 0xFF
    value[74] = ((value[74].adiU8() - feedback) and 0xFF).toByte()
    for (dst in GsaTables.androidMixingPositions) {
        var cur = value[dst].adiU8()
        when (feedback and 3) {
            0 -> cur = (cur + feedback) and 0xFF
            1 -> cur = (cur - feedback) and 0xFF
            2 -> cur = cur xor feedback
        }
        value[dst] = cur.toByte()
        feedback = ((feedback xor cur) + 0x1B) and 0xFF
    }
    for (i in value.indices) value[i] = (value[i].adiU8() xor 0x46).toByte()
    return value
}

fun decodeAndroidFinalRoundKey(mixedState: ByteArray): ByteArray {
    require(mixedState.size == 384) { "auth: expected 384-byte mixed android state" }
    val keyMap = GsaTables.androidKeyMap
    val key = GsaTables.androidKeyOffsets.copyOf()
    val sources = GsaTables.androidKeySources
    for (i in 0 until 16) {
        val base = i * 3
        val s0 = sources[base]
        val s1 = sources[base + 1]
        val s2 = sources[base + 2]
        key[i] = (key[i].adiU8() xor mixedState[s0].adiU8() xor
            AdiAes.applyLinear(keyMap, mixedState[s1].adiU8() xor mixedState[s2].adiU8())).toByte()
    }
    return key
}

/**
 * Recovers the 16-byte AES-128 OTP device key from a 384-byte Android GrandSlam
 * secondary block.
 */
fun decodeAndroidDeviceKey(opaqueState: ByteArray): ByteArray {
    require(opaqueState.size == 384) { "auth: expected 384-byte android opaque state, got ${opaqueState.size}" }
    val params = androidSecondaryParams()
    val decoded = decodeGSASecondary(opaqueState, params)
    val mixed = mixAndroidKeyState(decoded)
    val rk = decodeAndroidFinalRoundKey(mixed)
    return AdiAes.recoverAES128Key(rk)
}

// ---- macOS GrandSlam (400-byte secondary) ----

fun macSecondaryParams(): SecondaryCipherParams = secondaryParamsFromBytes(GsaTables.macSecondaryCipher)

fun mixMacKeyState(state: ByteArray): ByteArray {
    require(state.size == 400) { "auth: expected 400-byte mac opaque state" }
    val value = ByteArray(400) { i -> (state[i].adiU8() xor 0x4D).toByte() }
    var feedback = (value[14].adiU8() + value[292].adiU8() + value[290].adiU8() + value[319].adiU8()) and 0xFF
    value[108] = ((value[108].adiU8() - feedback) and 0xFF).toByte()
    for (dst in GsaTables.macMixingPositions) {
        var cur = value[dst].adiU8()
        when (feedback and 7) {
            0 -> cur = (cur - feedback) and 0xFF
            1 -> cur = (cur + feedback) and 0xFF
            2, 3 -> cur = cur xor feedback
        }
        value[dst] = cur.toByte()
        feedback = ((feedback xor cur) + 0x12) and 0xFF
    }
    for (i in value.indices) value[i] = (value[i].adiU8() xor 0x4D).toByte()
    return value
}

fun decodeMacFinalRoundKey(mixedState: ByteArray): ByteArray {
    require(mixedState.size == 400) { "auth: expected 400-byte mixed mac state" }
    val keyMap = GsaTables.macKeyMap
    val key = GsaTables.macKeyOffsets.copyOf()
    val sources = GsaTables.macKeySources
    for (i in 0 until 16) {
        val base = i * 4
        val s0 = sources[base]
        val s1 = sources[base + 1]
        val s2 = sources[base + 2]
        val s3 = sources[base + 3]
        val encoded = mixedState[s1].adiU8() xor mixedState[s2].adiU8() xor mixedState[s3].adiU8()
        key[i] = (key[i].adiU8() xor mixedState[s0].adiU8() xor AdiAes.applyLinear(keyMap, encoded)).toByte()
    }
    return key
}

/** Recovers the 16-byte AES-128 OTP device key from a 400-byte macOS GrandSlam secondary block. */
fun decodeMacDeviceKey(opaqueState: ByteArray): ByteArray {
    require(opaqueState.size == 400) { "auth: expected 400-byte mac opaque state, got ${opaqueState.size}" }
    val params = macSecondaryParams()
    val decoded = decodeGSASecondary(opaqueState, params)
    val mixed = mixMacKeyState(decoded)
    val rk = decodeMacFinalRoundKey(mixed)
    return AdiAes.recoverAES128Key(rk)
}

// ---- Android GrandSlam custom hash and OTP ----

fun androidHashRound(st: UIntArray, msg: UInt, constant: UInt): UIntArray {
    val a = st[0]; val b = st[1]; val c = st[2]; val d = st[3]
    val e = st[4]; val f = st[5]; val g = st[6]; val h = st[7]
    val sigmaE = AdiAes.rotr32(e, 25) - AdiAes.rotr32(e, 6) - AdiAes.rotr32(e, 11)
    val mixedEFG = (e + g) xor (e + f) xor g
    val first = h + sigmaE + mixedEFG + msg + constant
    val sigmaA = (AdiAes.rotr32(a, 2) - AdiAes.rotr32(a, 13)) xor AdiAes.rotr32(a, 22)
    val mixedABC = (b xor c) + ((a xor b) xor (a + c))
    val second = sigmaA xor mixedABC
    return uintArrayOf(first + second, a, b, c, d + first, e, f, g)
}

fun androidHashScheduleWord(oldest: UInt, fifteen: UInt, seven: UInt, two: UInt): UInt {
    val first = (AdiAes.rotr32(fifteen, 7) xor AdiAes.rotr32(fifteen, 18)) + (fifteen shr 3)
    val second = (AdiAes.rotr32(two, 17) - AdiAes.rotr32(two, 19)) xor (two shr 10)
    return ((first xor seven) xor second) - oldest
}

fun androidHashCompress(initSt: UIntArray, block: ByteArray): UIntArray {
    val words = UIntArray(64)
    for (i in 0 until 16) words[i] = adiReadU32BE(block, i * 4)
    for (i in 16 until 64) words[i] = androidHashScheduleWord(words[i - 16], words[i - 15], words[i - 7], words[i - 2])
    var st = initSt.copyOf()
    for (i in 0 until 64) st = androidHashRound(st, words[i], GsaTables.androidHashRoundConsts[i])
    return uintArrayOf(
        st[0] - initSt[0],
        st[1] + initSt[1],
        st[2] + initSt[2],
        st[3] + initSt[3],
        st[4] xor initSt[4],
        st[5] - initSt[5],
        st[6] + initSt[6],
        st[7] xor initSt[7],
    )
}

/** Computes the 32-byte Android GrandSlam custom hash digest. */
fun androidHash(message: ByteArray): ByteArray = customGsaHash(message, GsaTables.androidHashInitial, ::androidHashCompress)

/** Computes the 16-byte Android GrandSlam OTP payload. */
fun generateAndroidOTP(seed: ByteArray, counter: UInt, deviceKey: ByteArray): ByteArray {
    val seedHash = androidHash(seed)
    val exp = expandArithmeticDigest(seedHash)
    val cnt = storeCounterMessage(seed, counter)
    return computeOTPMAC(arrayOf(seedHash, androidHash(exp), androidHash(cnt)), deviceKey)
}

fun GenerateAndroidOTP(seed: ByteArray, counter: UInt, deviceKey: ByteArray): ByteArray = generateAndroidOTP(seed, counter, deviceKey)

// ---- macOS GrandSlam custom hash and OTP ----

fun macHashRound(st: UIntArray, msg: UInt, constant: UInt): UIntArray {
    val a = st[0]; val b = st[1]; val c = st[2]; val d = st[3]
    val e = st[4]; val f = st[5]; val g = st[6]; val h = st[7]
    val sigmaE = AdiAes.rotr32(e, 6) - AdiAes.rotr32(e, 11) + AdiAes.rotr32(e, 25)
    val first = (sigmaE xor h) + 2u * g - e - (f xor e) + constant - msg
    val mixedABC = (a xor b) - (a xor c) + c - b
    val second = AdiAes.rotr32(a, 2) xor AdiAes.rotr32(a, 13) xor AdiAes.rotr32(a, 22) xor mixedABC
    return uintArrayOf(first + second, a, b, c, d + first, e, f, g)
}

fun macHashScheduleWord(oldest: UInt, fifteen: UInt, seven: UInt, two: UInt): UInt {
    val first = (AdiAes.rotr32(fifteen, 7) xor AdiAes.rotr32(fifteen, 18)) - (fifteen shr 3)
    val second = (AdiAes.rotr32(two, 17) xor AdiAes.rotr32(two, 19)) xor (two shr 10)
    return oldest + (first xor seven xor second)
}

fun macHashCompress(initSt: UIntArray, block: ByteArray): UIntArray {
    val words = UIntArray(64)
    for (i in 0 until 16) words[i] = adiReadU32BE(block, i * 4)
    for (i in 16 until 64) words[i] = macHashScheduleWord(words[i - 16], words[i - 15], words[i - 7], words[i - 2])
    var st = initSt.copyOf()
    for (i in 0 until 64) st = macHashRound(st, words[i], GsaTables.macHashRoundConsts[i])
    return uintArrayOf(
        st[0] - initSt[0],
        st[1] xor initSt[1],
        st[2] - initSt[2],
        st[3] xor initSt[3],
        st[4] + initSt[4],
        st[5] xor initSt[5],
        st[6] - initSt[6],
        st[7] - initSt[7],
    )
}

/** Computes the 32-byte macOS GrandSlam custom hash digest. */
fun macHash(message: ByteArray): ByteArray = customGsaHash(message, GsaTables.macHashInitial, ::macHashCompress)

/** Computes the 16-byte macOS GrandSlam OTP payload. */
fun generateMacOTP(seed: ByteArray, counter: UInt, deviceKey: ByteArray): ByteArray {
    val seedHash = macHash(seed)
    val exp = expandArithmeticDigest(seedHash)
    val cnt = storeCounterMessage(seed, counter)
    return computeOTPMAC(arrayOf(seedHash, macHash(exp), macHash(cnt)), deviceKey)
}

fun GenerateMacOTP(seed: ByteArray, counter: UInt, deviceKey: ByteArray): ByteArray = generateMacOTP(seed, counter, deviceKey)

// ---- PascalCase decode aliases ----

fun DecodeStoreSecondary(ciphertext: ByteArray): ByteArray = decodeStoreSecondary(ciphertext)
fun DecodeStoreDeviceKey(decodedSecondary: ByteArray): ByteArray = decodeStoreDeviceKey(decodedSecondary)
fun DecodeAndroidDeviceKey(opaqueState: ByteArray): ByteArray = decodeAndroidDeviceKey(opaqueState)
fun DecodeMacDeviceKey(opaqueState: ByteArray): ByteArray = decodeMacDeviceKey(opaqueState)
fun DecodeGSASecondary(ciphertext: ByteArray, p: SecondaryCipherParams): ByteArray = decodeGSASecondary(ciphertext, p)

internal fun customGsaHash(message: ByteArray, initial: UIntArray, compress: (UIntArray, ByteArray) -> UIntArray): ByteArray {
    var st = initial.copyOf()
    val complete = message.size - message.size % 64
    for (off in 0 until complete step 64) st = compress(st, message.copyOfRange(off, off + 64))
    val rem = message.size - complete
    val tail = ByteArray(128)
    message.copyInto(tail, 0, complete, message.size)
    tail[rem] = 0x80.toByte()
    val padded = if (rem >= 56) 128 else 64
    adiWriteU64BE(tail, padded - 8, message.size.toLong() * 8)
    for (off in 0 until padded step 64) st = compress(st, tail.copyOfRange(off, off + 64))
    val out = ByteArray(32)
    for (i in 0 until 8) adiWriteU32BE(out, i * 4, st[i])
    return out
}
