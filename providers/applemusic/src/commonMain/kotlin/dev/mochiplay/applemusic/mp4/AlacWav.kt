package dev.mochiplay.applemusic.mp4

/** Summary of a lossless RIFF/WAVE stream decoded from ALAC fragments. */
data class AlacWavInfo(
    val sampleRate: Int,
    val bitDepth: Int,
    val channels: Int,
    val sampleCount: Long,
    val dataBytes: Long,
    val headerSize: Int,
)

private val pcmSubFormatGuid = byteArrayOf(
    0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00,
    0x80.toByte(), 0x00, 0x00, 0xAA.toByte(), 0x00, 0x38, 0x9B.toByte(), 0x71,
)

private fun defaultChannelMask(channels: Int): Int = when (channels) {
    1 -> 0x04 // FC
    2 -> 0x03 // FL | FR
    3 -> 0x07 // FL | FR | FC
    4 -> 0x33 // FL | FR | BL | BR
    5 -> 0x37 // FL | FR | FC | BL | BR
    6 -> 0x3F // 5.1
    7 -> 0x13F
    8 -> 0x63F // 7.1
    else -> 0
}

private fun ByteArray.putLe16(offset: Int, value: Int) {
    this[offset] = (value and 0xFF).toByte()
    this[offset + 1] = ((value ushr 8) and 0xFF).toByte()
}

