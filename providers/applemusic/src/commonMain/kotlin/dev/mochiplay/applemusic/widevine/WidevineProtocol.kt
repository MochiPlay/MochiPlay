package dev.mochiplay.applemusic.widevine

import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding

/** Widevine DRM System ID UUID: edef8ba9-79d6-4ace-a3c8-27dcd51d21ed */
val WIDEVINE_SYSTEM_ID: ByteArray = byteArrayOf(
    0xED.toByte(), 0xEF.toByte(), 0x8B.toByte(), 0xA9.toByte(),
    0x79, 0xD6.toByte(), 0x4A, 0xCE.toByte(),
    0xA3.toByte(), 0xC8.toByte(), 0x27, 0xDC.toByte(),
    0xD5.toByte(), 0x1D, 0x21, 0xED.toByte(),
)
const val WIDEVINE_SYSTEM_ID_STRING = "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"

const val DEVICE_TYPE_CHROME: Int = 1
const val DEVICE_TYPE_ANDROID: Int = 2
const val SECURITY_LEVEL_L1: Int = 1
const val SECURITY_LEVEL_L2: Int = 2
const val SECURITY_LEVEL_L3: Int = 3

/** Widevine License_KeyContainer_KeyType enum values. */
const val KEY_TYPE_SIGNING: Int = 1
const val KEY_TYPE_CONTENT: Int = 2
const val KEY_TYPE_KEY_CONTROL: Int = 3
const val KEY_TYPE_OPERATOR_SESSION: Int = 4
const val KEY_TYPE_ENTITLEMENT: Int = 5
const val KEY_TYPE_OEM_CONTENT: Int = 6

/** Widevine LicenseType enum values for license requests. */
const val LICENSE_STREAMING: Int = 1
const val LICENSE_OFFLINE: Int = 2
const val LICENSE_AUTOMATIC: Int = 3

/**
 * Minimal protobuf wire-format encoder/decoder (varint + length-delimited),
 * mirroring the reference `widevine/protobuf.go`.
 */
internal object ProtoWire {
    const val WIRE_VARINT = 0
    const val WIRE_FIXED64 = 1
    const val WIRE_BYTES = 2
    const val WIRE_FIXED32 = 5

    data class Field(val number: Int, val wireType: Int, val varint: Long = 0L, val bytes: ByteArray = ByteArray(0))

    fun writeVarint(out: MutableList<Byte>, value: Long) {
        var v = value
        while ((v and 0x7FL.inv()) != 0L) {
            out.add(((v and 0x7FL) or 0x80L).toByte())
            v = v ushr 7
        }
        out.add((v and 0x7FL).toByte())
    }

    fun encodeVarintField(fieldNumber: Int, value: Long): ByteArray {
        val out = mutableListOf<Byte>()
        writeVarint(out, ((fieldNumber shl 3) or WIRE_VARINT).toLong())
        writeVarint(out, value)
        return out.toByteArray()
    }

    fun encodeBytesField(fieldNumber: Int, value: ByteArray): ByteArray {
        val out = mutableListOf<Byte>()
        writeVarint(out, ((fieldNumber shl 3) or WIRE_BYTES).toLong())
        writeVarint(out, value.size.toLong())
        for (b in value) out.add(b)
        return out.toByteArray()
    }

    fun encodeMessage(vararg parts: ByteArray): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var off = 0
        for (p in parts) {
            p.copyInto(out, off)
            off += p.size
        }
        return out
    }

    /** Lenient legacy decoder kept for source compatibility (varint and bytes fields only). */
    fun decode(data: ByteArray): List<Field> {
        val fields = mutableListOf<Field>()
        var pos = 0
        fun readVarint(): Long {
            var shift = 0
            var result = 0L
            while (pos < data.size && shift < 64) {
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            throw IllegalArgumentException("widevine: truncated or overflowed protobuf varint")
        }
        while (pos < data.size) {
            val tag = readVarint()
            val number = (tag ushr 3).toInt()
            val wireType = (tag and 7L).toInt()
            require(number > 0) { "widevine: invalid protobuf field number 0" }
            when (wireType) {
                WIRE_VARINT -> fields.add(Field(number, wireType, varint = readVarint()))
                WIRE_FIXED64 -> {
                    require(pos + 8 <= data.size) { "widevine: truncated fixed64" }
                    pos += 8
                }
                WIRE_BYTES -> {
                    val len = readVarint().toInt()
                    require(len >= 0 && pos + len <= data.size) { "widevine: truncated length-delimited field" }
                    fields.add(Field(number, wireType, bytes = data.copyOfRange(pos, pos + len)))
                    pos += len
                }
                WIRE_FIXED32 -> {
                    require(pos + 4 <= data.size) { "widevine: truncated fixed32" }
                    pos += 4
                }
                else -> throw IllegalArgumentException("widevine: unsupported protobuf wire type $wireType")
            }
        }
        return fields
    }
}

