package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding

/** APK 7.1.0 endpoints and standard Apple Store / Music request headers. */
object AppleMusicEndpoints {
    const val DIRECT_OAUTH_CODE_URL = "https://auth.itunes.apple.com/auth/v1/oauth/direct-authorization-code"
    const val FPDI_INIT_URL = "https://fpinit.itunes.apple.com/v1/fpdi/init"
    const val FPDI_SETUP_URL = "https://fpinit.itunes.apple.com/v1/fpdi/setup"
    const val MUSIC_SDK_AUTH_URL = "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/getMusicSDKAuthorizationsSrv"
    const val WIDEVINE_CERT_URL = "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/widevineCert"
    const val RADIO_STREAMING_KEY_DELIVERY_URL = "https://linear.tv.apple.com/v1/radio/streaming-key-delivery"
    const val SF_API_TOKEN_BASE_URL = "https://sf-api-token-service.itunes.apple.com/apiToken"
    const val CREATE_MUSIC_TOKEN_URL = "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/createMusicToken"
    const val DEFAULT_CLIENT_ID = "musicAndroid"
    const val DEFAULT_BUNDLE_ID = "com.apple.android.music"
    const val DEFAULT_BUNDLE_VERSION = "7.1.0"
}

/** Standard Apple Music / Store header names surfaced from APK 7.1.0. */
object AppleMusicHeaders {
    const val AMD = "X-Apple-AMD"
    const val AMD_M = "X-Apple-AMD-M"
    const val ACTION_SIGNATURE = "X-Apple-ActionSignature"
    const val FPDI_RETRY_COUNT = "X-Apple-FPDIRetryCount"
    const val FPDI_SIGNATURE = "X-Apple-FPDISignature"
    const val I_MD = "X-Apple-I-MD"
    const val I_MD_M = "X-Apple-I-MD-M"
    const val I_MD_LU = "X-Apple-I-MD-LU"
    const val I_MD_RINFO = "X-Apple-I-MD-RINFO"
    const val MD = "X-Apple-MD"
    const val MD_M = "X-Apple-MD-M"
    const val PRIVATE_LISTENING = "X-Apple-Private-Listening"
    const val REQUEST_STORE_FRONT = "X-Apple-Request-Store-Front"
    const val REQUESTING_BUNDLE_ID = "X-Apple-Requesting-Bundle-Id"
    const val REQUESTING_BUNDLE_VERSION = "X-Apple-Requesting-Bundle-Version"
    const val STORE_FRONT = "X-Apple-Store-Front"
    const val DSID = "X-Dsid"
    const val MME_CLIENT_INFO = "X-MMe-Client-Info"
    const val MME_COUNTRY = "X-MMe-Country"
}

/** Optional metadata bundle attached to authorized Store requests. */
data class StoreRequestHeaders(
    val storefront: String = "",
    val dsid: String = "",
    val bundleId: String = AppleMusicEndpoints.DEFAULT_BUNDLE_ID,
    val bundleVersion: String = AppleMusicEndpoints.DEFAULT_BUNDLE_VERSION,
    val clientInfo: String = "",
    val country: String = "",
    val privateListening: Boolean? = null,
    val fpdiRetryCount: Int? = null,
    val extra: Map<String, String> = emptyMap(),
) {
    fun toMap(): Map<String, String> = buildMap {
        val sf = storefront.trim()
        if (sf.isNotEmpty()) {
            put(AppleMusicHeaders.STORE_FRONT, sf)
            put(AppleMusicHeaders.REQUEST_STORE_FRONT, sf)
        }
        val d = dsid.trim()
        if (d.isNotEmpty()) put(AppleMusicHeaders.DSID, d)
        val bid = bundleId.trim()
        if (bid.isNotEmpty()) put(AppleMusicHeaders.REQUESTING_BUNDLE_ID, bid)
        val bver = bundleVersion.trim()
        if (bver.isNotEmpty()) put(AppleMusicHeaders.REQUESTING_BUNDLE_VERSION, bver)
        val ci = clientInfo.trim()
        if (ci.isNotEmpty()) put(AppleMusicHeaders.MME_CLIENT_INFO, ci)
        val co = country.trim()
        if (co.isNotEmpty()) put(AppleMusicHeaders.MME_COUNTRY, co)
        if (privateListening != null) put(AppleMusicHeaders.PRIVATE_LISTENING, if (privateListening) "1" else "0")
        if (fpdiRetryCount != null && fpdiRetryCount >= 0) put(AppleMusicHeaders.FPDI_RETRY_COUNT, fpdiRetryCount.toString())
        for ((k, v) in extra) {
            if (k.isNotBlank() && v.none { it == '\r' || it == '\n' }) {
                put(k, v)
            }
        }
    }
}

