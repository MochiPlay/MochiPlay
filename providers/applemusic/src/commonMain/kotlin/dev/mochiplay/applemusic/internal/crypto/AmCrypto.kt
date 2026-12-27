package dev.mochiplay.applemusic.internal.crypto

import dev.whyoleg.cryptography.BinarySize.Companion.bits
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.AES
import org.kotlincrypto.hash.md.MD5
import org.kotlincrypto.hash.sha1.SHA1
import org.kotlincrypto.hash.sha2.SHA256
import org.kotlincrypto.macs.hmac.sha1.HmacSHA1
import org.kotlincrypto.macs.hmac.sha2.HmacSHA256
import org.kotlincrypto.random.CryptoRand
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@OptIn(ExperimentalEncodingApi::class)
object AmEncoding {
    private val HEX = "0123456789abcdef".toCharArray()

    fun base64Encode(data: ByteArray): String = Base64.encode(data)
    fun base64Decode(value: String): ByteArray = Base64.decode(value.trim())
    fun base64UrlEncode(data: ByteArray): String = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(data)
    fun base64UrlDecode(value: String): ByteArray {
        val cleaned = value.trim().replace('-', '+').replace('_', '/')
        val pad = (4 - cleaned.length % 4) % 4
        return Base64.decode(cleaned + "=".repeat(pad))
    }

    fun toHex(data: ByteArray): String {
        val out = CharArray(data.size * 2)
        for (i in data.indices) {
            val v = data[i].toInt() and 0xFF
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0F]
        }
        return out.concatToString()
    }

    fun fromHex(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "Hex string length must be even" }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            val hi = clean[i * 2].digitToInt(16)
            val lo = clean[i * 2 + 1].digitToInt(16)
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}

/** Incremental hash/MAC interface matching the subset of JCA `MessageDigest` / `Mac` used here. */
interface AmDigest {
    fun update(byte: Byte)
    fun update(data: ByteArray, offset: Int = 0, length: Int = data.size - offset)
    fun reset()
    fun digest(): ByteArray
    fun digest(data: ByteArray): ByteArray {
        update(data)
        return digest()
    }
}

private class KotlinCryptoDigest(private val inner: org.kotlincrypto.core.digest.Digest) : AmDigest {
    override fun update(byte: Byte) = inner.update(byte)
    override fun update(data: ByteArray, offset: Int, length: Int) {
        if (length > 0) inner.update(data, offset, length)
    }
    override fun reset() = inner.reset()
    override fun digest(): ByteArray = inner.digest()
}

private class KotlinCryptoMac(private val inner: org.kotlincrypto.core.mac.Mac) : AmDigest {
    override fun update(byte: Byte) = inner.update(byte)
    override fun update(data: ByteArray, offset: Int, length: Int) {
        if (length > 0) inner.update(data, offset, length)
    }
    override fun reset() = inner.reset()
    override fun digest(): ByteArray = inner.doFinal()
}

/** Cross-platform crypto implemented via `org.kotlincrypto` (hashes/HMAC/CSPRNG) and `dev.whyoleg.cryptography` (AES). */
@OptIn(DelicateCryptographyApi::class)
object AmCrypto {
    private val provider: CryptographyProvider by lazy { CryptographyProvider.Default }

    fun secureRandomBytes(size: Int): ByteArray = ByteArray(size).also { CryptoRand.nextBytes(it) }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }

    fun sha1Digest(): AmDigest = KotlinCryptoDigest(SHA1())
    fun sha256Digest(): AmDigest = KotlinCryptoDigest(SHA256())
    fun md5Digest(): AmDigest = KotlinCryptoDigest(MD5())

    fun hmacSha1Mac(key: ByteArray): AmDigest =
        KotlinCryptoMac(HmacSHA1(if (key.isEmpty()) byteArrayOf(0) else key))

    fun hmacSha256Mac(key: ByteArray): AmDigest =
        KotlinCryptoMac(HmacSHA256(if (key.isEmpty()) byteArrayOf(0) else key))

    fun sha1(data: ByteArray): ByteArray = SHA1().digest(data)
    fun sha256(data: ByteArray): ByteArray = SHA256().digest(data)
    fun md5(data: ByteArray): ByteArray = MD5().digest(data)

    fun hmacSha1(key: ByteArray, data: ByteArray): ByteArray = hmacSha1Mac(key).digest(data)
    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray = hmacSha256Mac(key).digest(data)

    fun aesCbcEncrypt(key: ByteArray, iv: ByteArray, data: ByteArray, pkcs7Padding: Boolean = false): ByteArray {
        val k = provider.get(AES.CBC).keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key)
        return k.cipher(padding = pkcs7Padding).encryptWithIvBlocking(iv, data)
    }

    fun aesCbcDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray, pkcs7Padding: Boolean = false): ByteArray {
        val k = provider.get(AES.CBC).keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key)
        return k.cipher(padding = pkcs7Padding).decryptWithIvBlocking(iv, data)
    }

    fun aesEcbEncrypt(key: ByteArray, data: ByteArray): ByteArray {
        val k = provider.get(AES.ECB).keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key)
        return k.cipher(padding = false).encryptBlocking(data)
    }

    fun aesEcbDecrypt(key: ByteArray, data: ByteArray): ByteArray {
        val k = provider.get(AES.ECB).keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key)
        return k.cipher(padding = false).decryptBlocking(data)
    }

    fun aesCtrCrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        val k = provider.get(AES.CTR).keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key)
        return k.cipher().encryptWithIvBlocking(iv, data)
    }

    fun aesGcmEncrypt(key: ByteArray, iv: ByteArray, data: ByteArray, aad: ByteArray? = null): ByteArray {
        val k = provider.get(AES.GCM).keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key)
        return k.cipher(tagSize = 128.bits).encryptWithIvBlocking(iv, data, aad?.takeIf { it.isNotEmpty() })
    }

    fun aesGcmDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray, aad: ByteArray? = null): ByteArray {
        val k = provider.get(AES.GCM).keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key)
        return k.cipher(tagSize = 128.bits).decryptWithIvBlocking(iv, data, aad?.takeIf { it.isNotEmpty() })
    }

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 0..255 * 32)
        val mac = hmacSha256Mac(hmacSha256(salt, ikm))
        val out = ByteArray(length)
        var block = ByteArray(0)
        for (pos in out.indices step 32) {
            mac.reset()
            mac.update(block)
            mac.update(info)
            mac.update((pos / 32 + 1).toByte())
            block = mac.digest()
            block.copyInto(out, pos, 0, minOf(32, length - pos))
        }
        return out
    }

    /** Byte-exact PBKDF2-HMAC-SHA256 working identically across all targets including Android API 23+. */
    fun pbkdf2HmacSha256(password: ByteArray, salt: ByteArray, iterations: Int, length: Int): ByteArray {
        require(iterations > 0 && length > 0)
        val mac = hmacSha256Mac(password)
        val out = ByteArray(length)
        for (pos in out.indices step 32) {
            val index = pos / 32 + 1
            mac.reset()
            mac.update(salt)
            var u = mac.digest(ByteArray(4) { (index ushr (24 - 8 * it)).toByte() })
            val block = u.copyOf()
            repeat(iterations - 1) {
                mac.reset()
                u = mac.digest(u)
                for (i in block.indices) block[i] = (block[i].toInt() xor u[i].toInt()).toByte()
            }
            block.copyInto(out, pos, 0, minOf(32, length - pos))
        }
        return out
    }
}