/** One decoded protobuf wire value (mirrors Go `widevine.value`). */
internal class ProtoValue(
    val num: Long,
    val bytes: ByteArray?,
    val isNum: Boolean,
    val fixed: Boolean,
)

/** Decoded protobuf fields grouped by field number (mirrors Go `widevine.fields`). */
internal class ProtoFields(private val byNumber: Map<Int, List<ProtoValue>>) {
    operator fun get(number: Int): List<ProtoValue> = byNumber[number] ?: emptyList()

    val fieldNumbers: Set<Int> get() = byNumber.keys

    fun numberOf(number: Int): Long? {
        val vs = byNumber[number]
        return if (vs != null && vs.isNotEmpty() && vs[0].isNum) vs[0].num else null
    }

    fun bytesOf(number: Int): ByteArray? {
        val vs = byNumber[number]
        return if (vs != null && vs.isNotEmpty() && !vs[0].isNum && !vs[0].fixed) vs[0].bytes else null
    }

    fun allBytesOf(number: Int): List<ByteArray> =
        byNumber[number].orEmpty().filter { !it.isNum && !it.fixed }.mapNotNull { it.bytes }
}

/**
 * Reads an unsigned base-128 varint the way `encoding/binary.Uvarint` does.
 * Returns null on truncation/overflow; otherwise value and the index after it.
 */
internal class Uvarint(val value: Long, val next: Int)

internal fun readUvarint(data: ByteArray, start: Int, end: Int = data.size): Uvarint? {
    var value = 0L
    var shift = 0
    var i = start
    while (i < end && shift < 64) {
        val b = data[i].toInt() and 0xFF
        if (shift == 63 && b > 1) return null // overflow
        value = value or ((b and 0x7F).toLong() shl shift)
        i++
        if ((b and 0x80) == 0) return Uvarint(value, i)
        shift += 7
    }
    return null
}

/** Faithful port of Go `widevine.decode` (all wire types, per-field value lists). */
internal fun decodeWidevineFields(data: ByteArray): ProtoFields {
    val out = LinkedHashMap<Int, MutableList<ProtoValue>>()
    var at = 0
    fun truncated(): Nothing = throw IllegalArgumentException("widevine: protobuf: truncated message")
    while (at < data.size) {
        val tagRes = readUvarint(data, at) ?: truncated()
        at = tagRes.next
        val tag = tagRes.value
        val num = tag ushr 3
        if (num <= 0 || num > (1L shl 29) - 1) {
            throw IllegalArgumentException("widevine: protobuf: invalid field number")
        }
        val wireType = (tag and 7L).toInt()
        val n = num.toInt()
        when (wireType) {
            0 -> {
                val v = readUvarint(data, at) ?: truncated()
                at = v.next
                out.getOrPut(n) { mutableListOf() }.add(ProtoValue(v.value, null, isNum = true, fixed = false))
            }
            1 -> {
                if (data.size.toLong() - at < 8) truncated()
                val bytes = data.copyOfRange(at, at + 8)
                at += 8
                out.getOrPut(n) { mutableListOf() }.add(ProtoValue(0, bytes, isNum = false, fixed = true))
            }
            2 -> {
                val lenRes = readUvarint(data, at) ?: truncated()
                at = lenRes.next
                val size = lenRes.value
                if (size < 0 || size > data.size.toLong() - at) truncated()
                val bytes = data.copyOfRange(at, at + size.toInt())
                at += size.toInt()
                out.getOrPut(n) { mutableListOf() }.add(ProtoValue(0, bytes, isNum = false, fixed = false))
            }
            5 -> {
                if (data.size.toLong() - at < 4) truncated()
                val bytes = data.copyOfRange(at, at + 4)
                at += 4
                out.getOrPut(n) { mutableListOf() }.add(ProtoValue(0, bytes, isNum = false, fixed = true))
            }
            else -> throw IllegalArgumentException("widevine: protobuf: unknown wire type")
        }
    }
    return ProtoFields(out)
}

