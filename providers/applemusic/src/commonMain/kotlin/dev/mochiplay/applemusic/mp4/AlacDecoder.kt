package dev.mochiplay.applemusic.mp4

import kotlin.math.abs
import kotlin.math.sign

/** Planar, sign-extended PCM in coded channel order, without left alignment or rescaling. */
class AlacPcm(val channels: Array<IntArray>) {
    val sampleCount: Int = channels.firstOrNull()?.size ?: 0

    init {
        require(channels.size in 1..8 && sampleCount > 0 && channels.all { it.size == sampleCount }) {
            "Expected non-empty, equally sized PCM channels"
        }
    }
}

fun decodeAlacPacket(packet: ByteArray, params: AlacParams): AlacPcm = AlacDecoder(params).decodePacket(packet)

/** Reuse one decoder per sequential stream. Returned PCM belongs to the caller. */
class AlacDecoder(val params: AlacParams) {
    private val lowBits = Array(minOf(params.channels, 2)) { IntArray(params.maxSamplesPerFrame) }
    private var ambiguousHistory = false

    /** Decode one complete access unit, including its END element and byte alignment. */
    fun decodePacket(packet: ByteArray): AlacPcm {
        ambiguousHistory = false
        return try {
            decode(AlacFrameReader(packet), clampAfterRun = false)
        } catch (failure: IllegalArgumentException) {
            // Apple and FFmpeg differ only at 0xffff immediately following a zero run.
            // Accept the alternative interpretation only if the entire packet closes cleanly.
            if (!ambiguousHistory) throw failure
            decode(AlacFrameReader(packet), clampAfterRun = true)
        }
    }

    private fun decode(reader: AlacFrameReader, clampAfterRun: Boolean): AlacPcm {
        var element = reader.readElement(params)
        val result = Array(params.channels) { IntArray(element.samples) }
        var channel = 0
        while (true) {
            require(channel + element.channels <= result.size) { "Too many ALAC channels" }
            require(element.samples == result[0].size) { "Mismatched ALAC channel lengths" }
            decodeElement(reader, element, result, channel, clampAfterRun)
            channel += element.channels
            if (channel == result.size) break
            element = reader.readElement(params)
        }
        reader.finish()
        return AlacPcm(result)
    }

    private fun decodeElement(
        reader: AlacFrameReader,
        element: AlacElement,
        out: Array<IntArray>,
        start: Int,
        clampAfterRun: Boolean,
    ) {
        val predictors = element.predictors
        if (predictors == null) {
            for (i in 0 until element.samples) {
                for (ch in 0 until element.channels) {
                    out[start + ch][i] = reader.read(params.sampleSize).signed(params.sampleSize)
                }
            }
            return
        }

        val extra = element.extraBits
        if (extra > 0) {
            for (i in 0 until element.samples) {
                for (ch in predictors.indices) lowBits[ch][i] = reader.read(extra)
            }
        }
        for (ch in predictors.indices) {
            val samples = out[start + ch]
            val predictor = predictors[ch]
            readResiduals(reader, samples, element.residualBits, predictor.riceMult, clampAfterRun)
            predict(samples, predictor, element.residualBits)
        }
        if (element.channels == 2 && element.mixWeight != 0) {
            val left = out[start]
            val right = out[start + 1]
            for (i in left.indices) {
                val difference = right[i]
                right[i] = left[i] - ((difference * element.mixWeight) shr element.mixShift)
                left[i] = right[i] + difference
            }
        }
        for (ch in predictors.indices) {
            val samples = out[start + ch]
            for (i in samples.indices) {
                val low = if (extra == 0) 0 else lowBits[ch][i]
                samples[i] = ((samples[i] shl extra) or low).signed(params.sampleSize)
            }
        }
    }

    private fun readResiduals(
        reader: AlacFrameReader,
        samples: IntArray,
        width: Int,
        multiplier: Int,
        clampAfterRun: Boolean,
    ) {
        var history = params.riceInitialHistory
        var modifier = 0
        var i = 0
        while (i < samples.size) {
            val k = minOf(31 - ((history ushr 9) + 3).countLeadingZeroBits(), params.riceLimit)
            val raw = reader.rice(k, width, params.riceLimit)
            val code = raw + modifier
            samples[i++] = (code ushr 1) xor -(code and 1)
            val boundary = modifier != 0 && raw == 0xffff
            if (boundary) ambiguousHistory = true
            history = if (raw ushr 16 != 0 || (boundary && clampAfterRun)) {
                0xffff
            } else {
                history + code * multiplier - ((history * multiplier) ushr 9)
            }
            modifier = 0
            if (history in 0..127 && i < samples.size) {
                val runK = history.countLeadingZeroBits() - 24 + ((history + 16) ushr 6)
                val run = reader.rice(runK, 16, params.riceLimit)
                require(run in 0..samples.size - i) { "ALAC zero run exceeds frame length" }
                samples.fill(0, i, i + run)
                i += run
                modifier = if (run == 0xffff) 0 else 1
                history = 0
            }
        }
    }
}

private fun AlacFrameReader.rice(k: Int, width: Int, limit: Int): Int {
    var ones = 0
    while (ones < 9 && read(1) != 0) ones++
    if (ones == 9) return read(width)
    if (k == 1) return ones
    // A zero suffix is one bit shorter; do not consume the next code's first bit.
    val base = ones * ((1 shl minOf(k, limit)) - 1)
    val prefix = read(k - 1)
    return if (prefix == 0) base else base + (prefix shl 1) + read(1) - 1
}

private fun Int.signed(width: Int): Int = (this shl (32 - width)) shr (32 - width)

private fun integrate(samples: IntArray, count: Int, width: Int) {
    samples[0] = samples[0].signed(width)
    for (i in 1 until count) samples[i] = (samples[i - 1] + samples[i]).signed(width)
}

private fun predict(samples: IntArray, predictor: AlacPredictor, width: Int) {
    if (predictor.delta) integrate(samples, samples.size, width)
    val coefficients = predictor.coefficients
    val order = coefficients.size
    if (order == 0) {
        for (i in samples.indices) samples[i] = samples[i].signed(width)
        return
    }
    if (order == 31) {
        integrate(samples, samples.size, width)
        return
    }
    integrate(samples, minOf(samples.size, order + 1), width)
    val shift = predictor.quant
    for (i in order + 1 until samples.size) {
        val anchor = samples[i - order - 1]
        var sum = 1 shl (shift - 1)
        for (j in coefficients.indices) sum += (samples[i - j - 1] - anchor) * coefficients[j]
        var error = samples[i]
        samples[i] = (anchor + (sum shr shift) + error).signed(width)
        // Adapt oldest tap first. For negative residuals the signed shift rounds down.
        val direction = error.sign
        for (j in coefficients.indices) {
            if (error == 0 || error.sign != direction) break
            val difference = anchor - samples[i - order + j]
            val tap = order - j - 1
            coefficients[tap] = (coefficients[tap] - direction * difference.sign).toShort()
            error -= ((direction * abs(difference)) shr shift) * (j + 1)
        }
    }
}
