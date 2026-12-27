package dev.mochiplay.applemusic.playready

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding

/** PlayReady DRM System ID UUID: 9a04f079-9840-4286-ab92-e65be0885f95 */
val PLAYREADY_SYSTEM_ID: ByteArray = byteArrayOf(
    0x9A.toByte(), 0x04, 0xF0.toByte(), 0x79,
    0x98.toByte(), 0x40, 0x42, 0x86.toByte(),
    0xAB.toByte(), 0x92.toByte(), 0xE6.toByte(), 0x5B,
    0xE0.toByte(), 0x88.toByte(), 0x5F, 0x95.toByte(),
)
const val PLAYREADY_SYSTEM_ID_STRING = "9a04f079-9840-4286-ab92-e65be0885f95"

const val ALG_AESCTR = "AESCTR"
const val ALG_AESCBC = "AESCBC"

const val XMR_KEY_TYPE_AES_CTR = 0x0001
const val XMR_KEY_TYPE_RC4 = 0x0002
const val XMR_KEY_TYPE_AES_ECB = 0x0003
const val XMR_KEY_TYPE_COCKTAIL = 0x0004
const val XMR_KEY_TYPE_AES_CBC = 0x0005
const val XMR_KEY_TYPE_KEY_EXCHANGE = 0x0006
const val XMR_CIPHER_RSA1024 = 0x0001
const val XMR_CIPHER_CHAINED_LICENSE = 0x0002
const val XMR_CIPHER_ECC256 = 0x0003
const val XMR_CIPHER_ECC256_WITH_KZ = 0x0004
const val XMR_CIPHER_TEE_TRANSIENT = 0x0005
const val XMR_CIPHER_ECC256_VIA_SYMMETRIC = 0x0006

data class WrmKey(
    val kid: ByteArray,
    val kidString: String,
    val algId: String,
    val checksum: String = "",
)

data class WrmHeader(
    val version: String,
    val laUrl: String = "",
    val luiUrl: String = "",
    val keys: List<WrmKey> = emptyList(),
    val rawXml: String = "",
)

fun swapGuidEndian(b: ByteArray): ByteArray {
    if (b.size != 16) return b.copyOf()
    val out = b.copyOf()
    out[0] = b[3]; out[1] = b[2]; out[2] = b[1]; out[3] = b[0]
    out[4] = b[5]; out[5] = b[4]
    out[6] = b[7]; out[7] = b[6]
    return out
}

fun formatUuid(b: ByteArray): String {
    if (b.size != 16) return ""
    val h = AmEncoding.toHex(b)
    return "${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20, 32)}"
}

internal fun readU16LE(buf: ByteArray, off: Int): Int =
    (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)

internal fun readU32LE(buf: ByteArray, off: Int): Long =
    (((buf[off].toInt() and 0xFF)) or
        ((buf[off + 1].toInt() and 0xFF) shl 8) or
        ((buf[off + 2].toInt() and 0xFF) shl 16) or
        ((buf[off + 3].toInt() and 0xFF) shl 24)).toLong() and 0xFFFF_FFFFL

internal fun readU16BE(buf: ByteArray, off: Int): Int =
    ((buf[off].toInt() and 0xFF) shl 8) or (buf[off + 1].toInt() and 0xFF)

internal fun readU32BE(buf: ByteArray, off: Int): Long =
    (((buf[off].toInt() and 0xFF) shl 24) or
        ((buf[off + 1].toInt() and 0xFF) shl 16) or
        ((buf[off + 2].toInt() and 0xFF) shl 8) or
        (buf[off + 3].toInt() and 0xFF)).toLong() and 0xFFFF_FFFFL

private fun writeU32BE(buf: ByteArray, off: Int, v: Int) {
    buf[off] = ((v ushr 24) and 0xFF).toByte()
    buf[off + 1] = ((v ushr 16) and 0xFF).toByte()
    buf[off + 2] = ((v ushr 8) and 0xFF).toByte()
    buf[off + 3] = (v and 0xFF).toByte()
}

internal fun writeU16LE(buf: ByteArray, off: Int, v: Int) {
    buf[off] = (v and 0xFF).toByte()
    buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
}

private fun writeU32LE(buf: ByteArray, off: Int, v: Int) {
    buf[off] = (v and 0xFF).toByte()
    buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
    buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
    buf[off + 3] = ((v ushr 24) and 0xFF).toByte()
}

