@file:OptIn(kotlin.ExperimentalUnsignedTypes::class)

package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** Decodes an exact hex constant emitted for the generated ADI/SAP tables. */
internal fun adiHex(hex: String): ByteArray = AmEncoding.fromHex(hex)

/** Unsigned byte value (Go byte semantics) for arithmetic ports. */
internal fun Byte.adiU8(): Int = this.toInt() and 0xFF

/** Unsigned 32-bit value of a BE word held in an Int. */
internal fun Int.adiU32(): UInt = this.toUInt()

/** Exposes the generated static tables under their reference (Go) names. */
object AdiTables {
    val adiArithHashInitial: UIntArray get() = AccountTables.adiArithHashInitial
    val adiArithHashRoundConsts: UIntArray get() = AccountTables.adiArithHashRoundConsts
    val sapInitialKeyStream: UIntArray get() = AccountTables.sapInitialKeyStream
    val sapKeyStreamCoeffs: UIntArray get() = AccountTables.sapKeyStreamCoeffs
    val sapMacOffsets: IntArray get() = AccountTables.sapMacOffsets
    val sapMacRawSources: IntArray get() = AccountTables.sapMacRawSources
    val sapPairSources: IntArray get() = AccountTables.sapPairSources
    val sapPairOutputs: IntArray get() = AccountTables.sapPairOutputs
    val adiEncodedKeyOffsets: ByteArray get() = AccountTables.adiEncodedKeyOffsets
    val adiDecodedKeyOffsets: ByteArray get() = AccountTables.adiDecodedKeyOffsets
    val adiParamStateData: ByteArray get() = AccountTables.adiParamStateData
    val adiParamStoreData: ByteArray get() = AccountTables.adiParamStoreData
    val adiParamRequestData: ByteArray get() = AccountTables.adiParamRequestData
    val adiParamEndData: ByteArray get() = AccountTables.adiParamEndData
    val adiProvSeedWorkingBase: ByteArray get() = AccountTables.adiProvSeedWorkingBase
    val adiProvMixerWorkingBase: ByteArray get() = AccountTables.adiProvMixerWorkingBase
    val sapKeyMaterialMask: ByteArray get() = AccountTables.sapKeyMaterialMask
    val sapAESSBox: ByteArray get() = AccountTables.sapAESSBox
    val sapAESInvSBox: ByteArray get() = AccountTables.sapAESInvSBox
    val sapDecoderConstants: ByteArray get() = AccountTables.sapDecoderConstants
    val sapPayloadPadding: ByteArray get() = AccountTables.sapPayloadPadding
    val sapProfilePattern: ByteArray get() = AccountTables.sapProfilePattern
    val sapMacPairs: ByteArray get() = AccountTables.sapMacPairs
    val sapMacRows: ByteArray get() = AccountTables.sapMacRows
    val sapMacRcon: ByteArray get() = AccountTables.sapMacRcon
    val sapMacDivisors: ByteArray get() = AccountTables.sapMacDivisors
    val sapMacWidths: ByteArray get() = AccountTables.sapMacWidths
    val sapPairPermutation: ByteArray get() = AccountTables.sapPairPermutation
    val storeKeyOutputMaps: ByteArray get() = AccountTables.storeKeyOutputMaps
    val storeMatrixCodecs: Array<StoreMatrixCodec> get() = AccountTables.storeMatrixCodecs

    val androidHashInitial: UIntArray get() = GsaTables.androidHashInitial
    val androidHashRoundConsts: UIntArray get() = GsaTables.androidHashRoundConsts
    val androidKeyMap: ByteArray get() = GsaTables.androidKeyMap
    val androidKeyOffsets: ByteArray get() = GsaTables.androidKeyOffsets
    val androidKeySources: IntArray get() = GsaTables.androidKeySources
    val androidMixingPositions: IntArray get() = GsaTables.androidMixingPositions
    val androidSecondaryCipher: ByteArray get() = GsaTables.androidSecondaryCipher
    val macHashInitial: UIntArray get() = GsaTables.macHashInitial
    val macHashRoundConsts: UIntArray get() = GsaTables.macHashRoundConsts
    val macKeyMap: ByteArray get() = GsaTables.macKeyMap
    val macKeyOffsets: ByteArray get() = GsaTables.macKeyOffsets
    val macKeySources: IntArray get() = GsaTables.macKeySources
    val macMixingPositions: IntArray get() = GsaTables.macMixingPositions
    val macSecondaryCipher: ByteArray get() = GsaTables.macSecondaryCipher
    val windowsGSAMixPositions: ByteArray get() = GsaTables.windowsGSAMixPositions
    val windowsGSAHashInitial: UIntArray get() = GsaTables.windowsGSAHashInitial
    val windowsGSAHashRoundConsts: UIntArray get() = GsaTables.windowsGSAHashRoundConsts
}

/**
 * Bit-exact port of `account/aes_util.go`: GF(2^8) arithmetic, the AES S-box,
 * AES-128 key schedule recovery, xorshift table decoding and bit rotations.
 * The block cipher itself is JCA AES/ECB/NoPadding (Android API 23+ and JVM 21).
 */
object AdiAes {
    const val AES_MULT: Int = 0x1B

    private val aesRcon = intArrayOf(0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80, 0x1B, 0x36)

    private val sbox: IntArray = IntArray(256) { i -> aesSubstitute(i) }
    private val invSbox: IntArray = IntArray(256).also { inv -> sbox.forEachIndexed { i, s -> inv[s] = i } }

