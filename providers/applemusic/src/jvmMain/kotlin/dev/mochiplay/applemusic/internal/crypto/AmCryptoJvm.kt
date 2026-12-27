package dev.mochiplay.applemusic.internal.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.AlgorithmParameterSpec
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

actual object AmCrypto {
    private val random = SecureRandom()
    actual fun secureRandomBytes(size: Int) = ByteArray(size).also(random::nextBytes)
    actual fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)
    actual fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)
    actual fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)
    actual fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)
    private fun hmac(key: ByteArray) = Mac.getInstance("HmacSHA256").apply {
        // An empty HMAC key pads to the same block as a single zero byte.
        init(SecretKeySpec(if (key.isEmpty()) byteArrayOf(0) else key, algorithm))
    }
    actual fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray = hmac(key).doFinal(data)

    private fun aes(mode: String, encrypt: Boolean, key: ByteArray, data: ByteArray,
                    params: AlgorithmParameterSpec? = null, padding: Boolean = false, aad: ByteArray? = null): ByteArray {
        val cipher = Cipher.getInstance("AES/$mode/" + if (padding) "PKCS5Padding" else "NoPadding")
        val direction = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
        val secret = SecretKeySpec(key, "AES")
        if (params == null) cipher.init(direction, secret) else cipher.init(direction, secret, params)
        if (aad != null && aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher.doFinal(data)
    }
    actual fun aesCbcEncrypt(key: ByteArray, iv: ByteArray, data: ByteArray, pkcs7Padding: Boolean) =
        aes("CBC", true, key, data, IvParameterSpec(iv), pkcs7Padding)
    actual fun aesCbcDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray, pkcs7Padding: Boolean) =
        aes("CBC", false, key, data, IvParameterSpec(iv), pkcs7Padding)
    actual fun aesEcbEncrypt(key: ByteArray, data: ByteArray) = aes("ECB", true, key, data)
    actual fun aesEcbDecrypt(key: ByteArray, data: ByteArray) = aes("ECB", false, key, data)
    fun aesCtrCrypt(key: ByteArray, iv: ByteArray, data: ByteArray) = aes("CTR", true, key, data, IvParameterSpec(iv))
    fun aesGcmEncrypt(key: ByteArray, iv: ByteArray, data: ByteArray, aad: ByteArray? = null) =
        aes("GCM", true, key, data, GCMParameterSpec(128, iv), aad = aad)
    fun aesGcmDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray, aad: ByteArray? = null) =
        aes("GCM", false, key, data, GCMParameterSpec(128, iv), aad = aad)

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 0..255 * 32)
        val mac = hmac(hmacSha256(salt, ikm))
        val out = ByteArray(length)
        var block = ByteArray(0)
        for (pos in out.indices step 32) {
            mac.update(block)
            mac.update(info)
            mac.update((pos / 32 + 1).toByte())
            block = mac.doFinal()
            block.copyInto(out, pos, 0, minOf(32, length - pos))
        }
        return out
    }

    /** Byte-exact passwords, including on Android versions without a PBKDF2-HMAC-SHA256 provider. */
    fun pbkdf2HmacSha256(password: ByteArray, salt: ByteArray, iterations: Int, length: Int): ByteArray {
        require(iterations > 0 && length > 0)
        val mac = hmac(password)
        val out = ByteArray(length)
        for (pos in out.indices step 32) {
            val index = pos / 32 + 1
            mac.update(salt)
            var u = mac.doFinal(ByteArray(4) { (index ushr (24 - 8 * it)).toByte() })
            val block = u.copyOf()
            repeat(iterations - 1) {
                u = mac.doFinal(u)
                for (i in block.indices) block[i] = (block[i].toInt() xor u[i].toInt()).toByte()
            }
            block.copyInto(out, pos, 0, minOf(32, length - pos))
        }
        return out
    }
}