internal fun encodeUtf16LE(text: String): ByteArray {
    val out = ByteArray(text.length * 2)
    for (i in text.indices) writeU16LE(out, i * 2, text[i].code)
    return out
}

/** Decodes UTF-16LE with Go `unicode/utf16.Decode` semantics (unpaired surrogates become U+FFFD). */
internal fun decodeUtf16LE(bytes: ByteArray): String {
    if (bytes.size % 2 != 0) throw IllegalArgumentException("playready: odd byte length in UTF-16LE WRMHEADER")
    val n = bytes.size / 2
    val out = StringBuilder(n)
    var i = 0
    while (i < n) {
        val u = readU16LE(bytes, i * 2)
        when {
            u in 0xD800..0xDBFF -> {
                if (i + 1 < n) {
                    val lo = readU16LE(bytes, (i + 1) * 2)
                    if (lo in 0xDC00..0xDFFF) {
                        out.append(u.toChar())
                        out.append(lo.toChar())
                        i += 2
                    } else {
                        out.append('\uFFFD')
                        i++
                    }
                } else {
                    out.append('\uFFFD')
                    i++
                }
            }
            u in 0xDC00..0xDFFF -> {
                out.append('\uFFFD')
                i++
            }
            else -> {
                out.append(u.toChar())
                i++
            }
        }
    }
    return out.toString()
}

fun buildPlayReadyPsshBox(wrmXml: String): ByteArray {
    val recVal = encodeUtf16LE(wrmXml)
    val proLen = 4 + 2 + 4 + recVal.size
    val pro = ByteArray(proLen)
    writeU32LE(pro, 0, proLen)
    writeU16LE(pro, 4, 1)
    writeU16LE(pro, 6, 1)
    writeU16LE(pro, 8, recVal.size)
    recVal.copyInto(pro, 10)

    val box = ByteArray(32 + pro.size)
    writeU32BE(box, 0, box.size)
    "pssh".encodeToByteArray().copyInto(box, 4)
    PLAYREADY_SYSTEM_ID.copyInto(box, 12)
    writeU32BE(box, 28, pro.size)
    pro.copyInto(box, 32)
    return box
}

private fun asciiAt(buf: ByteArray, from: Int, to: Int): String {
    val chars = CharArray(to - from)
    for (i in from until to) chars[i - from] = (buf[i].toInt() and 0xFF).toChar()
    return chars.concatToString()
}

private fun startsWithBytes(data: ByteArray, prefix: String): Boolean {
    val p = prefix.encodeToByteArray()
    if (data.size < p.size) return false
    for (i in p.indices) if (data[i] != p[i]) return false
    return true
}

private fun trimSpaceBytes(data: ByteArray): ByteArray {
    var start = 0
    var end = data.size
    fun isSpace(b: Int): Boolean = b == 0x20 || b == 0x09 || b == 0x0A || b == 0x0D || b == 0x0B || b == 0x0C
    while (start < end && isSpace(data[start].toInt() and 0xFF)) start++
    while (end > start && isSpace(data[end - 1].toInt() and 0xFF)) end--
    return if (start == 0 && end == data.size) data else data.copyOfRange(start, end)
}

/**
 * Extracts the WRMHEADER XML string from a PSSH box (or concatenated boxes), a
 * raw PlayReady Object (PRO), UTF-16LE XML (BOM or `<\0W\0`), or UTF-8 XML.
 */
fun extractWrmXml(input: ByteArray): String {
    require(input.isNotEmpty()) { "playready: empty WRMHEADER input" }
    if (input.size >= 8 && asciiAt(input, 4, 8) == "pssh") {
        return extractWrmFromPro(extractPlayReadyPsshPayload(input))
    }
    val trimmed = trimSpaceBytes(input)
    if (startsWithBytes(trimmed, "<WRMHEADER") || startsWithBytes(trimmed, "<?xml")) {
        return trimmed.decodeToString()
    }
    if (input.size >= 2 && (input[0].toInt() and 0xFF) == 0xFF && (input[1].toInt() and 0xFF) == 0xFE) {
        return decodeUtf16LE(input.copyOfRange(2, input.size)).trim()
    }
    if (input.size >= 4 && input[0] == '<'.code.toByte() && input[1] == 0.toByte() &&
        input[2] == 'W'.code.toByte() && input[3] == 0.toByte()
    ) {
        return decodeUtf16LE(input).trim()
    }
    return extractWrmFromPro(input)
}

