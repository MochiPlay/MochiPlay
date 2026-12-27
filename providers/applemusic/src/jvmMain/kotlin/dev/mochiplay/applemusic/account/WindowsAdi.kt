@file:OptIn(kotlin.ExperimentalUnsignedTypes::class)

package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import java.security.MessageDigest
import java.security.SecureRandom

/** ADI secondary block size for Windows GrandSlam profiles (platform = 2). */
const val windowsSecondarySize: Int = 208

/** Decrypts the 208-byte Windows GrandSlam secondary state with the state cipher parameters. */
fun decodeWindowsSecondary(ciphertext: ByteArray): ByteArray {
    require(ciphertext.size == windowsSecondarySize) {
        "auth: expected $windowsSecondarySize-byte windows secondary state, got ${ciphertext.size}"
    }
    val p = getStateParams().secondaryCipher
    var prev = p.iv.copyOf()
    val out = ByteArray(windowsSecondarySize)
    for (off in 0 until windowsSecondarySize step 16) {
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

fun mixWindowsKeyState(state: ByteArray): ByteArray {
    require(state.size == windowsSecondarySize) {
        "auth: expected $windowsSecondarySize-byte windows state, got ${state.size}"
    }
    val value = ByteArray(windowsSecondarySize) { i -> (state[i].adiU8() xor 5).toByte() }
    var feedback = (value[207].adiU8() + value[147].adiU8() + value[8].adiU8() + value[123].adiU8()) and 0xFF
    value[31] = ((value[31].adiU8() - feedback) and 0xFF).toByte()
    for (dstByte in GsaTables.windowsGSAMixPositions) {
        val dst = dstByte.adiU8()
        var cur = value[dst].adiU8()
        when (feedback and 7) {
            3 -> cur = (cur - feedback) and 0xFF
            5 -> cur = (cur + feedback) and 0xFF
            6, 7 -> cur = cur xor feedback
        }
        value[dst] = cur.toByte()
        feedback = ((feedback xor cur) + 0x6E) and 0xFF
    }
    for (i in value.indices) value[i] = (value[i].adiU8() xor 5).toByte()
    return value
}

fun decodeWindowsFinalRoundKey(mixedState: ByteArray): ByteArray {
    require(mixedState.size == windowsSecondarySize) {
        "auth: expected $windowsSecondarySize-byte mixed windows state, got ${mixedState.size}"
    }
    val mk = getStateParams().mixedKey
    val mappedSources = mk.mappedSources
    val rk = ByteArray(16)
    for (i in 0 until 16) {
        val src = mk.sources[i]
        if (src[0] >= windowsSecondarySize || src[1] >= windowsSecondarySize || src[2] >= windowsSecondarySize) {
            throw IllegalArgumentException("auth: windows key source exceeds 208-byte state")
        }
        val mapped = mixedState[src[1]].adiU8() xor mixedState[src[2]].adiU8()
        rk[i] = (mk.offsets[i].adiU8() xor mixedState[src[0]].adiU8() xor AdiAes.applyLinear(mappedSources, mapped)).toByte()
    }
    return rk
}

/**
 * Recovers the 16-byte AES-128 OTP device key from a 208-byte Windows GrandSlam
 * secondary block.
 */
fun decodeWindowsDeviceKey(opaqueState: ByteArray): ByteArray {
    val decoded = decodeWindowsSecondary(opaqueState)
    val mixed = mixWindowsKeyState(decoded)
    val rk = decodeWindowsFinalRoundKey(mixed)
    return AdiAes.recoverAES128Key(rk)
}

fun DecodeWindowsDeviceKey(opaqueState: ByteArray): ByteArray = decodeWindowsDeviceKey(opaqueState)
fun DecodeWindowsSecondary(ciphertext: ByteArray): ByteArray = decodeWindowsSecondary(ciphertext)

fun windowsGSAHashRound(st: UIntArray, msg: UInt, constant: UInt): UIntArray {
    val a = st[0]; val b = st[1]; val c = st[2]; val d = st[3]
    val e = st[4]; val f = st[5]; val g = st[6]; val h = st[7]
    val sigmaA = AdiAes.rotr32(a, 2) + AdiAes.rotr32(a, 13) - AdiAes.rotr32(a, 22)
    val mixedABC = (a xor b) - (a xor c) - b - c
    val sigmaE = (AdiAes.rotr32(e, 6) - AdiAes.rotr32(e, 11)) xor AdiAes.rotr32(e, 25)
    val mixedEFG = (((f + e) xor e xor g) + g)
    val first = (h + sigmaE - mixedEFG + constant) xor msg
    val second = sigmaA xor mixedABC
    return uintArrayOf(first + second, a, b, c, d + first, e, f, g)
}

fun windowsGSAHashScheduleWord(oldest: UInt, prev15: UInt, prev7: UInt, prev2: UInt): UInt {
    val first = AdiAes.rotr32(prev15, 7) - AdiAes.rotr32(prev15, 18) - (prev15 shr 3)
    val second = (AdiAes.rotr32(prev2, 17) xor AdiAes.rotr32(prev2, 19)) + (prev2 shr 10)
    return (first - second - prev7) xor oldest
}

fun windowsGSAHashCompress(initSt: UIntArray, block: ByteArray): UIntArray {
    val words = UIntArray(64)
    for (i in 0 until 16) words[i] = adiReadU32BE(block, i * 4)
    for (i in 16 until 64) {
        words[i] = windowsGSAHashScheduleWord(words[i - 16], words[i - 15], words[i - 7], words[i - 2])
    }
    var st = initSt.copyOf()
    val constants = GsaTables.windowsGSAHashRoundConsts
    for (i in 0 until 64) st = windowsGSAHashRound(st, words[i], constants[i])
    return uintArrayOf(
        st[0] - initSt[0],
        st[1] + initSt[1],
        st[2] xor initSt[2],
        st[3] xor initSt[3],
        st[4] - initSt[4],
        st[5] - initSt[5],
        st[6] - initSt[6],
        st[7] + initSt[7],
    )
}

/** Computes the 32-byte Windows GrandSlam ADI hash digest. */
fun windowsGSAHash(message: ByteArray): ByteArray =
    customGsaHash(message, GsaTables.windowsGSAHashInitial, ::windowsGSAHashCompress)

/** Computes the 16-byte Windows GrandSlam OTP payload. */
fun generateWindowsOTP(seed: ByteArray, counter: UInt, deviceKey: ByteArray): ByteArray {
    val seedHash = windowsGSAHash(seed)
    val exp = expandArithmeticDigest(seedHash)
    val cnt = storeCounterMessage(seed, counter)
    return computeOTPMAC(arrayOf(seedHash, windowsGSAHash(exp), windowsGSAHash(cnt)), deviceKey)
}

fun GenerateWindowsOTP(seed: ByteArray, counter: UInt, deviceKey: ByteArray): ByteArray =
    generateWindowsOTP(seed, counter, deviceKey)

/**
 * Generates a 7-segment uppercase hex Windows machine GUID matching AuthKitWin layout
 * (e.g. "AABBCCDD.11223344..."). If seed is null, random bytes are used; otherwise
 * SHA-256(seed)[:28] is used deterministically.
 */
fun windowsMachineGUID(seed: ByteArray?): String {
    val raw = ByteArray(28)
    if (seed == null) {
        SecureRandom().nextBytes(raw)
    } else {
        val sum = MessageDigest.getInstance("SHA-256").digest(seed)
        sum.copyInto(raw, 0, 0, 28)
    }
    return (0 until 7).joinToString(".") { i ->
        AmEncoding.toHex(raw.copyOfRange(i * 4, i * 4 + 4)).uppercase()
    }
}

fun WindowsMachineGUID(seed: ByteArray?): String = windowsMachineGUID(seed)

/**
 * Convenience bindings for session code that already holds an ADI [StateBody].
 * Mirrors the dispatch in Go's profile.go (DeviceProfile.DeviceKey / OTPHeader /
 * MachineIDHeader), so callers do not have to branch on the profile size themselves.
 * The primitives above remain the canonical reference-name APIs.
 */
object AdiDeviceAuth {
    /** Resolves the 16-byte AES device key for a Store or GrandSlam StateBody. */
    fun deviceKey(state: StateBody): ByteArray {
        if (state.profile == PROFILE_STORE) {
            return decodeStoreDeviceKey(decodeStoreSecondary(state.secondary))
        }
        return when (state.secondary.size) {
            384 -> decodeAndroidDeviceKey(state.secondary)
            400 -> decodeMacDeviceKey(state.secondary)
            208 -> decodeWindowsDeviceKey(state.secondary)
            else -> throw IllegalArgumentException(
                "auth: device key decoding is not implemented for a ${state.secondary.size}-byte GSA profile",
            )
        }
    }

    /** Computes the raw 16-byte OTP payload for an ADI state at the given 30-second counter. */
    fun otpPayload(state: StateBody, counter: UInt, deviceKey: ByteArray): ByteArray {
        val seed = state.seed()
        if (state.profile == PROFILE_STORE) return generateStoreOTP(seed, counter, deviceKey)
        return when (state.secondary.size) {
            400 -> generateMacOTP(seed, counter, deviceKey)
            208 -> generateWindowsOTP(seed, counter, deviceKey)
            else -> generateAndroidOTP(seed, counter, deviceKey)
        }
    }

    /** X-Apple-AMD (Store) or X-Apple-I-MD (GrandSlam) header value at [unixSeconds]. */
    fun otpHeader(state: StateBody, unixSeconds: Long, deviceKey: ByteArray = deviceKey(state)): String {
        val counter = timeCounter(unixSeconds)
        val payload = otpPayload(state, counter, deviceKey)
        if (state.profile == PROFILE_STORE) return encodeOTPHeader(payload, false, 1)
        return when (state.secondary.size) {
            400 -> encodeOTPHeader(payload, true, 1)
            208 -> encodeOTPHeader(payload, true, 2)
            else -> encodeOTPHeader(payload, state.profile != PROFILE_STORE, if (state.secondary.size == 384) 4 else 1)
        }
    }

    /** Base64-encoded 60-byte profile_data (X-Apple-AMD-M / X-Apple-I-MD-M). */
    fun machineIdHeader(state: StateBody): String = machineIDHeader(state.profileData)
}
