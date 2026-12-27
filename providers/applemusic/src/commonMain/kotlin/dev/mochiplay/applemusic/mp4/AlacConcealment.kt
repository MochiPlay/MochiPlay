package dev.mochiplay.applemusic.mp4

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Synthesize a missing frame from the decoded PCM immediately before and/or after the gap.
 * Supply the actual [sampleCount] for a partial frame. With no context the result is silence.
 * The estimates fade towards silence for long gaps; the source buffers are never changed.
 */
fun concealAlacFrame(
    params: AlacParams,
    previous: AlacPcm?,
    next: AlacPcm?,
    sampleCount: Int = params.maxSamplesPerFrame,
): AlacPcm {
    require(sampleCount in 1..params.maxSamplesPerFrame) { "Invalid ALAC gap length: $sampleCount" }
    require(previous == null || previous.channels.size == params.channels) { "Previous channel count mismatch" }
    require(next == null || next.channels.size == params.channels) { "Next channel count mismatch" }
    val limit = (1L shl (params.sampleSize - 1)).toDouble()
    val fadeLength = maxOf(1, params.sampleRate / 50) // 20 ms of context from each boundary
    val length = minOf(sampleCount, fadeLength)
    return AlacPcm(Array(params.channels) { ch ->
        val forward = previous?.let { extrapolate(it.channels[ch], length, reverse = false) }
        val backward = next?.let { extrapolate(it.channels[ch], length, reverse = true) }
        IntArray(sampleCount) { i ->
            val j = sampleCount - i - 1
            val left = if (forward != null && i < length) forward[i] * fade(i, fadeLength) else 0.0
            val right = if (backward != null && j < length) backward[j] * fade(j, fadeLength) else 0.0
            val value = when {
                forward == null -> right
                backward == null -> left
                else -> {
                    val weight = (i + 1.0) / (sampleCount + 1.0)
                    left * (1.0 - weight) + right * weight
                }
            }
            value.coerceIn(-limit, limit - 1).roundToInt()
        }
    })
}

private fun fade(distance: Int, length: Int): Double {
    val t = distance.toDouble() / length
    return 1.0 - t * t * (3.0 - 2.0 * t)
}

/** Fit a stable AR model to at most 512 samples using Burg's forward/backward errors. */
private fun extrapolate(channel: IntArray, length: Int, reverse: Boolean): DoubleArray {
    val n = minOf(512, channel.size)
    val order = minOf(24, n / 4)
    val signal = DoubleArray(n + length)
    var peak = 0.0
    for (i in 0 until n) {
        signal[i] = channel[if (reverse) n - i - 1 else channel.size - n + i].toDouble()
        peak = maxOf(peak, abs(signal[i]))
    }
    if (order == 0 || peak == 0.0) return DoubleArray(length) { signal[n - 1] }

    val forward = signal.copyOf(n)
    val backward = signal.copyOf(n)
    val taps = DoubleArray(order + 1)
    val previous = DoubleArray(order + 1)
    for (m in 1..order) {
        var cross = 0.0
        var energy = 0.0
        for (i in m until n) {
            val f = forward[i]
            val b = backward[i - 1]
            cross += f * b
            energy += f * f + b * b
        }
        if (energy <= 1e-12) break
        val reflection = (-2.0 * cross / energy).coerceIn(-0.999999, 0.999999)
        taps.copyInto(previous, endIndex = m)
        for (i in 1 until m) taps[i] += reflection * previous[m - i]
        taps[m] = reflection
        for (i in n - 1 downTo m) {
            val f = forward[i]
            val b = backward[i - 1]
            forward[i] = f + reflection * b
            backward[i] = b + reflection * f
        }
    }
    for (i in n until signal.size) {
        var value = 0.0
        for (k in 1..order) value -= taps[k] * signal[i - k]
        signal[i] = value.coerceIn(-peak, peak)
    }
    return signal.copyOfRange(n, signal.size)
}
