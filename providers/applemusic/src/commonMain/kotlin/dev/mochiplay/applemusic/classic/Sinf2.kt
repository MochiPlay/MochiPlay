package dev.mochiplay.applemusic.classic

import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amAsciiBytes
import dev.mochiplay.applemusic.internal.platform.amHex
import dev.mochiplay.applemusic.internal.platform.amHexUpper
import dev.mochiplay.applemusic.internal.platform.amLatin1String
import dev.mochiplay.applemusic.internal.platform.amSynchronized

import dev.mochiplay.applemusic.internal.platform.AmBigInt
import dev.mochiplay.applemusic.internal.platform.amBigIntFromHex
import dev.mochiplay.applemusic.internal.platform.amBigIntFromString
import dev.mochiplay.applemusic.internal.platform.amBigIntModPow
import dev.mochiplay.applemusic.internal.platform.amBigIntOf
import dev.mochiplay.applemusic.internal.platform.amBigIntPositive
import dev.mochiplay.applemusic.internal.platform.amBigIntToFixed
import dev.mochiplay.applemusic.internal.platform.amBigIntToUnsignedBytes
import dev.mochiplay.applemusic.internal.platform.amBigIntLow64

internal val trackTypeText: UInt = 0x23u
internal val trackTypeAudio: UInt = 0x24u
internal val trackTypeVideo: UInt = 0x25u

internal val ivTag: ByteArray = byteArrayOf(0x04, 0x10)
internal val sinfBlockTag: ByteArray = byteArrayOf(0x04, 0x82.toByte(), 0x01, 0x5C)
internal val pkcs7DataOid: ByteArray = byteArrayOf(
    0x2a, 0x86.toByte(), 0x48, 0x86.toByte(), 0xf7.toByte(), 0x0d, 0x01, 0x07, 0x01
)

internal val ttToTrack: Map<UInt, String> = mapOf(
    trackTypeVideo to "video",
    trackTypeAudio to "audio",
    trackTypeText to "subtitle",
)

internal fun indexOfBytes(data: ByteArray, pattern: ByteArray, from: Int = 0, end: Int = data.size): Int {
    if (pattern.isEmpty()) return from.coerceAtMost(end)
    val last = end - pattern.size
    var i = from
    outer@ while (i <= last) {
        var j = 0
        while (j < pattern.size) {
            if (data[i + j] != pattern[j]) break
            j++
        }
        if (j == pattern.size) return i
        i++
    }
    return -1
}

internal fun lastIndexOfBytes(data: ByteArray, pattern: ByteArray, from: Int = 0, end: Int = data.size): Int {
    if (pattern.isEmpty()) return end
    val last = end - pattern.size
    var i = last
    while (i >= from) {
        var j = 0
        while (j < pattern.size) {
            if (data[i + j] != pattern[j]) break
            j++
        }
        if (j == pattern.size) return i
        i--
    }
    return -1
}

internal data class DerTLV(val tag: Int, val valStart: Int, val valEnd: Int, val next: Int, val ok: Boolean)

internal fun readDERTLV(data: ByteArray, pos: Int, end: Int): DerTLV {
    if (pos + 2 > end) return DerTLV(0, 0, 0, 0, false)
    val tag = data[pos].toInt() and 0xFF
    val lb = data[pos + 1].toInt() and 0xFF
    var off = pos + 2
    var length = 0
    if (lb < 0x80) {
        length = lb
    } else {
        val n = lb and 0x7F
        if (n == 0 || n > 4 || off + n > end) return DerTLV(0, 0, 0, 0, false)
        for (i in 0 until n) {
            length = (length shl 8) or (data[off + i].toInt() and 0xFF)
        }
        off += n
    }
    val valEnd = off + length
    if (valEnd > end || valEnd < off) return DerTLV(0, 0, 0, 0, false)
    return DerTLV(tag, off, valEnd, valEnd, true)
}

internal data class DerChild(val tag: Int, val valStart: Int, val valEnd: Int)

internal fun iterDERChildren(data: ByteArray, start: Int, end: Int): List<DerChild> {
    val items = ArrayList<DerChild>()
    var pos = start
    while (pos < end) {
        val t = readDERTLV(data, pos, end)
        if (!t.ok) return emptyList()
        items.add(DerChild(t.tag, t.valStart, t.valEnd))
        pos = t.next
    }
    return items
}

