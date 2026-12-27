package dev.mochiplay.applemusic.hls

data class VideoVariant(
    val uri: String,
    val width: Int = 0,
    val height: Int = 0,
    val codecs: String = "",
    val audio: String = "",
    val subtitles: String = "",
    val closedCaptions: String = "",
    val bandwidth: Int = 0,
    val averageBandwidth: Int = 0,
    val frameRate: Double = 0.0,
    val videoRange: String = "",
    val sampleRate: Int = parseAlacAudioGroup(audio)?.sampleRate ?: 0,
    val bitDepth: Int = parseAlacAudioGroup(audio)?.bitDepth ?: 0,
    val channels: String = "",
) {
    private val formats = codecs.lowercase().split(',').map { it.trim().substringBefore('.') }
    val resolution: String get() = if (width > 0 && height > 0) "${width}x$height" else ""
    val isAvc: Boolean get() = "avc1" in formats || "avc3" in formats
    val isHevc: Boolean get() = isHvc1 || "hev1" in formats || "dvh1" in formats || "dvhe" in formats
    val isVideo: Boolean get() = height > 0 || isAvc || isHevc || "av01" in formats || "vp09" in formats
    val isAlac: Boolean get() = "alac" in formats || audio.startsWith("audio-alac-", true)
    val isHiRes: Boolean get() = isAlac && sampleRate > 48000
    val isAac: Boolean get() = "mp4a" in formats
    val isAtmos: Boolean get() = "ec-3" in formats || audio.contains("atmos", true)
    val isAc3: Boolean get() = "ac-3" in formats && !isAtmos
    val isDownmix: Boolean get() = "downmix" in audio.lowercase().split('-')
    val isBinaural: Boolean get() = "binaural" in audio.lowercase().split('-')
    internal val isHvc1: Boolean get() = "hvc1" in formats
    internal val area: Long get() = width.toLong() * height
    internal val shortSide: Int get() = minOf(width, height)

    fun describe(): String = listOf(audio.ifEmpty { codecs }, bandwidth.toString(), resolution)
        .filter { it.isNotEmpty() }.joinToString(" | ")
}

enum class VideoCodecPreference { HEVC, H264, BALANCED }

fun selectVideoByQuality(
    variants: List<VideoVariant>,
    quality: String,
    preferHevc: Boolean = true,
): VideoVariant {
    val tier = quality.trim().lowercase()
    val heights = when (tier) {
        "", "best" -> 0..Int.MAX_VALUE
        "4k", "2160p" -> 2160..Int.MAX_VALUE
        "1080p" -> 1..1080
        "720p" -> 1..720
        "480p" -> 1..576
        "sd" -> 1..480
        else -> throw IllegalArgumentException("HLS: unknown video quality")
    }
    val pool = variants.filter { it.isVideo && it.uri.isNotBlank() && it.height in heights }
    require(pool.isNotEmpty()) { "HLS: no variant for video quality $quality" }
    if (tier == "sd") return pool.minWith(compareBy({ it.height }, { it.width }, { !it.isAvc }, { it.bandwidth }))
    return pool.maxWith(compareBy({ it.height }, { it.width }, { if (preferHevc) it.isHevc else it.isAvc }, { it.bandwidth }))
}

private fun VideoVariant.hasDimensions() = uri.isNotBlank() && width > 0 && height > 0

fun pickVideoByShortSide(variants: List<VideoVariant>, minShortPx: Int): VideoVariant? {
    val valid = variants.filter { it.hasDimensions() }
    val pool = valid.filter { it.isAvc }.ifEmpty { valid }
    return pool.filter { it.shortSide >= minShortPx }.minWithOrNull(
        compareBy<VideoVariant> { it.shortSide }.thenByDescending { it.bandwidth },
    ) ?: pool.maxWithOrNull(compareBy({ it.shortSide }, { it.bandwidth }))
}

fun pickVideoByBounds(
    variants: List<VideoVariant>,
    targetW: Int,
    targetH: Int,
    maxW: Int = 0,
    maxH: Int = 0,
): VideoVariant? {
    val pool = variants.filter {
        it.hasDimensions() && it.isAvc && (maxW <= 0 || it.width <= maxW) && (maxH <= 0 || it.height <= maxH)
    }
    return pool.filter { it.width >= targetW && it.height >= targetH }
        .minWithOrNull(compareBy({ it.area }, { it.bandwidth }))
        ?: pool.maxWithOrNull(compareBy<VideoVariant> { it.area }.thenByDescending { it.bandwidth })
}

/** Animated covers favor hvc1 over hev1 for playback compatibility; balanced targets 640 px AVC. */
fun selectVideoVariant(
    variants: List<VideoVariant>,
    preference: VideoCodecPreference = VideoCodecPreference.HEVC,
): VideoVariant? {
    val valid = variants.filter { it.hasDimensions() }
    val avc = valid.filter { it.isAvc }
    val pool = when (preference) {
        VideoCodecPreference.BALANCED -> return pickVideoByShortSide(avc, 640)
        VideoCodecPreference.H264 -> avc
        VideoCodecPreference.HEVC -> valid.filter { it.isHvc1 }.ifEmpty { valid.filter { it.isHevc } }
            .ifEmpty { avc }.ifEmpty { valid }
    }
    return pool.maxWithOrNull(compareBy({ it.area }, { it.bandwidth }, { it.frameRate }))
}
