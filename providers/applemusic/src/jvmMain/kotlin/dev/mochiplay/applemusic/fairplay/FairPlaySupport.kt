package dev.mochiplay.applemusic.fairplay

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Sentinel-style error categories mirroring the Go reference package's exported
 * error values (`ErrNoExtendedCK`, `ErrExtendedCKPayload`, `ErrNoHLSPlaylist`,
 * `ErrAESExtractFailed`, `ErrAESVerifyFailed`).
 *
 * Callers that need Go's `errors.Is` behaviour catch [FairPlayError] and compare
 * [FairPlayError.kind], or use [isFairPlayError] with one of the top-level
 * sentinel values below.
 */
enum class FairPlayErrorKind {
    NO_EXTENDED_CK,
    EXTENDED_CK_PAYLOAD,
    NO_HLS_PLAYLIST,
    AES_EXTRACT_FAILED,
    AES_VERIFY_FAILED,
}

open class FairPlayError(
    val kind: FairPlayErrorKind,
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

val ErrNoExtendedCK = FairPlayError(FairPlayErrorKind.NO_EXTENDED_CK, "fairplay: CKC has no ExtendedCK block")
val ErrExtendedCKPayload = FairPlayError(FairPlayErrorKind.EXTENDED_CK_PAYLOAD, "fairplay: invalid ExtendedCK payload")
val ErrNoHLSPlaylist = FairPlayError(FairPlayErrorKind.NO_HLS_PLAYLIST, "subPlaybackDispatch returned no HLS playlist URL")
val ErrAESExtractFailed = FairPlayError(FairPlayErrorKind.AES_EXTRACT_FAILED, "fairplay: AES-128-CBC key extraction failed")
val ErrAESVerifyFailed = FairPlayError(FairPlayErrorKind.AES_VERIFY_FAILED, "fairplay: AES-128-CBC self-verification failed")

fun isFairPlayError(t: Throwable?, sentinel: FairPlayError): Boolean = t is FairPlayError && t.kind == sentinel.kind

/** Random byte source matching Go's `io.Reader` usage (`io.ReadFull` of n bytes). */
fun interface FairPlayRandom {
    fun nextBytes(count: Int): ByteArray
}

/** Default randomness backed by [SecureRandom] (crypto/rand equivalent). */
object SecureRandomSource : FairPlayRandom {
    private val rng = SecureRandom()
    override fun nextBytes(count: Int): ByteArray = ByteArray(count).also { rng.nextBytes(it) }
}

/** Reads exactly [n] bytes from [r], or from crypto/rand-equivalent [SecureRandomSource] when null. */
fun fillRandom(r: FairPlayRandom?, n: Int): ByteArray {
    require(n >= 0) { "fairplay: negative random request $n" }
    return (r ?: SecureRandomSource).nextBytes(n)
}

internal fun fail(message: String): Nothing = throw IllegalArgumentException(message)

// ---- unsigned / byte helpers -------------------------------------------------

internal fun u8(b: Byte): Int = b.toInt() and 0xFF
internal fun u8b(v: Int): Byte = (v and 0xFF).toByte()

internal fun getU16BE(b: ByteArray, off: Int): Int =
    ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

internal fun putU16BE(b: ByteArray, off: Int, v: Int) {
    b[off] = (v ushr 8).toByte()
    b[off + 1] = v.toByte()
}

internal fun getU32BE(b: ByteArray, off: Int): Int =
    ((b[off].toInt() and 0xFF) shl 24) or
        ((b[off + 1].toInt() and 0xFF) shl 16) or
        ((b[off + 2].toInt() and 0xFF) shl 8) or
        (b[off + 3].toInt() and 0xFF)

internal fun putU32BE(b: ByteArray, off: Int, v: Int) {
    b[off] = (v ushr 24).toByte()
    b[off + 1] = (v ushr 16).toByte()
    b[off + 2] = (v ushr 8).toByte()
    b[off + 3] = v.toByte()
}

internal fun getU32LE(b: ByteArray, off: Int): Int =
    (b[off].toInt() and 0xFF) or
        ((b[off + 1].toInt() and 0xFF) shl 8) or
        ((b[off + 2].toInt() and 0xFF) shl 16) or
        ((b[off + 3].toInt() and 0xFF) shl 24)

internal fun putU32LE(b: ByteArray, off: Int, v: Int) {
    b[off] = v.toByte()
    b[off + 1] = (v ushr 8).toByte()
    b[off + 2] = (v ushr 16).toByte()
    b[off + 3] = (v ushr 24).toByte()
}

internal fun getU64BE(b: ByteArray, off: Int): Long {
    var v = 0L
    for (i in 0 until 8) v = (v shl 8) or (b[off + i].toLong() and 0xFFL)
    return v
}

internal fun putU64BE(b: ByteArray, off: Int, v: Long) {
    for (i in 0 until 8) b[off + i] = (v ushr (56 - 8 * i)).toByte()
}

internal fun getU64LE(b: ByteArray, off: Int): Long {
    var v = 0L
    for (i in 7 downTo 0) v = (v shl 8) or (b[off + i].toLong() and 0xFFL)
    return v
}

internal fun putU64LE(b: ByteArray, off: Int, v: Long) {
    for (i in 0 until 8) b[off + i] = (v ushr (8 * i)).toByte()
}

/** Unsigned rendering of a 32-bit value held in an Int. */
internal fun u32Long(v: Int): Long = v.toLong() and 0xFFFFFFFFL

/** Unsigned 64-bit hex (`%016x`). */
internal fun u64Hex16(v: Long): String = String.format("%016x", v)

// ---- hashing / HMAC / JCA AES helpers --------------------------------------

fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)
fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)
fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)