/** Parsed Widevine PSSH box or raw WidevinePsshData protobuf. */
data class WidevinePssh(
    val version: Int,
    val initData: ByteArray,
    val kids: List<ByteArray>,
    val provider: String = "",
    val contentId: ByteArray = ByteArray(0),
    val systemId: ByteArray = WIDEVINE_SYSTEM_ID.copyOf(),
) {
    override fun equals(other: Any?): Boolean =
        other is WidevinePssh && version == other.version && initData.contentEquals(other.initData) &&
            kids.size == other.kids.size && kids.indices.all { kids[it].contentEquals(other.kids[it]) } &&
            provider == other.provider && contentId.contentEquals(other.contentId) &&
            systemId.contentEquals(other.systemId)

    override fun hashCode(): Int {
        var r = version
        r = 31 * r + initData.contentHashCode()
        for (k in kids) r = 31 * r + k.contentHashCode()
        r = 31 * r + provider.hashCode()
        r = 31 * r + contentId.contentHashCode()
        r = 31 * r + systemId.contentHashCode()
        return r
    }
}

private fun readU32BE(buf: ByteArray, offset: Int): Long =
    (((buf[offset].toInt() and 0xFF) shl 24) or
        ((buf[offset + 1].toInt() and 0xFF) shl 16) or
        ((buf[offset + 2].toInt() and 0xFF) shl 8) or
        (buf[offset + 3].toInt() and 0xFF)).toLong() and 0xFFFF_FFFFL

private fun writeU32BE(buf: ByteArray, offset: Int, value: Int) {
    buf[offset] = ((value ushr 24) and 0xFF).toByte()
    buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
    buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
    buf[offset + 3] = (value and 0xFF).toByte()
}

fun buildWidevinePsshBox(vararg kids: ByteArray): ByteArray {
    val parts = kids.map { kid ->
        val k = if (kid.size > 16) kid.copyOfRange(kid.size - 16, kid.size) else kid
        ProtoWire.encodeBytesField(2, k)
    }
    val data = ProtoWire.encodeMessage(*parts.toTypedArray())
    val box = ByteArray(32 + data.size)
    writeU32BE(box, 0, box.size)
    "pssh".encodeToByteArray().copyInto(box, 4)
    WIDEVINE_SYSTEM_ID.copyInto(box, 12)
    writeU32BE(box, 28, data.size)
    data.copyInto(box, 32)
    return box
}

/**
 * Parses a Widevine `pssh` box (v0/v1), a concatenation of `pssh` boxes
 * (selecting the Widevine box), or raw WidevinePsshData protobuf bytes.
 */
fun parseWidevinePssh(input: ByteArray): WidevinePssh {
    require(input.isNotEmpty()) { "widevine: empty PSSH data" }
    if (input.size >= 8 && asciiString(input, 4, 8) == "pssh") {
        return parseWidevinePsshBoxes(input)
    }
    return parseRawWidevinePsshData(input, 0, emptyList())
}

private fun asciiString(buf: ByteArray, from: Int, to: Int): String {
    val chars = CharArray(to - from)
    for (i in from until to) chars[i - from] = (buf[i].toInt() and 0xFF).toChar()
    return chars.concatToString()
}

private fun parseWidevinePsshBoxes(data: ByteArray): WidevinePssh {
    var at = 0
    var lastNonWv: ByteArray? = null
    while (at < data.size) {
        if (data.size - at < 8) throw IllegalArgumentException("widevine: truncated PSSH box header")
        val type = asciiString(data, at + 4, at + 8)
        if (type != "pssh") throw IllegalArgumentException("widevine: unexpected box type \"$type\"")
        var size = readU32BE(data, at)
        if (size == 0L) size = (data.size - at).toLong()
        if (size < 32 || at + size > data.size) {
            throw IllegalArgumentException("widevine: invalid PSSH box size $size (have ${data.size - at})")
        }
        val box = data.copyOfRange(at, at + size.toInt())
        at += size.toInt()
        val sysId = box.copyOfRange(12, 28)
        if (!sysId.contentEquals(WIDEVINE_SYSTEM_ID)) {
            lastNonWv = sysId
            continue
        }
        return parseSingleWidevinePsshBox(box)
    }
    if (lastNonWv != null) {
        throw IllegalArgumentException("widevine: PSSH system ID ${AmEncoding.toHex(lastNonWv)} is not Widevine")
    }
    throw IllegalArgumentException("widevine: no Widevine PSSH box found")
}

