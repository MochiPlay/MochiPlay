package dev.mochiplay.applemusic.internal.crypto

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

/** Platform crypto hooks implemented in jvmMain (safe for Android minSdk 23 + Desktop JVM 21). */
expect object AmCrypto {
    fun sha1(data: ByteArray): ByteArray
    fun sha256(data: ByteArray): ByteArray
    fun md5(data: ByteArray): ByteArray
    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray
    fun aesCbcEncrypt(key: ByteArray, iv: ByteArray, data: ByteArray, pkcs7Padding: Boolean = false): ByteArray
    fun aesCbcDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray, pkcs7Padding: Boolean = false): ByteArray
    fun aesEcbEncrypt(key: ByteArray, data: ByteArray): ByteArray
    fun aesEcbDecrypt(key: ByteArray, data: ByteArray): ByteArray
    fun secureRandomBytes(size: Int): ByteArray
    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean
}