fun hmacSha1(key: ByteArray, data: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA1")
    mac.init(SecretKeySpec(key, "HmacSHA1"))
    return mac.doFinal(data)
}

fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

fun aesECBEncrypt(key: ByteArray, block: ByteArray): ByteArray {
    if (block.size % 16 != 0) fail("kotone: ECB block length ${block.size} not multiple of 16")
    return AesCbcKernel.encryptEcb(key, block)
}

fun aesECBDecrypt(key: ByteArray, block: ByteArray): ByteArray {
    if (block.size % 16 != 0) fail("kotone: ECB block length ${block.size} not multiple of 16")
    return AesCbcKernel.decryptEcb(key, block)
}

fun aesCBCEncrypt(key: ByteArray, iv: ByteArray, plain: ByteArray): ByteArray {
    if (iv.size != 16) fail("kotone: CBC IV must be 16 bytes, got ${iv.size}")
    if (plain.isEmpty() || plain.size % 16 != 0) {
        fail("kotone: CBC plaintext length ${plain.size} must be positive multiple of 16")
    }
    return AesCbcKernel.encrypt(key, iv, plain)
}

fun aesCBCDecrypt(key: ByteArray, iv: ByteArray, ct: ByteArray): ByteArray {
    if (iv.size != 16) fail("kotone: CBC IV must be 16 bytes, got ${iv.size}")
    if (ct.isEmpty() || ct.size % 16 != 0) {
        fail("kotone: CBC ciphertext length ${ct.size} must be positive multiple of 16")
    }
    return AesCbcKernel.decrypt(key, iv, ct)
}

// ---- hex -------------------------------------------------------------------

private const val HEX_DIGITS = "0123456789abcdef"

