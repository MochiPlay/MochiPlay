package dev.mochiplay.applemusic.fairplay

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import javax.crypto.spec.SecretKeySpec

const val KeySize = 16
const val IVSize = 16

/** Serialized binary representation (key || iv). */
const val BinaryKeySize = KeySize + IVSize

/**
 * Immutable FairPlay AES-128-CBC content key (port of Go `fairplay.Key`).
 *
 * The Go reference exposes hardware-accelerated assembly kernels (AES-NI /
 * VAES / ARMv8 AESD). On the JVM the generic path is `javax.crypto.Cipher`
 * (`AES/CBC/NoPadding`), and hardware acceleration is delegated to the JVM's
 * own intrinsics (HotSpot/ART), so [fastPath] remains true for every created key.
 */
class Key internal constructor(key: ByteArray, iv: ByteArray) {
    internal val keyBytes: ByteArray = key.copyOf()
    internal val ivBytes: ByteArray = iv.copyOf()
    internal val decRK: Array<ByteArray> = expandAES128DecryptKeys(this.keyBytes)
    private val secretKey: SecretKeySpec = SecretKeySpec(this.keyBytes, "AES")

    /**
     * Decrypts the 16-byte-aligned prefix of [sample] in place; a shorter tail is left unchanged.
     *
     * Uses the thread-reused JCA provider cipher in [AesCbcKernel] so HotSpot/ART dispatch the
     * whole aligned prefix through AES-NI/VAES or ARMv8 Crypto Extensions in one bulk call.
     */
    fun decryptSample(sample: ByteArray) {
        val aligned = sample.size and 15.inv()
        if (aligned == 0) return
        val plain = AesCbcKernel.decrypt(secretKey, ivBytes, sample, 0, aligned)
        plain.copyInto(sample, 0, 0, aligned)
    }

    fun DecryptSample(sample: ByteArray) = decryptSample(sample)

    fun fastPath(): Boolean = true
    fun FastPath(): Boolean = true

    /** Returns a copy of the 16-byte AES-128 content key. */
    fun keyBytes(): ByteArray = keyBytes.copyOf()
    fun KeyBytes(): ByteArray = keyBytes.copyOf()

    /** Returns a copy of the 16-byte CBC initialization vector. */
    fun ivBytes(): ByteArray = ivBytes.copyOf()
    fun IVBytes(): ByteArray = ivBytes.copyOf()

    val key: ByteArray get() = keyBytes.copyOf()
    val iv: ByteArray get() = ivBytes.copyOf()

    /** Encodes the key as 32 raw bytes (key || iv). */
    fun marshalBinary(): ByteArray = keyBytes + ivBytes
    fun MarshalBinary(): ByteArray = keyBytes + ivBytes

    override fun equals(other: Any?): Boolean =
        other is Key && keyBytes.contentEquals(other.keyBytes) && ivBytes.contentEquals(other.ivBytes)

    override fun hashCode(): Int = 31 * keyBytes.contentHashCode() + ivBytes.contentHashCode()
}

/** Constructs a [Key] from a 16-byte AES-128 content key and 16-byte IV. */
fun NewKey(key: ByteArray, iv: ByteArray): Key {
    if (key.size != KeySize) fail("fairplay: invalid key length ${key.size} (want $KeySize)")
    if (iv.size != IVSize) fail("fairplay: invalid IV length ${iv.size} (want $IVSize)")
    return Key(key.copyOf(), iv.copyOf())
}

/**
 * Decodes a [Key] from either its 32-byte binary representation (key || iv) or
 * a compact JSON object `{"key":"<b64>","iv":"<b64>"}`.
 */
fun UnmarshalKey(raw: ByteArray): Key {
    if (raw.size == BinaryKeySize && raw[0] != '{'.code.toByte()) {
        return NewKey(raw.copyOfRange(0, KeySize), raw.copyOfRange(KeySize, BinaryKeySize))
    }
    val obj: JsonObject = try {
        Json.parseToJsonElement(raw.decodeToString()) as? JsonObject
            ?: fail("fairplay: decode key: expected JSON object")
    } catch (e: IllegalArgumentException) {
        throw e
    } catch (e: Exception) {
        throw IllegalArgumentException("fairplay: decode key: ${e.message}", e)
    }
    val keyStr = jsonFieldString(obj, "key") ?: ""
    val ivStr = jsonFieldString(obj, "iv") ?: ""
    val keyBytes = try {
        decodeB64Flexible(keyStr)
    } catch (e: Exception) {
        throw IllegalArgumentException("fairplay: decode key field: ${e.message}", e)
    }
    val ivBytes = try {
        decodeB64Flexible(ivStr)
    } catch (e: Exception) {
        throw IllegalArgumentException("fairplay: decode iv field: ${e.message}", e)
    }
    return NewKey(keyBytes, ivBytes)
}

internal fun jsonFieldString(obj: JsonObject, name: String): String? {
    val element = obj[name] ?: return null
    if (element is JsonPrimitive) {
        if (!element.isString) return null
        return element.content
    }
    return null
}