private fun parseSingleWidevinePsshBox(box: ByteArray): WidevinePssh {
    val version = box[8].toInt() and 0xFF
    var at = 28
    val v1Kids = mutableListOf<ByteArray>()
    if (version == 1) {
        if (at + 4 > box.size) throw IllegalArgumentException("widevine: truncated v1 PSSH KID count")
        val kidCount = readU32BE(box, at)
        at += 4
        if (kidCount > (box.size - at).toLong() / 16) throw IllegalArgumentException("widevine: truncated v1 PSSH KID list")
        repeat(kidCount.toInt()) {
            v1Kids.add(box.copyOfRange(at, at + 16))
            at += 16
        }
    } else if (version != 0) {
        throw IllegalArgumentException("widevine: unsupported PSSH version $version")
    }
    if (at + 4 > box.size) throw IllegalArgumentException("widevine: truncated PSSH data length")
    val dataLen = readU32BE(box, at)
    at += 4
    if (dataLen > (box.size - at).toLong()) throw IllegalArgumentException("widevine: truncated PSSH payload")
    if (dataLen > 0) {
        return parseRawWidevinePsshData(box.copyOfRange(at, at + dataLen.toInt()), version, v1Kids)
    }
    if (v1Kids.isNotEmpty()) {
        val parts = v1Kids.map { ProtoWire.encodeBytesField(2, it) }.toTypedArray()
        val synthesized = ProtoWire.encodeMessage(*parts)
        return WidevinePssh(
            version = version,
            initData = synthesized,
            kids = dedupBytes(v1Kids),
            provider = "",
            contentId = ByteArray(0),
        )
    }
    throw IllegalArgumentException("widevine: PSSH box has no data or KIDs")
}

private fun parseRawWidevinePsshData(payload: ByteArray, version: Int, extraKids: List<ByteArray>): WidevinePssh {
    val fields = try {
        decodeWidevineFields(payload)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("widevine: invalid WidevinePsshData payload: ${e.message}")
    }
    val kids = mutableListOf<ByteArray>()
    for (k in fields.allBytesOf(2)) {
        if (k.isNotEmpty()) kids.add(k.copyOf())
    }
    kids.addAll(extraKids)
    val providerRaw = fields.bytesOf(3) ?: ByteArray(0)
    val contentIdRaw = fields.bytesOf(4) ?: ByteArray(0)
    return WidevinePssh(
        version = version,
        initData = payload.copyOf(),
        kids = dedupBytes(kids),
        provider = providerRaw.decodeToString(),
        contentId = contentIdRaw.copyOf(),
    )
}

internal fun dedupBytes(input: List<ByteArray>): List<ByteArray> {
    if (input.isEmpty()) return emptyList()
    val seen = HashSet<String>()
    val out = ArrayList<ByteArray>(input.size)
    for (item in input) {
        val hex = AmEncoding.toHex(item)
        if (seen.add(hex)) out.add(item)
    }
    return out
}

/** Widevine service certificate request message (`\x08\x04`). */
fun serviceCertificateChallenge(): ByteArray = byteArrayOf(0x08, 0x04)

/** AES-128-CMAC (RFC 4493) for Widevine license key derivation & MAC verification. */
internal fun aesCmac(key: ByteArray, message: ByteArray): ByteArray {
    require(key.size == 16) { "CMAC key must be 16 bytes" }
    fun shiftLeftOne(src: ByteArray): ByteArray {
        val out = ByteArray(16)
        var carry = 0
        for (i in 15 downTo 0) {
            val v = (src[i].toInt() and 0xFF)
            out[i] = ((v shl 1) or carry).toByte()
            carry = (v ushr 7) and 1
        }
        if ((src[0].toInt() and 0x80) != 0) out[15] = (out[15].toInt() xor 0x87).toByte()
        return out
    }
    val l = AmCrypto.aesEcbEncrypt(key, ByteArray(16))
    val k1 = shiftLeftOne(l)
    val k2 = shiftLeftOne(k1)
    val n = if (message.isEmpty()) 1 else (message.size + 15) / 16
    val complete = message.isNotEmpty() && (message.size % 16) == 0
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
    for (i in 0 until n - 1) {
        val block = ByteArray(16)
        for (j in 0 until 16) block[j] = (x[j].toInt() xor message[i * 16 + j].toInt()).toByte()
        x = AmCrypto.aesEcbEncrypt(key, block)
    }
    val finalBlock = ByteArray(16)
    for (j in 0 until 16) finalBlock[j] = (x[j].toInt() xor last[j].toInt()).toByte()
    return AmCrypto.aesEcbEncrypt(key, finalBlock)
}

