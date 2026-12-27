package dev.mochiplay.applemusic.hls

import kotlin.math.roundToInt

data class AlacAudioGroup(val sampleRate: Int, val bitDepth: Int)

private val alacPattern = Regex(
    """audio-alac-(?:(?:stereo|mono)-)?([0-9]+(?:\.[0-9]+)?)-(16|20|24|32)""", RegexOption.IGNORE_CASE,
)
private val bitratePattern = Regex("""^audio-(?:HE-)?(?:stereo|mono)-(\d{2,3})(?:-|$)""", RegexOption.IGNORE_CASE)

fun parseAlacAudioGroup(group: String): AlacAudioGroup? {
    val match = alacPattern.matchEntire(group.trim()) ?: return null
    val number = match.groupValues[1].toDoubleOrNull() ?: return null
    val hz = when {
        number == 44.0 -> 44100
        number < 1000 -> (number * 1000).roundToInt()
        else -> number.toInt()
    }
    if (hz !in 8000..384000) return null
    return AlacAudioGroup(hz, match.groupValues[2].toInt())
}

fun groupBitRate(group: String): Int = (bitratePattern.find(group)?.groupValues?.get(1)?.toInt() ?: 0) * 1000
fun isAudioGroupQuality(value: String): Boolean = value.trim().startsWith("audio-", true)

private val audioTokens = setOf(
    "aac", "he", "he2", "heaac", "xhe", "usac", "atmos", "ac3", "ec3", "eac3", "mp3", "opus", "flac", "lpcm",
    "pcm", "dolby", "mono", "stereo", "binaural", "downmix", "2ch", "6ch", "8ch", "5.1", "7.1",
)

fun validateAudioGroupName(group: String): String {
    val name = group.trim()
    require(isAudioGroupQuality(name)) { "HLS: expected an audio group" }
    if (name.startsWith("audio-alac", true)) {
        require(parseAlacAudioGroup(name) != null) { "HLS: invalid ALAC group" }
        return name
    }
    val numbers = name.drop(6).lowercase().split('-').filterNot { it in audioTokens }.map {
        requireNotNull(it.toDoubleOrNull()?.takeIf(Double::isFinite)) { "HLS: unknown group token" }
    }
    val depths = setOf(16.0, 20.0, 24.0, 32.0)
    val khz = setOf(32.0, 44.0, 44.1, 48.0, 88.0, 96.0, 176.0, 192.0)
    require(numbers.isNotEmpty()) { "HLS: missing audio group rate" }
    var hasRate = false
    for ((index, number) in numbers.withIndex()) {
        when {
            hasRate && number in depths -> continue
            number in 8000.0..384000.0 -> hasRate = true
            number in khz && numbers.drop(index + 1).any { it in depths } -> hasRate = true
            else -> require(!hasRate && number in 8.0..999.0) { "HLS: invalid rate or depth" }
        }
    }
    return name
}

data class AudioVariant(
    val uri: String,
    val audio: String = "",
    val codecs: String = "",
    val bandwidth: Int = 0,
    val bitDepth: Int = parseAlacAudioGroup(audio)?.bitDepth ?: 0,
    val sampleRate: Int = parseAlacAudioGroup(audio)?.sampleRate ?: 0,
    val channels: String = "",
) {
    val bitRate: Int get() = groupBitRate(audio).takeIf { it > 0 } ?: bandwidth
}

data class SelectOptions(val maxSampleRate: Int = 0, val maxBitDepth: Int = 0, val maxBitRate: Int = 0)

class CodecNotFoundException(val codec: String) : IllegalArgumentException("HLS: no matching $codec audio variant")

fun parseAudioMaster(body: String, baseUrl: String): List<AudioVariant> = readMaster(body, baseUrl).variants
    .filterNot { it.isVideo }.map { AudioVariant(it.uri, it.audio, it.codecs, it.bandwidth, it.bitDepth, it.sampleRate, it.channels) }

fun normalizeAudioCodec(codec: String): String = when (val name = codec.trim().lowercase()) {
    "binaural", "downmix" -> "aac-$name"
    "atmos", "ec-3", "eac3" -> "ec3"
    "ac-3" -> "ac3"
    "he-aac", "heaac" -> "he"
    "xhe-aac", "xheaac", "usac" -> "xhe"
    else -> name
}

private const val AAC = "audio-(?:stereo|mono)-[0-9]{2,3}"
private const val HE = "audio-he-(?:stereo|mono)-[0-9]{2,3}"
private val codecGroups = mapOf(
    "alac" to listOf(alacPattern),
    "aac" to listOf(Regex(AAC)),
    "he" to listOf(Regex(HE), Regex("audio-(?:stereo|mono)-64")),
    "xhe" to listOf(Regex("audio-(?:xhe|usac)-(?:stereo|mono)-[0-9]{2,3}")),
    "aac-binaural" to listOf(Regex("$AAC-binaural"), Regex("$HE-binaural")),
    "aac-downmix" to listOf(Regex("$AAC-downmix"), Regex("$HE-downmix")),
    "he-binaural" to listOf(Regex("$HE-binaural")),
    "he-downmix" to listOf(Regex("$HE-downmix")),
    "ec3" to listOf(Regex("audio-(?:atmos|ec3)-[0-9]{3,4}")),
    "ac3" to listOf(Regex("audio-ac3-[0-9]{3}")),
)

fun knownAudioCodec(codec: String): Boolean = normalizeAudioCodec(codec) in codecGroups

/** Earlier group patterns outrank fallback codecs, even when the latter advertise a higher bandwidth. */
fun selectAudioVariant(
    variants: List<AudioVariant>,
    codec: String,
    opts: SelectOptions = SelectOptions(),
): AudioVariant {
    val name = normalizeAudioCodec(codec)
    val patterns = codecGroups[name] ?: throw CodecNotFoundException(codec)
    val candidates = variants.filter {
        (opts.maxBitRate <= 0 || it.bitRate in 1..opts.maxBitRate) &&
            (name != "alac" || (opts.maxSampleRate <= 0 || it.sampleRate in 1..opts.maxSampleRate) &&
                (opts.maxBitDepth <= 0 || it.bitDepth in 1..opts.maxBitDepth))
    }
    for (pattern in patterns) {
        candidates.filter { pattern.matches(it.audio.lowercase()) }.maxByOrNull { it.bandwidth }?.let { return it }
    }
    val fallback = when (name) {
        "xhe" -> "mp4a.40.42"
        "aac" -> "mp4a.40.2"
        "he" -> "mp4a.40.5"
        "alac" -> "alac"
        "ec3" -> "ec-3"
        "ac3" -> "ac-3"
        else -> throw CodecNotFoundException(codec)
    }
    return candidates.filter { v ->
        !isSpatialGroup(v.audio, v.channels) && v.codecs.split(',').any { it.trim().equals(fallback, true) }
    }.maxByOrNull { it.bandwidth } ?: throw CodecNotFoundException(codec)
}

fun masterSatisfiesAlac(variants: List<AudioVariant>, maxSampleRate: Int = 0, maxBitDepth: Int = 0): Boolean {
    val best = try {
        selectAudioVariant(variants, "alac", SelectOptions(maxSampleRate, maxBitDepth))
    } catch (_: CodecNotFoundException) {
        return false
    }
    return maxSampleRate in 1..48000 ||
        best.sampleRate >= (maxSampleRate.takeIf { it > 0 } ?: 192000) &&
        best.bitDepth >= (maxBitDepth.takeIf { it > 0 } ?: 24)
}