private fun extractPlayReadyPsshPayload(data: ByteArray): ByteArray {
    var at = 0
    var lastNonPr: ByteArray? = null
    while (at < data.size) {
        if (data.size - at < 8) throw IllegalArgumentException("playready: truncated PSSH box header")
        val type = asciiAt(data, at + 4, at + 8)
        if (type != "pssh") throw IllegalArgumentException("playready: unexpected box type \"$type\"")
        var size = readU32BE(data, at)
        if (size == 0L) size = (data.size - at).toLong()
        if (size < 32 || size > data.size - at) throw IllegalArgumentException("playready: invalid PSSH box size $size")
        val box = data.copyOfRange(at, at + size.toInt())
        at += size.toInt()
        if (!box.copyOfRange(12, 28).contentEquals(PLAYREADY_SYSTEM_ID)) {
            lastNonPr = box.copyOfRange(12, 28)
            continue
        }
        val version = box[8].toInt() and 0xFF
        var pos = 28L
        if (version == 1) {
            if (pos + 4 > box.size) throw IllegalArgumentException("playready: truncated v1 PSSH KID count")
            val kidCount = readU32BE(box, pos.toInt())
            pos += 4 + kidCount * 16
        } else if (version != 0) {
            throw IllegalArgumentException("playready: unsupported PSSH version $version")
        }
        if (pos + 4 > box.size) throw IllegalArgumentException("playready: truncated PSSH data length")
        val dataLen = readU32BE(box, pos.toInt())
        pos += 4
        if (dataLen == 0L || pos + dataLen > box.size) {
            throw IllegalArgumentException("playready: invalid PSSH PlayReady payload")
        }
        return box.copyOfRange(pos.toInt(), (pos + dataLen).toInt())
    }
    if (lastNonPr != null) {
        throw IllegalArgumentException("playready: PSSH system ID ${AmEncoding.toHex(lastNonPr)} is not PlayReady")
    }
    throw IllegalArgumentException("playready: no PlayReady PSSH box found")
}

private fun extractWrmFromPro(pro: ByteArray): String {
    if (pro.size < 10) throw IllegalArgumentException("playready: PlayReady Object too short")
    val totalLen = readU32LE(pro, 0)
    if (totalLen < 10 || totalLen > pro.size) {
        throw IllegalArgumentException("playready: invalid PlayReady Object length $totalLen (have ${pro.size})")
    }
    val recCount = readU16LE(pro, 4)
    var at = 6
    repeat(recCount) {
        if (at + 4 > totalLen) throw IllegalArgumentException("playready: truncated PRO record header")
        val recType = readU16LE(pro, at)
        val recLen = readU16LE(pro, at + 2)
        at += 4
        if (at + recLen > totalLen) throw IllegalArgumentException("playready: truncated PRO record value")
        val value = pro.copyOfRange(at, at + recLen)
        at += recLen
        if (recType == 1) {
            val s = decodeUtf16LE(value)
            return s.trim().trimEnd('\u0000')
        }
    }
    throw IllegalArgumentException("playready: PlayReady Object contains no WRMHEADER record")
}

private fun trimText(s: String): String = s.trim()

/**
 * Parses WRMHEADER v4.0 / v4.1 / v4.2 / v4.3 using the same field layout as the
 * Go `encoding/xml` structs in `wrmheader.go`.
 */
fun parseWrmHeader(input: ByteArray): WrmHeader {
    val rawXml = extractWrmXml(input)
    return parseWrmXml(rawXml)
}

