package dev.mochiplay.applemusic.mp4

import kotlin.math.pow

const val SOUND_CHECK_TARGET_LKFS = -16.0
const val MAX_HEADER_BYTES = 64 * 1024
private const val MAX_LOUDNESS_BYTES = 64 * 1024

/** Program loudness in LKFS and linear peaks (1.0 = full scale). Zero means unspecified. */
data class Loudness(
    val lkfs: Double = 0.0,
    val samplePeak: Double = 0.0,
    val truePeak: Double = 0.0,
    val album: Loudness? = null,
) {
    val peak: Double get() = if (truePeak != 0.0) truePeak else samplePeak
    val hasData: Boolean get() = lkfs != 0.0 || peak != 0.0

    fun soundCheckGain(): Double = soundCheckGainFor(SOUND_CHECK_TARGET_LKFS)
    fun albumSoundCheckGain(): Double = album?.soundCheckGain() ?: 0.0
    fun soundCheckGainFor(targetLkfs: Double): Double = if (lkfs == 0.0) 0.0 else targetLkfs - lkfs
}

/** Copy up to and including the first moov, without requiring any subsequent media data. */
fun readHeader(bytes: ByteArray): ByteArray {
    for (box in scanBoxes(bytes)) {
        require(box.end <= MAX_HEADER_BYTES) { "mp4: ${box.type} exceeds $MAX_HEADER_BYTES-byte header limit" }
        requireClearMedia(listOf(box))
        if (box.type == "moov") return bytes.copyOf(box.end)
    }
    throw IllegalArgumentException("mp4: missing moov in header")
}

/** Inspect the first track. [Loudness.album] is non-null even if only album data is available or both are absent. */
fun readLoudness(head: ByteArray): Loudness = inspectLoudness(head, firstTrackOnly = true)

/** Find the first track with baseline loudness in a complete movie, including tail-moov layouts. */
fun readLoudnessAt(bytes: ByteArray): Loudness = inspectLoudness(bytes, firstTrackOnly = false)

private fun inspectLoudness(bytes: ByteArray, firstTrackOnly: Boolean): Loudness {
    val empty = Loudness(album = Loudness())
    try {
        val moov = scanBoxes(bytes).firstOrNull { it.type == "moov" } ?: return empty
        requireClearMedia(listOf(moov))
        for (track in moov.children()) {
            if (track.type != "trak") continue
            val ludt = track.path("udta", "ludt")
            if (ludt != null && ludt.payloadSize in 1..MAX_LOUDNESS_BYTES) {
                val children = ludt.children()
                fun level(name: String) = children.firstOrNull { it.type == name }?.let {
                    parseLoudnessBox(bytes, it.payloadStart, it.end)
                } ?: Loudness()
                val trackLevel = level("tlou")
                if (firstTrackOnly || trackLevel.hasData) return trackLevel.copy(album = level("alou"))
            }
            if (firstTrackOnly) break
        }
    } catch (_: IllegalArgumentException) {
        return empty
    }
    return empty
}

/** Parse a tlou or alou FullBox payload. Returns null for missing or incomplete baseline measurements. */
fun parseLoudnessBox(payload: ByteArray): Loudness? = parseLoudnessBox(payload, 0, payload.size)

private fun parseLoudnessBox(bytes: ByteArray, start: Int, end: Int): Loudness? {
    fun byte(at: Int) = bytes[at].toInt() and 255
    if (end - start < 4) return null
    val multipleSets = byte(start) >= 1
    var pos = start + 4
    if (multipleSets && pos == end) return null
    val sets = if (multipleSets) byte(pos++) and 63 else 1
    repeat(sets) {
        if (multipleSets && pos == end) return null
        val eq = if (multipleSets) byte(pos++) and 63 else 0
        if (end - pos < 7) return null
        val ids = (byte(pos) shl 8) or byte(pos + 1)
        val peaks = (byte(pos + 2) shl 16) or (byte(pos + 3) shl 8) or byte(pos + 4)
        val count = byte(pos + 6)
        pos += 7
        if (end - pos < count * 3) return null
        // The low 13 bits hold the downmix and DRC identifiers; zero denotes the original mix.
        if (eq != 0 || ids and 0x1fff != 0) {
            pos += count * 3
            return@repeat
        }
        var lkfs = 0.0
        repeat(count) {
            if (byte(pos) == 1) lkfs = -57.75 + 0.25 * byte(pos + 1) // program loudness
            pos += 3
        }
        val level = Loudness(lkfs, linearPeak(peaks ushr 12), linearPeak(peaks and 0xfff))
        return level.takeIf { it.hasData }
    }
    return null
}

// Peak codes count down from +20 dBFS in steps of 1/32 dB.
private fun linearPeak(code: Int): Double = if (code == 0) 0.0 else 10.0.pow((20.0 - code / 32.0) / 20.0)
