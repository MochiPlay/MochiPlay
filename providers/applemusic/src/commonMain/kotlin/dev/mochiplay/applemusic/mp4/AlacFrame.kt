package dev.mochiplay.applemusic.mp4

/** The decoding fields of an ALACSpecificConfig. A zero Rice limit permits verbatim audio only. */
data class AlacParams(
    val sampleSize: Int,
    val channels: Int,
    val sampleRate: Int,
    val maxSamplesPerFrame: Int = 4096,
    val riceHistoryMult: Int = 40,
    val riceInitialHistory: Int = 10,
    val riceLimit: Int = 14,
) {
    init {
        require(sampleSize in 8..32) { "Invalid ALAC bit depth: $sampleSize" }
        require(channels in 1..8) { "Invalid ALAC channel count: $channels" }
        require(sampleRate > 0) { "Invalid ALAC sample rate: $sampleRate" }
        require(maxSamplesPerFrame in 1..65536) { "Invalid ALAC frame length: $maxSamplesPerFrame" }
        require(riceHistoryMult in 0..255 && riceInitialHistory in 0..255 && riceLimit in 0..32) {
            "Invalid ALAC Rice parameters"
        }
    }
}

/** Accepts a bare 24-byte configuration or the QuickTime frma/alac wrappers. */
fun parseAlacMagicCookie(cookie: ByteArray): AlacParams {
    var offset = 0
    fun byte(i: Int) = cookie[offset + i].toInt() and 255
    fun word(i: Int) = (byte(i) shl 24) or (byte(i + 1) shl 16) or (byte(i + 2) shl 8) or byte(i + 3)
    while (cookie.size - offset >= 12) {
        when (word(4)) {
            0x66726d61, 0x616c6163 -> offset += 12 // frma, alac
            else -> break
        }
    }
    require(cookie.size - offset >= 24) { "Truncated ALAC magic cookie" }
    require(byte(4) == 0) { "Unsupported ALAC compatible version: ${byte(4)}" }
    return AlacParams(
        sampleSize = byte(5), channels = byte(9), sampleRate = word(20), maxSamplesPerFrame = word(0),
        riceHistoryMult = byte(6), riceInitialHistory = byte(7), riceLimit = byte(8),
    )
}

internal class AlacPredictor(
    val delta: Boolean,
    val quant: Int,
    val riceMult: Int,
    val coefficients: ShortArray,
)

internal class AlacElement(
    val channels: Int,
    val samples: Int,
    val extraBits: Int = 0,
    val residualBits: Int = 0,
    val mixShift: Int = 0,
    val mixWeight: Int = 0,
    val predictors: Array<AlacPredictor>? = null,
)

/** MSB-first, with at most seven unread bits after each read. */
internal class AlacFrameReader(private val packet: ByteArray) {
    private var offset = 0
    private var buffered = 0
    private var bits = 0L

    fun read(width: Int): Int {
        while (buffered < width) {
            require(offset < packet.size) { "Truncated ALAC packet" }
            bits = (bits shl 8) or (packet[offset++].toLong() and 255L)
            buffered += 8
        }
        buffered -= width
        return ((bits ushr buffered) and ((1L shl width) - 1)).toInt()
    }

    private fun nextTag(): Int {
        while (true) {
            val count = when (val tag = read(3)) {
                4 -> { // Data stream element
                    read(4)
                    val align = read(1)
                    val length = read(8)
                    val size = if (length == 255) length + read(8) else length
                    if (align != 0) buffered = 0
                    size
                }
                6 -> { // Fill element
                    val length = read(4)
                    if (length == 15) 14 + read(8) else length
                }
                else -> return tag
            }
            repeat(count) { read(8) }
        }
    }

    fun readElement(params: AlacParams): AlacElement {
        val channels = when (val tag = nextTag()) {
            0, 3 -> 1 // Single channel or LFE
            1 -> 2 // Channel pair
            7 -> throw IllegalArgumentException("ALAC packet ended before all channels")
            else -> throw IllegalArgumentException("Unsupported ALAC element: $tag")
        }
        val flags = read(20) // Instance, reserved bits, partial frame, shifted bytes, verbatim flag
        val extra = ((flags ushr 1) and 3) * 8
        require(flags and 0xfff0 == 0 && extra != 24) { "Invalid ALAC element flags" }
        val samples = if (flags and 8 != 0) read(32) else params.maxSamplesPerFrame
        require(samples in 1..params.maxSamplesPerFrame) { "Invalid ALAC sample count: $samples" }
        if (flags and 1 != 0) return AlacElement(channels, samples)

        val width = params.sampleSize - extra + channels - 1
        require(params.riceLimit > 0 && width in 1..32) { "Invalid compressed ALAC configuration" }
        val shift = read(8)
        val weight = read(8).toByte().toInt()
        require(channels == 1 || weight == 0 || shift < 32) { "Invalid ALAC stereo shift" }
        val predictors = Array(channels) {
            val delta = read(4) != 0
            val quant = read(4)
            val multiplier = read(3) * params.riceHistoryMult / 4
            val order = read(5)
            require(order == 0 || order == 31 || (quant > 0 && order < params.maxSamplesPerFrame)) {
                "Invalid ALAC predictor"
            }
            AlacPredictor(delta, quant, multiplier, ShortArray(order) { read(16).toShort() })
        }
        return AlacElement(channels, samples, extra, width, shift, weight, predictors)
    }

    fun finish() {
        require(nextTag() == 7) { "Expected ALAC END element" }
        require(offset == packet.size && read(buffered) == 0) { "Invalid ALAC padding" }
    }
}