private fun parseWrmXml(rawXml: String): WrmHeader {
    val doc = try {
        parsePrXmlDocument(rawXml.encodeToByteArray())
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("playready: parse WRMHEADER XML: ${e.message}")
    }
    if (doc.local != "WRMHEADER") throw IllegalArgumentException("playready: root XML element is not WRMHEADER")
    val version = trimText(doc.attr("version") ?: "")
    val data = doc.child("DATA")
    val protectInfo = data?.child("PROTECTINFO")
    val laUrl = trimText(data?.child("LA_URL")?.text?.toString() ?: "")
    val luiUrl = trimText(data?.child("LUI_URL")?.text?.toString() ?: "")
    val defaultAlg = trimText(protectInfo?.child("ALGID")?.text?.toString() ?: "").uppercase()
    val keys = ArrayList<WrmKey>()

    fun addKey(b64Kid: String, alg: String, checksum: String) {
        val cleaned = b64Kid.trim()
        if (cleaned.isEmpty()) return
        val rawKid = try {
            prBase64Decode(cleaned)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("playready: decode WRMHEADER KID: ${e.message}")
        }
        if (rawKid.size != 16) throw IllegalArgumentException("playready: invalid KID length ${rawKid.size}")
        val uuid = swapGuidEndian(rawKid)
        var a = alg.trim().uppercase()
        if (a.isEmpty()) a = defaultAlg
        keys.add(WrmKey(kid = uuid, kidString = formatUuid(uuid), algId = a, checksum = checksum.trim()))
    }

    // v4.0: <DATA><KID>...</KID><PROTECTINFO><ALGID>...</ALGID></PROTECTINFO>
    val dataKid = data?.child("KID")?.text?.toString()?.trim() ?: ""
    if (dataKid.isNotEmpty()) addKey(dataKid, defaultAlg, data?.child("CHECKSUM")?.text?.toString() ?: "")
    // v4.1: <DATA><PROTECTINFO><KID VALUE="..." ALGID="..."/></PROTECTINFO>
    val piKid = protectInfo?.child("KID")
    if (piKid != null) {
        addKey(piKid.attr("VALUE") ?: "", piKid.attr("ALGID") ?: "", piKid.attr("CHECKSUM") ?: "")
    }
    // v4.2 / v4.3: <DATA><PROTECTINFO><KIDS><KID VALUE="..." ALGID="..."/></KIDS></PROTECTINFO>
    val kidsNode = protectInfo?.child("KIDS")
    if (kidsNode != null) {
        for (k in kidsNode.childrenNamed("KID")) {
            addKey(k.attr("VALUE") ?: "", k.attr("ALGID") ?: "", k.attr("CHECKSUM") ?: "")
        }
    }
    if (keys.isEmpty()) throw IllegalArgumentException("playready: WRMHEADER contains no KIDs")
    return WrmHeader(version = version, laUrl = laUrl, luiUrl = luiUrl, keys = keys, rawXml = rawXml)
}

// ---------------------------------------------------------------------------
// XMR license tree walk (structural; ECC decryption lives in PlayReadyXmr.kt)
// ---------------------------------------------------------------------------

internal const val XMR_FLAG_MUST_UNDERSTAND = 0x0001
internal const val XMR_FLAG_CONTAINER = 0x0002

internal const val XMR_OBJ_OUTER_CONTAINER = 0x0001
internal const val XMR_OBJ_GLOBAL_POLICY = 0x0002
internal const val XMR_OBJ_PLAYBACK_POLICY = 0x0004
internal const val XMR_OBJ_KEY_MATERIAL_CONTAINER = 0x0009
internal const val XMR_OBJ_CONTENT_KEY = 0x000A
internal const val XMR_OBJ_SIGNATURE = 0x000B
internal const val XMR_OBJ_ECC_DEVICE_KEY = 0x002A
internal const val XMR_OBJ_AUX_KEY = 0x0051

/** Parsed XMR header / content key descriptor (no embedded keys). */
data class XmrContentKey(
    val kid: ByteArray,
    val kidString: String,
    val keyType: Int,
    val cipherType: Int,
    val encryptedKey: ByteArray,
)

data class XmrLicenseInfo(
    val version: Int,
    val rightsId: ByteArray,
    val contentKeys: List<XmrContentKey>,
)

internal class PrXmrContentKey(
    val kidLe: ByteArray,
    val keyType: Int,
    val cipherType: Int,
    val encrypted: ByteArray,
)

internal class XmrScan {
    val contentKeys = ArrayList<PrXmrContentKey>()
    var deviceKeyRaw: ByteArray? = null
    var auxKey: ByteArray? = null
    var signature: ByteArray? = null
    var sigOffset: Int = -1
}

internal class XmrScanResult(
    val version: Int,
    val rightsId: ByteArray,
    val scan: XmrScan,
)