fun hexEncode(data: ByteArray): String {
    val out = CharArray(data.size * 2)
    for (i in data.indices) {
        val v = data[i].toInt() and 0xFF
        out[i * 2] = HEX_DIGITS[v ushr 4]
        out[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
    }
    return out.concatToString()
}

fun hexDecode(s: String): ByteArray {
    if (s.length % 2 != 0) fail("encoding/hex: odd length hex string")
    val out = ByteArray(s.length / 2)
    for (i in out.indices) {
        val hi = hexNibble(s[i * 2])
        val lo = hexNibble(s[i * 2 + 1])
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}

private fun hexNibble(c: Char): Int = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> fail("encoding/hex: invalid byte: '$c'")
}

// ---- base64 (RFC 4648 standard alphabet; no java.util.Base64) --------------

private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

fun base64StdEncode(data: ByteArray): String {
    val out = StringBuilder((data.size + 2) / 3 * 4)
    var i = 0
    while (i + 3 <= data.size) {
        val n = ((data[i].toInt() and 0xFF) shl 16) or
            ((data[i + 1].toInt() and 0xFF) shl 8) or
            (data[i + 2].toInt() and 0xFF)
        out.append(B64_ALPHABET[(n ushr 18) and 63])
        out.append(B64_ALPHABET[(n ushr 12) and 63])
        out.append(B64_ALPHABET[(n ushr 6) and 63])
        out.append(B64_ALPHABET[n and 63])
        i += 3
    }
    when (data.size - i) {
        1 -> {
            val n = (data[i].toInt() and 0xFF) shl 16
            out.append(B64_ALPHABET[(n ushr 18) and 63])
            out.append(B64_ALPHABET[(n ushr 12) and 63])
            out.append("==")
        }
        2 -> {
            val n = ((data[i].toInt() and 0xFF) shl 16) or ((data[i + 1].toInt() and 0xFF) shl 8)
            out.append(B64_ALPHABET[(n ushr 18) and 63])
            out.append(B64_ALPHABET[(n ushr 12) and 63])
            out.append(B64_ALPHABET[(n ushr 6) and 63])
            out.append('=')
        }
    }
    return out.toString()
}

private fun b64Value(c: Char): Int = when (c) {
    in 'A'..'Z' -> c - 'A'
    in 'a'..'z' -> c - 'a' + 26
    in '0'..'9' -> c - '0' + 52
    '+' -> 62
    '/' -> 63
    else -> fail("illegal base64 data at input byte '$c'")
}

/** Standard padded base64 decode (Go `base64.StdEncoding.DecodeString`). */
fun base64StdDecode(s: String): ByteArray {
    val clean = StringBuilder(s.length)
    for (c in s) {
        if (c == '\r' || c == '\n') continue
        clean.append(c)
    }
    val n = clean.length
    if (n % 4 != 0) fail("illegal base64 data: length $n not multiple of 4")
    val out = ByteArray(n / 4 * 3)
    var outPos = 0
    var i = 0
    while (i < n) {
        val last = i + 4 == n
        val c0 = b64Value(clean[i])
        val c1 = b64Value(clean[i + 1])
        val ch2 = clean[i + 2]
        val ch3 = clean[i + 3]
        if (ch2 == '=') {
            if (!last || ch3 != '=') fail("illegal base64 padding")
            out[outPos++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
        } else {
            val c2 = b64Value(ch2)
            if (ch3 == '=') {
                if (!last) fail("illegal base64 padding")
                out[outPos++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
                out[outPos++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
            } else {
                val c3 = b64Value(ch3)
                out[outPos++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
                out[outPos++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
                out[outPos++] = (((c2 and 0x03) shl 6) or c3).toByte()
            }
        }
        i += 4
    }
    return out.copyOf(outPos)
}

/** Unpadded (raw) base64 decode after trimming optional '=' padding (Go RawStdEncoding equivalent). */
fun base64RawDecode(s: String): ByteArray {
    val trimmed = s.trimEnd('=')
    if (trimmed.length % 4 == 1) fail("illegal base64 data: invalid length")
    val pad = (4 - trimmed.length % 4) % 4
    return base64StdDecode(trimmed + "=".repeat(pad))
}

/** Go `decodeB64Flexible`: try RawStdEncoding first, then StdEncoding. */
internal fun decodeB64Flexible(s: String): ByteArray = base64RawDecode(s)
