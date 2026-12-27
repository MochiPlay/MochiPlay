package dev.mochiplay.applemusic.cloudlibrary

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmHttpException
import dev.mochiplay.applemusic.internal.http.AmRequest
import dev.mochiplay.applemusic.internal.http.UrlValidator
import dev.mochiplay.applemusic.internal.http.currentRequestOptions
import kotlin.time.Clock

private fun writeU32LE(buf: ByteArray, offset: Int, value: Int) {
    buf[offset] = (value and 0xFF).toByte()
    buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
    buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
}

private val crc32Table: IntArray = IntArray(256) { i ->
    var c = i
    repeat(8) {
        c = if ((c and 1) != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1
    }
    c
}

internal fun crc32Ieee(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
    var crc = -1
    for (i in offset until offset + length) {
        crc = (crc ushr 8) xor crc32Table[(crc xor data[i].toInt()) and 0xFF]
    }
    return crc.inv()
}

/**
 * Builds Apple's 132-byte minimal Shazam signature container with a single
 * synthetic record per frequency band (mirrors `cloudlibrary/shazam.go`).
 */
fun buildMinimalShazamSignature(durationMs: Int): ByteArray {
    val rate = 44100
    val b = ByteArray(132)
    writeU32LE(b, 0, 0x25802580)
    writeU32LE(b, 4, 2)
    writeU32LE(b, 8, 12)
    writeU32LE(b, 12, 0xCAFE2580.toInt())
    writeU32LE(b, 20, b.size - 60)
    writeU32LE(b, 24, 0x43504010)
    writeU32LE(b, 40, 5 shl 27)
    writeU32LE(b, 52, ((durationMs.toLong() * rate / 1000L) + rate / 4).toInt())
    writeU32LE(b, 56, 0x007C0000)
    writeU32LE(b, 60, 0x40000000)
    writeU32LE(b, 64, b.size - 60)
    for (i in 0 until 4) {
        val off = 68 + 16 * i
        writeU32LE(b, off, 0x60030040 + i)
        writeU32LE(b, off + 4, 8)
        b[off + 8] = 1
    }
    writeU32LE(b, 16, crc32Ieee(b, 20, b.size - 20))
    return b
}

data class BlobUploadHeader(val key: String, val value: String = "", val clientGenerated: Boolean = false)

data class BlobUploadOperation(
    val method: String = "PUT",
    val endpoint: String,
    val offset: Long = 0L,
    val length: Long? = null,
    val requiredHeaders: List<BlobUploadHeader> = emptyList(),
)

data class BlobUploadResult(
    val bytesSent: Long,
    val responseCode: Int,
    val elapsedSeconds: Long,
)

private val forbiddenBlobHeaders = setOf(
    "", "cookie", "authorization", "x-token", "x-dsid", "x-apple-actionsignature",
)

/**
 * Executes chunked/range blobstore PUT operations for cloud library uploads,
 * enforcing strict header sanitization and Content-MD5 generation (`cloudlibrary/blob.go`).
 */
suspend fun putBlobOperations(
    http: AmHttpClient,
    operations: List<BlobUploadOperation>,
    data: ByteArray,
): BlobUploadResult {
    require(operations.isNotEmpty()) { "blobstore PUT: missing operations" }
    val startSec = Clock.System.now().epochSeconds
    var sent = 0L
    var lastCode = 0
    for (op in operations) {
        require(op.method.equals("PUT", true)) { "blobstore PUT: invalid method ${op.method}" }
        val safeUrl = UrlValidator.validate(op.endpoint, allowLoopback = true)
        val slice = if (op.length != null) {
            require(op.offset >= 0L && op.length > 0L && op.offset + op.length <= data.size.toLong()) {
                "blobstore PUT: invalid byte range"
            }
            data.copyOfRange(op.offset.toInt(), (op.offset + op.length).toInt())
        } else {
            data
        }
        val headers = linkedMapOf<String, String>()
        for (h in op.requiredHeaders) {
            val lower = h.key.trim().lowercase()
            require(lower !in forbiddenBlobHeaders) { "blobstore PUT: invalid required header ${h.key}" }
            when (lower) {
                "content-length" -> {
                    require(h.value.isEmpty() || h.value == slice.size.toString()) {
                        "blobstore PUT: range length mismatch"
                    }
                }
                "content-md5" -> {
                    val v = if (h.clientGenerated || h.value.isEmpty()) {
                        AmEncoding.base64Encode(AmCrypto.md5(slice))
                    } else {
                        h.value
                    }
                    headers[h.key] = v
                }
                else -> headers[h.key] = h.value
            }
        }
        val req = AmRequest(
            method = "PUT",
            url = safeUrl,
            headers = headers,
            body = slice,
            options = currentRequestOptions().copy(followRedirects = false, includeCookies = false, sign = false),
        )
        val resp = http.execute(req)
        try {
            lastCode = resp.statusCode
            if (!resp.isSuccessful) {
                throw AmHttpException(resp.statusCode, safeUrl, "blobstore PUT failed: HTTP ${resp.statusCode}")
            }
        } finally {
            resp.close()
        }
        sent += slice.size.toLong()
    }
    val elapsed = (Clock.System.now().epochSeconds - startSec).coerceAtLeast(1L)
    return BlobUploadResult(bytesSent = sent, responseCode = lastCode, elapsedSeconds = elapsed)
}

/** Normalized audio upload metadata (`cloudlibrary/metadata.go`). */
data class CloudUploadMetadata(
    val title: String,
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val composer: String = "",
    val genre: String = "",
    val trackNumber: Int = 0,
    val trackCount: Int = 0,
    val discNumber: Int = 0,
    val discCount: Int = 0,
    val year: Int = 0,
    val durationMs: Int = 0,
    val sampleRate: Int = 44100,
    val bitRateKbps: Int = 256,
    val fileSize: Long = 0L,
    val fileExtension: String = "m4a",
    val explicit: Boolean = false,
) {
    fun md5Digest(data: ByteArray): String = AmEncoding.toHex(AmCrypto.md5(data))
    fun sha256Digest(data: ByteArray): String = AmEncoding.toHex(AmCrypto.sha256(data))
}

/** Supported courier action names matching `cloudlibrary/courier.go`. */
enum class CourierActionKind(val wireName: String) {
    HASH_TRACK("hash-track"),
    GET_FINGERPRINT("get-fingerprint"),
    PREPARE_FINGERPRINT("prepare-fingerprint"),
    UPLOAD_FINGERPRINT("upload-fingerprint"),
    PREPARE_TRACK("prepare-track"),
    UPLOAD_TRACK("upload-track"),
    COMPLETE("complete"),
    UNKNOWN("unknown");

    companion object {
        fun parse(name: String): CourierActionKind =
            entries.firstOrNull { it.wireName.equals(name.trim(), ignoreCase = true) } ?: UNKNOWN
    }
}

/** Simple MP4 upload file inspector (`cloudlibrary/mp4.go`). */
fun inspectUploadMp4Format(bytes: ByteArray): String {
    if (bytes.size < 12) return ""
    val ftyp = bytes.copyOfRange(4, 8).decodeToString()
    if (ftyp != "ftyp") return ""
    return bytes.copyOfRange(8, 12).decodeToString().trim()
}
