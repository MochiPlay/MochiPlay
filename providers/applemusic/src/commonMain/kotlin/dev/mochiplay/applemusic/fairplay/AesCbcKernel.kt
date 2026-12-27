package dev.mochiplay.applemusic.fairplay

import dev.mochiplay.applemusic.internal.crypto.AmCrypto

/**
 * Stateless cross-platform AES-128-CBC/ECB kernel for the FairPlay package backed by [AmCrypto].
 */
object AesCbcKernel {
    val providerName: String = "AmCrypto"
    val algorithmName: String = "AES/CBC/NoPadding"

    private fun checkKey(key: ByteArray) {
        require(key.size == 16 || key.size == 24 || key.size == 32) { "AES key must be 16, 24, or 32 bytes, got ${key.size}" }
    }

    fun decrypt(key: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray =
        decrypt(key, iv, ciphertext, 0, ciphertext.size)

    fun encrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray): ByteArray =
        encrypt(key, iv, plaintext, 0, plaintext.size)

    internal fun decrypt(key: ByteArray, iv: ByteArray, data: ByteArray, offset: Int, length: Int): ByteArray {
        checkKey(key)
        require(iv.size == 16) { "AES-CBC IV must be 16 bytes, got ${iv.size}" }
        require(offset >= 0 && length >= 0 && offset + length <= data.size) { "Invalid AES-CBC range" }
        val slice = if (offset == 0 && length == data.size) data else data.copyOfRange(offset, offset + length)
        return AmCrypto.aesCbcDecrypt(key, iv, slice, pkcs7Padding = false)
    }

    internal fun encrypt(key: ByteArray, iv: ByteArray, data: ByteArray, offset: Int, length: Int): ByteArray {
        checkKey(key)
        require(iv.size == 16) { "AES-CBC IV must be 16 bytes, got ${iv.size}" }
        require(offset >= 0 && length >= 0 && offset + length <= data.size) { "Invalid AES-CBC range" }
        val slice = if (offset == 0 && length == data.size) data else data.copyOfRange(offset, offset + length)
        return AmCrypto.aesCbcEncrypt(key, iv, slice, pkcs7Padding = false)
    }

    fun encryptEcb(key: ByteArray, data: ByteArray): ByteArray {
        checkKey(key)
        return AmCrypto.aesEcbEncrypt(key, data)
    }

    fun decryptEcb(key: ByteArray, data: ByteArray): ByteArray {
        checkKey(key)
        return AmCrypto.aesEcbDecrypt(key, data)
    }
}