    fun aesMultiply(left: Int, right: Int): Int {
        var l = left and 0xFF
        var r = right and 0xFF
        var result = 0
        while (r != 0) {
            if ((r and 1) != 0) result = result xor l
            val hi = l and 0x80
            l = (l shl 1) and 0xFF
            if (hi != 0) l = l xor AES_MULT
            r = r ushr 1
        }
        return result
    }

    fun invertAESFieldByte(v: Int): Int {
        val value = v and 0xFF
        if (value == 0) return 0
        var inv = 1
        var pow = value
        var exp = 254
        while (exp > 0) {
            if ((exp and 1) != 0) inv = aesMultiply(inv, pow)
            pow = aesMultiply(pow, pow)
            exp = exp ushr 1
        }
        return inv
    }

    fun aesSubstitute(v: Int): Int {
        val inv = invertAESFieldByte(v)
        var res = inv xor 0x63
        for (rot in 1..4) {
            res = res xor (((inv shl rot) or (inv ushr (8 - rot))) and 0xFF)
        }
        return res and 0xFF
    }

    fun aesSBoxValue(v: Int): Int = sbox[v and 0xFF]
    fun aesInvSBoxValue(v: Int): Int = invSbox[v and 0xFF]

    /** Returns the 11 round keys (each 16 bytes), exactly as expandAES128Key. */
    fun expandAES128Key(key: ByteArray): Array<ByteArray> {
        require(key.size == 16) { "auth: AES-128 key must be 16 bytes, got ${key.size}" }
        val sched = Array(11) { ByteArray(16) }
        key.copyInto(sched[0])
        var rcon = 1
        for (r in 1 until 11) {
            val prev = sched[r - 1]
            val trans = intArrayOf(
                sbox[prev[13].toInt() and 0xFF] xor rcon,
                sbox[prev[14].toInt() and 0xFF],
                sbox[prev[15].toInt() and 0xFF],
                sbox[prev[12].toInt() and 0xFF],
            )
            for (i in 0 until 16) {
                if (i < 4) {
                    sched[r][i] = ((prev[i].toInt() and 0xFF) xor trans[i]).toByte()
                } else {
                    sched[r][i] = ((prev[i].toInt() and 0xFF) xor (sched[r][i - 4].toInt() and 0xFF)).toByte()
                }
            }
            rcon = aesMultiply(rcon, 2)
        }
        return sched
    }

    fun recoverAES128Key(round10: ByteArray): ByteArray {
        require(round10.size == 16) { "auth: round key must be 16 bytes, got ${round10.size}" }
        var cur = round10.copyOf()
        for (r in aesRcon.size downTo 1) {
            val prev = ByteArray(16)
            for (i in 4 until 16) {
                prev[i] = ((cur[i].toInt() and 0xFF) xor (cur[i - 4].toInt() and 0xFF)).toByte()
            }
            val trans = intArrayOf(
                sbox[prev[13].toInt() and 0xFF] xor aesRcon[r - 1],
                sbox[prev[14].toInt() and 0xFF],
                sbox[prev[15].toInt() and 0xFF],
                sbox[prev[12].toInt() and 0xFF],
            )
            for (i in 0 until 4) {
                prev[i] = ((cur[i].toInt() and 0xFF) xor trans[i]).toByte()
            }
            cur = prev
        }
        return cur
    }

    fun aesBlockEncrypt(key: ByteArray, block: ByteArray): ByteArray {
        require(key.size == 16) { "auth: AES key must be 16 bytes, got ${key.size}" }
        require(block.size == 16) { "auth: AES block must be 16 bytes, got ${block.size}" }
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        return cipher.doFinal(block)
    }

    fun aesBlockDecrypt(key: ByteArray, block: ByteArray): ByteArray {
        require(key.size == 16) { "auth: AES key must be 16 bytes, got ${key.size}" }
        require(block.size == 16) { "auth: AES block must be 16 bytes, got ${block.size}" }
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        return cipher.doFinal(block)
    }

    /** GF(2) linear map: XOR basis[bit] for every set bit of value. */
    fun applyLinear(basis: ByteArray, value: Int): Int {
        var res = 0
        for (bit in 0 until 8) {
            if (((value ushr bit) and 1) != 0) res = res xor (basis[bit].toInt() and 0xFF)
        }
        return res
    }

    /** Same as [applyLinear] but reading the basis at [basisOffset]. */
    fun applyLinear(basis: ByteArray, basisOffset: Int, value: Int): Int {
        var res = 0
        for (bit in 0 until 8) {
            if (((value ushr bit) and 1) != 0) res = res xor (basis[basisOffset + bit].toInt() and 0xFF)
        }
        return res
    }

    fun xorshiftDecode32(values: IntArray, seed: UInt): IntArray {
        var state = seed
        val out = IntArray(values.size)
        for (i in values.indices) {
            state = state xor (state shl 13)
            state = state xor (state shr 17)
            state = state xor (state shl 5)
            out[i] = values[i] xor state.toInt()
        }
        return out
    }

    fun xorshiftDecode8(values: ByteArray, seed: UInt): ByteArray {
        var state = seed
        val out = ByteArray(values.size)
        for (i in values.indices) {
            state = state xor (state shl 13)
            state = state xor (state shr 17)
            state = state xor (state shl 5)
            out[i] = ((values[i].toInt() and 0xFF) xor (state.toInt() and 0xFF)).toByte()
        }
        return out
    }

    fun rotr32(v: UInt, n: Int): UInt = (v shr n) or (v shl (32 - n))
}
