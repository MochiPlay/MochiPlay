package dev.mochiplay.applemusic.mp4

data class SampleLocation(
    val offset: Long,
    val size: Int,
)

data class BoxRange(
    val start: Long,
    val body: Long,
    val end: Long,
)

data class SoundTrackInfo(
    val format: String,
    val alac: AlacParams? = null,
    val samples: List<SampleLocation> = emptyList(),
)

data class Mp4Layout(
    val moov: BoxRange,
    val mdats: List<BoxRange>,
    val tracks: List<SoundTrackInfo>,
)

data class AlacPacketInspection(
    val bodyEndBit: Int,
    val isEscape: Boolean,
    val hasEndTag: Boolean,
    val valid: Boolean,
)

/**
 * Inspects an ALAC packet header to identify uncompressed escape frames and
 * verify whether its element/end-tag framing is intact (`alacfix.go` / `alac_exact_repair.go`).
 */
fun inspectAlacPacket(packet: ByteArray, params: AlacParams): AlacPacketInspection {
    if (packet.size < 4 || params.channels <= 0) {
        return AlacPacketInspection(-1, isEscape = false, hasEndTag = false, valid = false)
    }
    var bitPos = 0
    fun readBits(n: Int): Int {
        var v = 0
        repeat(n) {
            val byteIdx = bitPos ushr 3
            if (byteIdx >= packet.size) return -1
            val shift = 7 - (bitPos and 7)
            v = (v shl 1) or ((packet[byteIdx].toInt() ushr shift) and 1)
            bitPos++
        }
        return v
    }

    var channelsSeen = 0
    var isEscape = false
    while (channelsSeen < params.channels) {
        val tag = readBits(3)
        if (tag < 0) return AlacPacketInspection(-1, isEscape, hasEndTag = false, valid = false)
        when (tag) {
            0 -> { // ID_SCE
                val inst = readBits(4)
                val unused = readBits(12)
                if (inst < 0 || unused != 0) return AlacPacketInspection(-1, isEscape, hasEndTag = false, valid = false)
                val hasSize = readBits(1)
                val shift = readBits(2)
                val escape = readBits(1)
                if (escape < 0) return AlacPacketInspection(-1, isEscape, hasEndTag = false, valid = false)
                if (escape == 1) {
                    isEscape = true
                    val samples = if (hasSize == 1) readBits(32) else params.maxSamplesPerFrame
                    if (samples <= 0) return AlacPacketInspection(-1, true, hasEndTag = false, valid = false)
                    val bits = samples * (params.sampleSize - shift * 8)
                    bitPos += bits
                } else {
                    return AlacPacketInspection(bitPos, false, hasEndTag = false, valid = true)
                }
                channelsSeen += 1
            }
            1 -> { // ID_CPE
                val inst = readBits(4)
                val unused = readBits(12)
                if (inst < 0 || unused != 0) return AlacPacketInspection(-1, isEscape, hasEndTag = false, valid = false)
                val hasSize = readBits(1)
                val shift = readBits(2)
                val escape = readBits(1)
                if (escape < 0) return AlacPacketInspection(-1, isEscape, hasEndTag = false, valid = false)
                if (escape == 1) {
                    isEscape = true
                    val samples = if (hasSize == 1) readBits(32) else params.maxSamplesPerFrame
                    if (samples <= 0) return AlacPacketInspection(-1, true, hasEndTag = false, valid = false)
                    val bits = samples * 2 * (params.sampleSize - shift * 8)
                    bitPos += bits
                } else {
                    return AlacPacketInspection(bitPos, false, hasEndTag = false, valid = true)
                }
                channelsSeen += 2
            }
            7 -> return AlacPacketInspection(bitPos - 3, isEscape, hasEndTag = true, valid = true)
            else -> return AlacPacketInspection(-1, isEscape, hasEndTag = false, valid = false)
        }
    }
    val hasEnd = if (bitPos + 3 <= packet.size * 8) {
        readBits(3) == 7
    } else {
        false
    }
    val bodyEnd = if (hasEnd) bitPos - 3 else bitPos
    return AlacPacketInspection(bodyEnd, isEscape, hasEndTag = hasEnd, valid = hasEnd)
}

/**
 * Checks whether an uncompressed escape ALAC packet has a corrupted tail where
 * `TYPE_END` (0b111) was overwritten by trailing metadata bytes.
 */
fun repairAlacEscapeTail(packet: ByteArray, params: AlacParams): ByteArray? {
    val info = inspectAlacPacket(packet, params)
    if (!info.isEscape || info.hasEndTag || info.bodyEndBit < 0) return null
    val endByte = info.bodyEndBit ushr 3
    if (endByte >= packet.size) return null
    val out = packet.copyOf()
    var bitPos = info.bodyEndBit
    // Write 3-bit TYPE_END (0b111) followed by zero padding to byte boundary.
    val endBits = intArrayOf(1, 1, 1)
    for (b in endBits) {
        val idx = bitPos ushr 3
        if (idx >= out.size) return null
        val shift = 7 - (bitPos and 7)
        val mask = 1 shl shift
        out[idx] = if (b == 1) (out[idx].toInt() or mask).toByte() else (out[idx].toInt() and mask.inv()).toByte()
        bitPos++
    }
    while ((bitPos and 7) != 0) {
        val idx = bitPos ushr 3
        if (idx >= out.size) break
        val shift = 7 - (bitPos and 7)
        out[idx] = (out[idx].toInt() and (1 shl shift).inv()).toByte()
        bitPos++
    }
    return out
}