private fun buildXmrError(objType: Int, objLen: Long): IllegalArgumentException =
    IllegalArgumentException("playready: invalid XMR object 0x${objType.toString(16).padStart(4, '0')} length $objLen")

/** Faithful port of `walkXMRObjects`; nested containers ignore padding. */
internal fun walkXmrObjects(data: ByteArray, base: Int, allowPadding: Boolean, scan: XmrScan) {
    var at = 0
    while (at < data.size) {
        if (allowPadding && scan.signature != null) {
            val rest = data.copyOfRange(at, data.size).decodeToString()
            if (rest.all { it.isWhitespace() }) return
        }
        if (at + 8 > data.size) throw IllegalArgumentException("playready: truncated XMR object header")
        val flags = readU16BE(data, at)
        val objType = readU16BE(data, at + 2)
        val objLen = readU32BE(data, at + 4)
        if (objLen < 8 || objLen > data.size - at) throw buildXmrError(objType, objLen)
        val payload = data.copyOfRange(at + 8, at + objLen.toInt())
        val objAbs = base + at
        at += objLen.toInt()

        if ((flags and XMR_FLAG_CONTAINER) != 0 || objType == XMR_OBJ_OUTER_CONTAINER ||
            objType == XMR_OBJ_KEY_MATERIAL_CONTAINER || objType == XMR_OBJ_PLAYBACK_POLICY
        ) {
            walkXmrObjects(payload, objAbs + 8, false, scan)
            continue
        }
        when (objType) {
            XMR_OBJ_ECC_DEVICE_KEY -> {
                if (payload.size < 4) throw IllegalArgumentException("playready: truncated XMR ECCDeviceKey object")
                val curveType = readU16BE(payload, 0)
                val keyLen = readU16BE(payload, 2)
                if (curveType != 1 || keyLen != 64 || 4 + keyLen > payload.size) {
                    throw IllegalArgumentException("playready: unsupported XMR ECCDeviceKey parameters")
                }
                scan.deviceKeyRaw = payload.copyOfRange(4, 4 + keyLen)
            }
            XMR_OBJ_CONTENT_KEY -> scan.contentKeys.add(parseXmrContentKey(payload))
            XMR_OBJ_AUX_KEY -> {
                val k = parseXmrAuxKey(payload)
                if (scan.auxKey == null) scan.auxKey = k
            }
            XMR_OBJ_SIGNATURE -> {
                if (payload.size < 4) throw IllegalArgumentException("playready: truncated XMR Signature object")
                val sigLen = readU16BE(payload, 2)
                if (sigLen != 16 || 4 + sigLen > payload.size) {
                    throw IllegalArgumentException("playready: invalid XMR Signature length")
                }
                if (scan.signature == null) {
                    scan.signature = payload.copyOfRange(4, 4 + sigLen)
                    scan.sigOffset = objAbs
                }
            }
        }
    }
}

private fun parseXmrAuxKey(payload: ByteArray): ByteArray {
    if (payload.size < 2) throw IllegalArgumentException("playready: truncated XMR AuxKey object")
    val count = readU16BE(payload, 0)
    var at = 2
    if (count <= 0) throw IllegalArgumentException("playready: XMR AuxKey object has no keys")
    for (i in 0 until count) {
        if (at + 20 > payload.size) throw IllegalArgumentException("playready: truncated XMR AuxKey entry")
        if (i == 0) return payload.copyOfRange(at + 4, at + 20)
        at += 20
    }
    throw IllegalArgumentException("playready: XMR AuxKey object has no keys")
}

private fun parseXmrContentKey(payload: ByteArray): PrXmrContentKey {
    if (payload.size < 22) throw IllegalArgumentException("playready: truncated XMR ContentKey object")
    val keyLen = readU16BE(payload, 20)
    if (keyLen == 0 || 22 + keyLen > payload.size) {
        throw IllegalArgumentException("playready: truncated XMR ContentKey encrypted payload")
    }
    return PrXmrContentKey(
        kidLe = payload.copyOfRange(0, 16),
        keyType = readU16BE(payload, 16),
        cipherType = readU16BE(payload, 18),
        encrypted = payload.copyOfRange(22, 22 + keyLen),
    )
}

