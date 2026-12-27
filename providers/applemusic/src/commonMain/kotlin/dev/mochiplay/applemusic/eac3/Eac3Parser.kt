package dev.mochiplay.applemusic.eac3

import kotlinx.serialization.Serializable

/** Parsed EC-3 (E-AC-3 / Dolby Digital Plus / JOC Atmos) syncframe header info (`eac3/`). */
@Serializable
data class Eac3FrameInfo(
    val offset: Int,
    val frameSizeBytes: Int,
    val streamType: Int,
    val substreamId: Int,
    val sampleRateHz: Int,
    val numBlocks: Int,
    val acmod: Int,
    val lfeOn: Boolean,
    val channels: Int,
    val bitrateBps: Int,
    val hasJocHint: Boolean = false,
)

object Eac3Parser {
    private val fscodRates = intArrayOf(48000, 44100, 32000)
    private val fscod2Rates = intArrayOf(24000, 22050, 16000)
    private val numblkscodTable = intArrayOf(1, 2, 3, 6)
    private val acmodChannels = intArrayOf(2, 1, 2, 3, 3, 4, 4, 5)

    fun parseFrameHeader(data: ByteArray, offset: Int = 0): Eac3FrameInfo? {
        if (offset < 0 || offset + 6 > data.size) return null
        if ((data[offset].toInt() and 0xFF) != 0x0B || (data[offset + 1].toInt() and 0xFF) != 0x77) return null

        val b2 = data[offset + 2].toInt() and 0xFF
        val b3 = data[offset + 3].toInt() and 0xFF
        val b4 = data[offset + 4].toInt() and 0xFF

        val strmtyp = (b2 ushr 6) and 0x03
        val substreamid = (b2 ushr 3) and 0x07
        val frmsiz = ((b2 and 0x07) shl 8) or b3
        val frameSizeBytes = (frmsiz + 1) * 2

        val fscod = (b4 ushr 6) and 0x03
        val sampleRateHz: Int
        val numBlocks: Int
        if (fscod == 3) {
            val fscod2 = (b4 ushr 4) and 0x03
            if (fscod2 == 3) return null
            sampleRateHz = fscod2Rates[fscod2]
            numBlocks = 6
        } else {
            val numblkscod = (b4 ushr 4) and 0x03
            sampleRateHz = fscodRates[fscod]
            numBlocks = numblkscodTable[numblkscod]
        }

        val acmod = (b4 ushr 1) and 0x07
        val lfeOn = (b4 and 0x01) != 0
        val channels = acmodChannels[acmod] + if (lfeOn) 1 else 0
        val samplesPerFrame = numBlocks * 256
        val bitrateBps = ((frameSizeBytes * 8L * sampleRateHz) / samplesPerFrame).toInt()
        val hasJoc = strmtyp == 0 && acmod == 7 && lfeOn

        return Eac3FrameInfo(
            offset = offset,
            frameSizeBytes = frameSizeBytes,
            streamType = strmtyp,
            substreamId = substreamid,
            sampleRateHz = sampleRateHz,
            numBlocks = numBlocks,
            acmod = acmod,
            lfeOn = lfeOn,
            channels = channels,
            bitrateBps = bitrateBps,
            hasJocHint = hasJoc,
        )
    }

    fun scanFrames(data: ByteArray, maxFrames: Int = 64): List<Eac3FrameInfo> {
        val frames = mutableListOf<Eac3FrameInfo>()
        var pos = 0
        while (pos + 6 <= data.size && frames.size < maxFrames) {
            val info = parseFrameHeader(data, pos)
            if (info != null && pos + info.frameSizeBytes <= data.size) {
                frames.add(info)
                pos += info.frameSizeBytes
            } else {
                pos++
            }
        }
        return frames
    }
}