private fun ByteArray.putLe32(offset: Int, value: Int) {
    this[offset] = (value and 0xFF).toByte()
    this[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    this[offset + 2] = ((value ushr 16) and 0xFF).toByte()
    this[offset + 3] = ((value ushr 24) and 0xFF).toByte()
}

private fun buildWavHeader(
    sampleRate: Int,
    channels: Int,
    containerBits: Int,
    validBits: Int,
    dataBytes: Long,
    extensible: Boolean,
): ByteArray {
    val blockAlign = channels * (containerBits / 8)
    val byteRate = sampleRate * blockAlign
    val fmtSize = if (extensible) 40 else 16
    val headerSize = if (extensible) 68 else 44
    val riffSize = ((headerSize - 8) + dataBytes).coerceIn(0L, 0xFFFF_FFFFL).toInt()
    val dataSize = dataBytes.coerceIn(0L, 0xFFFF_FFFFL).toInt()
    return ByteArray(headerSize).also { out ->
        // RIFF chunk descriptor
        out[0] = 'R'.code.toByte(); out[1] = 'I'.code.toByte(); out[2] = 'F'.code.toByte(); out[3] = 'F'.code.toByte()
        out.putLe32(4, riffSize)
        out[8] = 'W'.code.toByte(); out[9] = 'A'.code.toByte(); out[10] = 'V'.code.toByte(); out[11] = 'E'.code.toByte()
        // fmt sub-chunk
        out[12] = 'f'.code.toByte(); out[13] = 'm'.code.toByte(); out[14] = 't'.code.toByte(); out[15] = ' '.code.toByte()
        out.putLe32(16, fmtSize)
        out.putLe16(20, if (extensible) 0xFFFE else 0x0001)
        out.putLe16(22, channels)
        out.putLe32(24, sampleRate)
        out.putLe32(28, byteRate)
        out.putLe16(32, blockAlign)
        out.putLe16(34, containerBits)
        var pos = 36
        if (extensible) {
            out.putLe16(pos, 22); pos += 2 // cbSize
            out.putLe16(pos, validBits); pos += 2 // wValidBitsPerSample
            out.putLe32(pos, defaultChannelMask(channels)); pos += 4 // dwChannelMask
            pcmSubFormatGuid.copyInto(out, pos); pos += 16
        }
        // data sub-chunk
        out[pos] = 'd'.code.toByte(); out[pos + 1] = 'a'.code.toByte(); out[pos + 2] = 't'.code.toByte(); out[pos + 3] = 'a'.code.toByte()
        out.putLe32(pos + 4, dataSize)
    }
}

/**
 * Incremental ALAC-to-PCM decoder bound to a single clear fMP4 init segment.
 * Used both for streaming WAV loopback playback on Android devices lacking native `audio/alac`
 * and for bounded-memory offline WAV writes.
 */
class AlacFragmentWavDecoder(init: ByteArray) {
    private val movie = movie(init)
    private val track = requireNotNull(movie.tracks("soun").firstOrNull()) { "mp4: no audio track" }
    private val entry = requireNotNull(track.table()?.child("stsd")?.children()?.firstOrNull()) {
        "mp4: no audio sample entry"
    }
    private val params = run {
        require(entry.type == "alac") { "mp4: expected ALAC audio entry, got ${entry.type}" }
        val cookie = entry.child("alac") ?: entry.path("wave", "alac")
        parseAlacMagicCookie(requireNotNull(cookie) { "mp4: missing ALAC configuration" }.raw())
    }

    val sampleRate: Int = params.sampleRate
    val bitDepth: Int = params.sampleSize
    val channels: Int = params.channels
    val containerBits: Int = when (params.sampleSize) {
        8 -> 8
        16 -> 16
        20, 24 -> 24
        32 -> 32
        else -> throw IllegalArgumentException("Unsupported ALAC bit depth for WAV output: ${params.sampleSize}")
    }
    val bytesPerSample: Int = containerBits / 8
    val extensible: Boolean = params.channels > 2 || params.sampleSize == 20
    private val sampleShift: Int = if (params.sampleSize == 20) 4 else 0
    private val decoder = AlacDecoder(params)
    var totalSamples: Long = 0L
        private set
    var totalBytes: Long = 0L
        private set

    fun header(dataBytes: Long = 0L): ByteArray =
        buildWavHeader(sampleRate, channels, containerBits, bitDepth, dataBytes, extensible)

    fun streamingHeader(): ByteArray =
        buildWavHeader(sampleRate, channels, containerBits, bitDepth, 0xFFFF_FFFFL - header(0L).size, extensible)

    fun decodeFragment(fragment: ByteArray, write: (ByteArray, Int) -> Unit) {
        val batch = readTrackSamples(fragment, track)
        var buffer = ByteArray(params.maxSamplesPerFrame * channels * bytesPerSample)
        for (sample in batch) {
            val packet = fragment.copyOfRange(sample.offset, sample.offset + sample.size)
            val pcm = decoder.decodePacket(packet)
            val frames = pcm.sampleCount
            val needed = frames * channels * bytesPerSample
            if (buffer.size < needed) buffer = ByteArray(needed)
            var out = 0
            val planes = pcm.channels
            when (containerBits) {
                8 -> for (i in 0 until frames) {
                    for (c in 0 until channels) {
                        buffer[out++] = ((planes[c][i] + 128) and 0xFF).toByte()
                    }
                }
                16 -> for (i in 0 until frames) {
                    for (c in 0 until channels) {
                        val s = planes[c][i]
                        buffer[out++] = (s and 0xFF).toByte()
                        buffer[out++] = ((s ushr 8) and 0xFF).toByte()
                    }
                }
                24 -> for (i in 0 until frames) {
                    for (c in 0 until channels) {
                        val s = planes[c][i] shl sampleShift
                        buffer[out++] = (s and 0xFF).toByte()
                        buffer[out++] = ((s ushr 8) and 0xFF).toByte()
                        buffer[out++] = ((s ushr 16) and 0xFF).toByte()
                    }
                }
                32 -> for (i in 0 until frames) {
                    for (c in 0 until channels) {
                        val s = planes[c][i]
                        buffer[out++] = (s and 0xFF).toByte()
                        buffer[out++] = ((s ushr 8) and 0xFF).toByte()
                        buffer[out++] = ((s ushr 16) and 0xFF).toByte()
                        buffer[out++] = ((s ushr 24) and 0xFF).toByte()
                    }
                }
            }
            write(buffer, needed)
            totalSamples += frames
            totalBytes += needed
        }
    }
}

/**
 * Decodes clear ALAC fMP4 fragments straight into a bit-exact RIFF/WAVE PCM stream.
 * Used on Android devices whose MediaCodec lacks an `audio/alac` decoder, since Media3/ExoPlayer
 * includes built-in `WavExtractor` support for 8/16/24/32-bit PCM on all API levels.
 */
fun writeAlacFragmentsAsWav(
    init: ByteArray,
    fragments: List<ByteArray>,
    write: (ByteArray, Int) -> Unit,
    patchHeader: (header: ByteArray) -> Unit,
): AlacWavInfo {
    val dec = AlacFragmentWavDecoder(init)
    val placeholder = dec.header(0L)
    write(placeholder, placeholder.size)
    for (fragment in fragments) {
        dec.decodeFragment(fragment, write)
    }
    require(dec.totalSamples > 0L && dec.totalBytes > 0L) { "alac-wav: decoded zero audio frames" }
    require(dec.totalBytes <= 0xFFFF_FFFFL - placeholder.size) { "alac-wav: output exceeds 4 GiB RIFF limit" }
    val finalHeader = dec.header(dec.totalBytes)
    patchHeader(finalHeader)
    return AlacWavInfo(
        sampleRate = dec.sampleRate,
        bitDepth = dec.bitDepth,
        channels = dec.channels,
        sampleCount = dec.totalSamples,
        dataBytes = dec.totalBytes,
        headerSize = placeholder.size,
    )
}
