package dev.mochiplay.applemusic.fairplay

import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Low-overhead AES-128-CBC/ECB kernel for the FairPlay package.
 *
 * On HotSpot the SunJCE AES implementation is compiled to AES-NI / VAES intrinsics by C2, and on
 * ART/Conscrypt the provider selects the corresponding ARMv8 Crypto Extensions or AES-NI/VAES
 * implementation. Reusing one provider [Cipher] per thread avoids a provider lookup and cipher
 * allocation for every content sample, while bulk `doFinal` lets the provider process all blocks
 * in one hardware-accelerated call. This is the JVM equivalent of the Go package's native fast
 * path; the generic `aes_schedule` port remains the oracle used by tests and key schedule tools.
 */
object AesCbcKernel {
    private val decryptCipher = ThreadLocal.withInitial { Cipher.getInstance("AES/CBC/NoPadding") }
    private val encryptCipher = ThreadLocal.withInitial { Cipher.getInstance("AES/CBC/NoPadding") }
    private val ecbEncryptCipher = ThreadLocal.withInitial { Cipher.getInstance("AES/ECB/NoPadding") }
    private val ecbDecryptCipher = ThreadLocal.withInitial { Cipher.getInstance("AES/ECB/NoPadding") }

    /** Provider currently backing the CBC kernel, e.g. SunJCE on HotSpot or Conscrypt on Android. */
    val providerName: String by lazy { decryptCipher.get().provider.name }

    /** Algorithm name reported by the active JCE provider. */
    val algorithmName: String by lazy { decryptCipher.get().algorithm }

    private fun key(key: ByteArray): SecretKeySpec {
        require(key.size == 16 || key.size == 24 || key.size == 32) { "AES key must be 16, 24, or 32 bytes, got ${key.size}" }
        return SecretKeySpec(key, "AES")
    }

    fun decrypt(key: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray =
        decrypt(key(key), iv, ciphertext, 0, ciphertext.size)

    fun encrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray): ByteArray =
        encrypt(key(key), iv, plaintext, 0, plaintext.size)

    internal fun decrypt(secretKey: SecretKeySpec, iv: ByteArray, data: ByteArray, offset: Int, length: Int): ByteArray {
        require(iv.size == 16) { "AES-CBC IV must be 16 bytes, got ${iv.size}" }
        require(offset >= 0 && length >= 0 && offset + length <= data.size) { "Invalid AES-CBC range" }
        val cipher = decryptCipher.get()
        // init() resets any previous state on this thread's reused Cipher instance.
        cipher.init(Cipher.DECRYPT_MODE, secretKey, IvParameterSpec(iv))
        return cipher.doFinal(data, offset, length)
    }

    internal fun encrypt(secretKey: SecretKeySpec, iv: ByteArray, data: ByteArray, offset: Int, length: Int): ByteArray {
        require(iv.size == 16) { "AES-CBC IV must be 16 bytes, got ${iv.size}" }
        require(offset >= 0 && length >= 0 && offset + length <= data.size) { "Invalid AES-CBC range" }
        val cipher = encryptCipher.get()
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, IvParameterSpec(iv))
        return cipher.doFinal(data, offset, length)
    }

    internal fun decrypt(secretKey: SecretKeySpec, iv: ByteArray, data: ByteArray): ByteArray =
        decrypt(secretKey, iv, data, 0, data.size)

    fun encryptEcb(key: ByteArray, data: ByteArray): ByteArray {
        val cipher = ecbEncryptCipher.get()
        cipher.init(Cipher.ENCRYPT_MODE, key(key))
        return cipher.doFinal(data)
    }

    fun decryptEcb(key: ByteArray, data: ByteArray): ByteArray {
        val cipher = ecbDecryptCipher.get()
        cipher.init(Cipher.DECRYPT_MODE, key(key))
        return cipher.doFinal(data)
    }
}