/** Shared AES / hex / base64 utility helpers matching `account/{aes_util,codec}.go`. */
object AccountAesUtil {
    fun pkcs7Pad(data: ByteArray, blockSize: Int = 16): ByteArray {
        require(blockSize in 1..255)
        val pad = blockSize - (data.size % blockSize)
        return ByteArray(data.size + pad).also {
            data.copyInto(it)
            it.fill(pad.toByte(), data.size, it.size)
        }
    }

    fun pkcs7Unpad(data: ByteArray, blockSize: Int = 16): ByteArray {
        require(data.isNotEmpty() && data.size % blockSize == 0) { "Invalid PKCS7 block length" }
        val pad = data.last().toInt() and 0xFF
        require(pad in 1..blockSize && pad <= data.size) { "Invalid PKCS7 padding value" }
        for (i in data.size - pad until data.size) {
            require((data[i].toInt() and 0xFF) == pad) { "Corrupt PKCS7 padding" }
        }
        return data.copyOf(data.size - pad)
    }

    fun encryptCbc(key: ByteArray, iv: ByteArray, plaintext: ByteArray, padding: Boolean = true): ByteArray =
        AmCrypto.aesCbcEncrypt(key, iv, plaintext, pkcs7Padding = padding)

    fun decryptCbc(key: ByteArray, iv: ByteArray, ciphertext: ByteArray, padding: Boolean = true): ByteArray =
        AmCrypto.aesCbcDecrypt(key, iv, ciphertext, pkcs7Padding = padding)

    fun encryptEcb(key: ByteArray, plaintext: ByteArray): ByteArray =
        AmCrypto.aesEcbEncrypt(key, plaintext)

    fun decryptEcb(key: ByteArray, ciphertext: ByteArray): ByteArray =
        AmCrypto.aesEcbDecrypt(key, ciphertext)

    fun encodeHex(data: ByteArray): String = AmEncoding.toHex(data)
    fun decodeHex(hex: String): ByteArray = AmEncoding.fromHex(hex)
    fun encodeBase64(data: ByteArray): String = AmEncoding.base64Encode(data)
    fun decodeBase64(value: String): ByteArray = AmEncoding.base64Decode(value)
}

/** Standard codec helpers matching `account/codec.go` for safe string/number/byte conversion. */
object AccountCodec {
    fun encodeUtf8(value: String): ByteArray = value.encodeToByteArray()
    fun decodeUtf8(bytes: ByteArray): String = bytes.decodeToString()

    fun stripWhitespace(value: String): String = buildString(value.length) {
        for (ch in value) if (!ch.isWhitespace()) append(ch)
    }

    fun readU32BE(buf: ByteArray, offset: Int): UInt =
        ((buf[offset].toInt() and 0xFF) shl 24 or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)).toUInt()

    fun readU32LE(buf: ByteArray, offset: Int): UInt =
        ((buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)).toUInt()

    fun writeU32BE(buf: ByteArray, offset: Int, value: UInt) {
        buf[offset] = ((value shr 24) and 0xFFu).toByte()
        buf[offset + 1] = ((value shr 16) and 0xFFu).toByte()
        buf[offset + 2] = ((value shr 8) and 0xFFu).toByte()
        buf[offset + 3] = (value and 0xFFu).toByte()
    }

    fun writeU32LE(buf: ByteArray, offset: Int, value: UInt) {
        buf[offset] = (value and 0xFFu).toByte()
        buf[offset + 1] = ((value shr 8) and 0xFFu).toByte()
        buf[offset + 2] = ((value shr 16) and 0xFFu).toByte()
        buf[offset + 3] = ((value shr 24) and 0xFFu).toByte()
    }
}