internal fun scanXmr(raw: ByteArray, allowPadding: Boolean): XmrScanResult {
    if (raw.size < 24) throw IllegalArgumentException("playready: XMR license too short")
    if (!(raw[0] == 'X'.code.toByte() && raw[1] == 'M'.code.toByte() && raw[2] == 'R'.code.toByte() && raw[3] == 0.toByte())) {
        throw IllegalArgumentException("playready: invalid XMR magic \"${asciiAt(raw, 0, 4)}\"")
    }
    val version = readU32BE(raw, 4)
    if (version < 1 || version > 3) throw IllegalArgumentException("playready: unsupported XMR version $version")
    val scan = XmrScan()
    walkXmrObjects(raw.copyOfRange(24, raw.size), 24, allowPadding, scan)
    return XmrScanResult(version.toInt(), raw.copyOfRange(8, 24), scan)
}

/**
 * Structural XMR parse: walks the object tree and returns the canonical
 * (big-endian) KIDs and wrapped key descriptors without decrypting them.
 */
fun parseXmrStructure(raw: ByteArray): XmrLicenseInfo {
    val result = scanXmr(raw, allowPadding = false)
    val keys = result.scan.contentKeys.map { ck ->
        val kid = swapGuidEndian(ck.kidLe)
        XmrContentKey(
            kid = kid,
            kidString = formatUuid(kid),
            keyType = ck.keyType,
            cipherType = ck.cipherType,
            encryptedKey = ck.encrypted,
        )
    }
    return XmrLicenseInfo(result.version, result.rightsId, keys)
}

// ---------------------------------------------------------------------------
// PlayReady symmetric primitives (AES-CBC PKCS#7, AES-ECB, AES-CMAC)
// ---------------------------------------------------------------------------

internal fun prAesCbcEncryptPkcs7(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
    require(key.size == 16 || key.size == 24 || key.size == 32) { "playready: AES-CBC: invalid key length" }
    if (iv.size != 16) throw IllegalArgumentException("playready: AES-CBC: bad IV length")
    val pad = 16 - data.size % 16
    val out = data.copyOf(data.size + pad)
    for (i in data.size until out.size) out[i] = pad.toByte()
    return AmCrypto.aesCbcEncrypt(key, iv, out, pkcs7Padding = false)
}

internal fun prAesCbcDecryptPkcs7(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
    require(key.size == 16 || key.size == 24 || key.size == 32) { "playready: AES-CBC: invalid key length" }
    if (iv.size != 16 || data.isEmpty() || data.size % 16 != 0) {
        throw IllegalArgumentException("playready: AES-CBC: bad IV or data length")
    }
    val out = AmCrypto.aesCbcDecrypt(key, iv, data, pkcs7Padding = false)
    val pad = out[out.size - 1].toInt() and 0xFF
    if (pad == 0 || pad > 16 || pad > out.size) throw IllegalArgumentException("playready: AES-CBC: invalid PKCS#7 padding")
    for (i in out.size - pad until out.size) {
        if ((out[i].toInt() and 0xFF) != pad) throw IllegalArgumentException("playready: AES-CBC: invalid PKCS#7 padding")
    }
    return out.copyOfRange(0, out.size - pad)
}

internal fun prAesEcbEncrypt(key: ByteArray, plaintext: ByteArray): ByteArray {
    require(key.size == 16 || key.size == 24 || key.size == 32) { "playready: AES-ECB: invalid key length" }
    if (plaintext.isEmpty() || plaintext.size % 16 != 0) {
        throw IllegalArgumentException("playready: AES-ECB: input is not a whole number of blocks")
    }
    return AmCrypto.aesEcbEncrypt(key, plaintext)
}

internal fun prAesEcbDecrypt(key: ByteArray, ciphertext: ByteArray): ByteArray {
    require(key.size == 16 || key.size == 24 || key.size == 32) { "playready: AES-ECB: invalid key length" }
    if (ciphertext.isEmpty() || ciphertext.size % 16 != 0) {
        throw IllegalArgumentException("playready: AES-ECB: input is not a whole number of blocks")
    }
    return AmCrypto.aesEcbDecrypt(key, ciphertext)
}