/** Derives a 16-byte Widevine context key (`counter || label || 0x00 || context || bitLenBE`). */
internal fun deriveWidevineContextKey(
    macKey: ByteArray,
    label: String,
    context: ByteArray,
    outBits: Int,
    counter: Int = 1,
): ByteArray {
    val labelBytes = label.encodeToByteArray()
    val payload = ByteArray(1 + labelBytes.size + 1 + context.size + 4)
    payload[0] = counter.toByte()
    labelBytes.copyInto(payload, 1)
    payload[1 + labelBytes.size] = 0
    context.copyInto(payload, 2 + labelBytes.size)
    writeU32BE(payload, payload.size - 4, outBits)
    return aesCmac(macKey, payload)
}

/** 16-byte content-key encryption key (Go `deriveEncKey`). */
internal fun deriveWidevineEncKey(sessionKey: ByteArray, request: ByteArray): ByteArray =
    deriveWidevineContextKey(sessionKey, "ENCRYPTION", request, 128)

/** 32-byte license authentication key (Go `deriveAuthKey`, counters 1 and 2). */
internal fun deriveWidevineAuthKey(sessionKey: ByteArray, request: ByteArray): ByteArray {
    val k1 = deriveWidevineContextKey(sessionKey, "AUTHENTICATION", request, 512, counter = 1)
    val k2 = deriveWidevineContextKey(sessionKey, "AUTHENTICATION", request, 512, counter = 2)
    return k1 + k2
}

data class WidevineContentKey(
    val kid: ByteArray,
    val key: ByteArray,
    val type: Int = 2,
    val iv: ByteArray = ByteArray(0),
) {
    val kidHex: String get() = AmEncoding.toHex(kid)
    val keyHex: String get() = AmEncoding.toHex(key)
}

/**
 * Strict/non-strict standard Base64 decoder matching Go `encoding/base64`
 * (`StdEncoding` / `StdEncoding.Strict()`): `\r` and `\n` are ignored, padding
 * is required, and strict mode rejects non-zero trailing bits.
 */
internal fun widevineBase64Decode(text: String, strict: Boolean = false): ByteArray {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val clean = StringBuilder(text.length)
    for (ch in text) {
        if (ch == '\r' || ch == '\n') continue
        clean.append(ch)
    }
    val s = clean.toString()
    if (s.isEmpty()) return ByteArray(0)
    if (s.length % 4 != 0) throw IllegalArgumentException("widevine: illegal base64 data length")
    val out = ArrayList<Byte>(s.length / 4 * 3)
    fun valAt(c: Char): Int = alphabet.indexOf(c)
    var i = 0
    while (i < s.length) {
        val last = i + 4 == s.length
        val a = s[i]; val b = s[i + 1]; val c = s[i + 2]; val d = s[i + 3]
        val va = valAt(a); val vb = valAt(b)
        if (va < 0 || vb < 0) throw IllegalArgumentException("widevine: illegal base64 data")
        if (c == '=') {
            if (!last || d != '=') throw IllegalArgumentException("widevine: illegal base64 padding")
            if (strict && (vb and 0x0F) != 0) throw IllegalArgumentException("widevine: illegal base64 trailing bits")
            out.add((((va shl 2) or (vb ushr 4)) and 0xFF).toByte())
        } else if (d == '=') {
            if (!last) throw IllegalArgumentException("widevine: illegal base64 padding")
            val vc = valAt(c)
            if (vc < 0) throw IllegalArgumentException("widevine: illegal base64 data")
            if (strict && (vc and 0x03) != 0) throw IllegalArgumentException("widevine: illegal base64 trailing bits")
            out.add((((va shl 2) or (vb ushr 4)) and 0xFF).toByte())
            out.add(((((vb and 0x0F) shl 4) or (vc ushr 2)) and 0xFF).toByte())
        } else {
            val vc = valAt(c); val vd = valAt(d)
            if (vc < 0 || vd < 0) throw IllegalArgumentException("widevine: illegal base64 data")
            out.add((((va shl 2) or (vb ushr 4)) and 0xFF).toByte())
            out.add(((((vb and 0x0F) shl 4) or (vc ushr 2)) and 0xFF).toByte())
            out.add(((((vc and 0x03) shl 6) or vd) and 0xFF).toByte())
        }
        i += 4
    }
    return out.toByteArray()
}