data class Sinf2DerMetadata(val isPKCS7: Boolean, val fourcc: ByteArray?, val userID: AmBigInt?, val iv16: ByteArray?)

/** parseSinf2DERMetadata extracts (isPKCS7, fourcc, userID, iv16) from a PKCS#7 SignedData sinf2 payload. */
fun parseSinf2DerMetadata(data: ByteArray): Sinf2DerMetadata {
    var derStart = 0
    if (data.size >= 26 && amLatin1String(data, 4, 4) == "UUID" && (data[24].toInt() and 0xFF) == 0x30) {
        derStart = 24
    } else if (data.isEmpty() || (data[0].toInt() and 0xFF) != 0x30) {
        return Sinf2DerMetadata(false, null, null, null)
    }
    val outer = readDERTLV(data, derStart, data.size)
    if (!outer.ok || outer.tag != 0x30) return Sinf2DerMetadata(false, null, null, null)
    val ciChildren = iterDERChildren(data, outer.valStart, outer.valEnd)
    if (ciChildren.size < 2 || ciChildren[1].tag != 0xA0) return Sinf2DerMetadata(false, null, null, null)
    val sd = readDERTLV(data, ciChildren[1].valStart, ciChildren[1].valEnd)
    if (!sd.ok || sd.tag != 0x30) return Sinf2DerMetadata(false, null, null, null)
    var innerSetStart = 0
    var innerSetEnd = 0
    var haveInner = false
    for (ec in iterDERChildren(data, sd.valStart, sd.valEnd)) {
        if (ec.tag != 0x30) continue
        val ecChildren = iterDERChildren(data, ec.valStart, ec.valEnd)
        if (ecChildren.size >= 2 && ecChildren[0].tag == 0x06 && ecChildren[1].tag == 0xA0 &&
            data.copyOfRange(ecChildren[0].valStart, ecChildren[0].valEnd).contentEquals(pkcs7DataOid)
        ) {
            val oct = readDERTLV(data, ecChildren[1].valStart, ecChildren[1].valEnd)
            if (!oct.ok || oct.tag != 0x04) continue
            val set = readDERTLV(data, oct.valStart, oct.valEnd)
            if (set.ok && set.tag == 0x31) {
                innerSetStart = set.valStart
                innerSetEnd = set.valEnd
                haveInner = true
                break
            }
        }
    }
    if (!haveInner) return Sinf2DerMetadata(false, null, null, null)
    for (recBox in iterDERChildren(data, innerSetStart, innerSetEnd)) {
        if (recBox.tag != 0x30) continue
        val rec = iterDERChildren(data, recBox.valStart, recBox.valEnd)
        if (rec.size < 3 || rec[0].tag != 0x02 || rec[1].tag != 0x02 || rec[2].tag != 0x04) continue
        val recType = amBigIntPositive(data.copyOfRange(rec[0].valStart, rec[0].valEnd))
        val recVer = amBigIntPositive(data.copyOfRange(rec[1].valStart, rec[1].valEnd))
        if (recType != AmBigInt.ONE || recVer != AmBigInt.ONE) continue
        val meta = readDERTLV(data, rec[2].valStart, rec[2].valEnd)
        if (!meta.ok || meta.tag != 0x30) return Sinf2DerMetadata(true, null, null, null)
        val fields = iterDERChildren(data, meta.valStart, meta.valEnd)
        if (fields.size < 2 || fields[0].tag != 0x02 || fields[1].tag != 0x02) {
            return Sinf2DerMetadata(true, null, null, null)
        }
        val fourcc = data.copyOfRange(fields[0].valStart, fields[0].valEnd)
        val userID = amBigIntPositive(data.copyOfRange(fields[1].valStart, fields[1].valEnd))
        var iv16: ByteArray? = null
        for (i in fields.indices.reversed()) {
            if (fields[i].tag == 0x04 && fields[i].valEnd - fields[i].valStart == 16) {
                iv16 = data.copyOfRange(fields[i].valStart, fields[i].valEnd)
                break
            }
        }
        return Sinf2DerMetadata(true, fourcc, userID, iv16)
    }
    return Sinf2DerMetadata(true, null, null, null)
}