/** AES-CMAC as defined in RFC 4493 (Go `playready.aesCMAC`). */
internal fun prAesCmac(key: ByteArray, message: ByteArray): ByteArray {
    require(key.size == 16) { "playready: AES-CMAC: invalid key length" }
    fun shift(src: ByteArray): ByteArray {
        val out = ByteArray(16)
        for (i in 0 until 16) {
            val v = ((src[i].toInt() and 0xFF) shl 1) and 0xFF
            val carry = if (i < 15) ((src[i + 1].toInt() and 0xFF) ushr 7) else 0
            out[i] = (v or carry).toByte()
        }
        if ((src[0].toInt() and 0x80) != 0) out[15] = (out[15].toInt() xor 0x87).toByte()
        return out
    }
    val l = AmCrypto.aesEcbEncrypt(key, ByteArray(16))
    val k1 = shift(l)
    val k2 = shift(k1)
    val n = maxOf(1, (message.size + 15) / 16)
    val complete = message.isNotEmpty() && message.size % 16 == 0
    val last = ByteArray(16)
    val lastStart = (n - 1) * 16
    val rem = message.size - lastStart
    if (rem > 0) message.copyInto(last, 0, lastStart, message.size)
    if (complete) {
        for (i in 0 until 16) last[i] = (last[i].toInt() xor k1[i].toInt()).toByte()
    } else {
        last[rem] = 0x80.toByte()
        for (i in 0 until 16) last[i] = (last[i].toInt() xor k2[i].toInt()).toByte()
    }
    var x = ByteArray(16)
    for (b in 0 until n - 1) {
        for (i in 0 until 16) x[i] = (x[i].toInt() xor message[b * 16 + i].toInt()).toByte()
        x = AmCrypto.aesEcbEncrypt(key, x)
    }
    for (i in 0 until 16) x[i] = (x[i].toInt() xor last[i].toInt()).toByte()
    return AmCrypto.aesEcbEncrypt(key, x)
}

/**
 * Standard Base64 decoding matching Go `encoding/base64` (`StdEncoding`, or
 * `StdEncoding.Strict()` when [strict] is true): `\r`/`\n` ignored, padding
 * required, trailing bits must be zero in strict mode.
 */
internal fun prBase64Decode(text: String, strict: Boolean = false): ByteArray {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val clean = StringBuilder(text.length)
    for (ch in text) {
        if (ch == '\r' || ch == '\n') continue
        clean.append(ch)
    }
    val s = clean.toString()
    if (s.isEmpty()) return ByteArray(0)
    if (s.length % 4 != 0) throw IllegalArgumentException("playready: illegal base64 data length")
    val out = ArrayList<Byte>(s.length / 4 * 3)
    fun valAt(c: Char): Int = alphabet.indexOf(c)
    var i = 0
    while (i < s.length) {
        val last = i + 4 == s.length
        val va = valAt(s[i]); val vb = valAt(s[i + 1])
        if (va < 0 || vb < 0) throw IllegalArgumentException("playready: illegal base64 data")
        val c = s[i + 2]; val d = s[i + 3]
        if (c == '=') {
            if (!last || d != '=') throw IllegalArgumentException("playready: illegal base64 padding")
            if (strict && (vb and 0x0F) != 0) throw IllegalArgumentException("playready: illegal base64 trailing bits")
            out.add((((va shl 2) or (vb ushr 4)) and 0xFF).toByte())
        } else if (d == '=') {
            if (!last) throw IllegalArgumentException("playready: illegal base64 padding")
            val vc = valAt(c)
            if (vc < 0) throw IllegalArgumentException("playready: illegal base64 data")
            if (strict && (vc and 0x03) != 0) throw IllegalArgumentException("playready: illegal base64 trailing bits")
            out.add((((va shl 2) or (vb ushr 4)) and 0xFF).toByte())
            out.add(((((vb and 0x0F) shl 4) or (vc ushr 2)) and 0xFF).toByte())
        } else {
            val vc = valAt(c); val vd = valAt(d)
            if (vc < 0 || vd < 0) throw IllegalArgumentException("playready: illegal base64 data")
            out.add((((va shl 2) or (vb ushr 4)) and 0xFF).toByte())
            out.add(((((vb and 0x0F) shl 4) or (vc ushr 2)) and 0xFF).toByte())
            out.add(((((vc and 0x03) shl 6) or vd) and 0xFF).toByte())
        }
        i += 4
    }
    return out.toByteArray()
}