/** IVFromSinf2 extracts the 16-byte plaintext IV from a Classic sinf2 payload. */
fun ivFromSinf2(sinf2: ByteArray): ByteArray {
    val data = sinf2.copyOf()
    val meta = parseSinf2DerMetadata(data)
    if (meta.isPKCS7) {
        return meta.iv16 ?: throw ClassicException("classic: sinf2 PKCS#7 metadata does not contain a 16-byte IV")
    }
    val block = findSinfBlock(data)
    val pos = block.pos
    val last: Int
    if (pos >= 0) {
        last = lastIndexOfBytes(data, ivTag, 0, pos)
    } else {
        last = lastIndexOfBytes(data, ivTag)
    }
    if (last < 0) throw ClassicException("classic: sinf2 does not contain a 16-byte IV marker (04 10)")
    if (last + 2 + 16 > data.size) {
        throw ClassicException("classic: sinf2 IV block is shorter than 16 bytes (${data.size - (last + 2)})")
    }
    return data.copyOfRange(last + 2, last + 18)
}

data class SinfBlockInfo(val pos: Int, val trackType: UInt, val hasTrackType: Boolean)

internal fun findSinfBlock(data: ByteArray): SinfBlockInfo {
    var firstValid = -1
    var start = 0
    while (true) {
        val rel = indexOfBytes(data, sinfBlockTag, start)
        if (rel < 0) break
        val p = rel
        if (p + 352 > data.size) break
        if (firstValid < 0) firstValid = p
        if (!(data[p + 8] == 0.toByte() && data[p + 9] == 0.toByte() && data[p + 10] == 0.toByte() && data[p + 11] == 0.toByte())) {
            start = p + 1
            continue
        }
        val tt = data.be32(p + 4)
        if (ttToTrack.containsKey(tt)) return SinfBlockInfo(p, tt, true)
        start = p + 1
    }
    return SinfBlockInfo(firstValid, 0u, false)
}

/** Sinf2KeyID returns the 4-byte FairPlay key id carried by the sinf2 block preamble, if present. */
fun sinf2KeyID(sinf2: ByteArray): ByteArray? {
    val block = findSinfBlock(sinf2)
    if (block.pos < 0 || block.pos + 352 > sinf2.size) return null
    return sinf2.copyOfRange(block.pos + 12, block.pos + 16)
}

/** Sinf2TrackType returns the Classic sinf2 track type (0x25=video, 0x24=audio, 0x23=text/subtitle). */
fun sinf2TrackType(sinf2: ByteArray): Pair<UInt, Boolean> {
    val block = findSinfBlock(sinf2)
    return block.trackType to block.hasTrackType
}

/** ParseVideoSinf2 extracts (sinfIV, sinfBody) inputs for the Classic video sinf2 VM. */
fun parseVideoSinf2(sinf2: ByteArray): Pair<ByteArray, ByteArray> {
    val data = sinf2.copyOf()
    val block = findSinfBlock(data)
    val pos = block.pos
    if (pos >= 0 && pos + 352 <= data.size) {
        return data.copyOfRange(pos + 16, pos + 32) to data.copyOfRange(pos + 32, pos + 352)
    }
    if (data.size < 0x3B9) throw ClassicException("classic: video sinf2 payload is too short (${data.size})")
    return data.copyOfRange(0x399, 0x3A9) to data.copyOfRange(0x3A9, data.size)
}

/** ParseAudioSinf2 extracts (iv, sinfIV, sinfBody) inputs for the Classic audio/subtitle sinf2 VM. */
fun parseAudioSinf2(sinf2: ByteArray): Triple<ByteArray, ByteArray, ByteArray> {
    val data = sinf2.copyOf()
    val iv = ivFromSinf2(data)
    val block = findSinfBlock(data)
    val pos = block.pos
    if (pos < 0 || pos + 352 > data.size) {
        throw ClassicException("classic: audio sinf2 does not contain a complete 04 82 01 5c block")
    }
    return Triple(iv, data.copyOfRange(pos + 16, pos + 32), data.copyOfRange(pos + 32, pos + 352))
}
