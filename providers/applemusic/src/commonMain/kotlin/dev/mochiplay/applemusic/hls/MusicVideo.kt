package dev.mochiplay.applemusic.hls

enum class VideoCodecPolicy { HEVC, H264 }
enum class VideoDynamicRange { HDR, DV, SDR }
enum class VideoAudioPolicy { AAC, ATMOS, AC3 }

data class MvSelectOptions(
    val quality: String = "best",
    val codec: VideoCodecPolicy = VideoCodecPolicy.HEVC,
    val dynamicRange: VideoDynamicRange = VideoDynamicRange.HDR,
    val allow4K: Boolean = false,
)

/** Group letterboxed streams into the same resolution tier as their uncropped equivalents. */
val VideoVariant.effectiveHeight: Int get() = when {
    height >= 2000 || width >= 3200 -> 2160
    height >= 1000 || width >= 1600 -> 1080
    height >= 680 || width >= 1100 -> 720
    height >= 440 || width >= 700 -> 480
    else -> height.coerceAtLeast(0)
}

val VideoVariant.isDolbyVision: Boolean get() = codecs.contains("dvh1", true) || codecs.contains("dvhe", true)
val VideoVariant.isHdr: Boolean get() = !isDolbyVision && videoRange.trim().uppercase() in listOf("PQ", "HLG")
val VideoVariant.isSdr: Boolean get() = !isDolbyVision && !isHdr

fun orderMvVideoVariants(variants: List<VideoVariant>, opts: MvSelectOptions = MvSelectOptions()): List<VideoVariant> {
    val maxHeight = when (opts.quality.trim().lowercase()) {
        "best", "", "4k", "2160p" -> if (opts.allow4K) 2160 else 1080
        "1080p" -> 1080
        "720p" -> 720
        "480p", "sd" -> 480
        else -> throw IllegalArgumentException("HLS: unknown video quality ${opts.quality}")
    }
    fun codec(v: VideoVariant) = when (opts.codec) {
        VideoCodecPolicy.H264 -> if (v.isAvc) 2 else 0
        VideoCodecPolicy.HEVC -> if (v.isHevc) 2 else if (v.isAvc) 1 else 0
    }
    fun range(v: VideoVariant) = when (opts.dynamicRange) {
        VideoDynamicRange.DV -> if (v.isDolbyVision) 3 else if (v.isHdr) 2 else 1
        VideoDynamicRange.HDR -> if (v.isHdr) 3 else if (v.isSdr) 2 else 1
        VideoDynamicRange.SDR -> if (v.isSdr) 3 else if (v.isHdr) 2 else 1
    }
    val candidates = variants.filter { it.isVideo && it.uri.isNotBlank() && it.effectiveHeight in 1..maxHeight }
    require(candidates.isNotEmpty()) { "HLS: no matching video variants" }
    return candidates.sortedWith(compareByDescending<VideoVariant> { it.effectiveHeight }
        .thenByDescending(::codec).thenByDescending(::range).thenByDescending { it.area }
        .thenByDescending { it.frameRate }.thenByDescending { it.bandwidth })
}

fun selectMvAudioRendition(
    master: MasterPlaylist,
    variant: VideoVariant,
    policy: VideoAudioPolicy = VideoAudioPolicy.AAC,
): MediaRendition? {
    val codecs = master.variants.groupBy { it.audio }.mapValues { (_, variants) ->
        variants.flatMap { it.codecs.lowercase().split(',') }.map { it.trim().substringBefore('.') }.toSet()
    }
    fun score(r: MediaRendition): Int {
        if (r.isSpatialDownmix) return 1
        val group = r.groupId.lowercase()
        val formats = codecs[r.groupId].orEmpty()
        val channels = r.channels.substringBefore('/').trim().toIntOrNull() ?: 0
        val atmos = when {
            "ec-3" in formats || "ec+3" in formats || r.channels.contains("joc", true) -> true
            formats.any { it in listOf("ac-3", "mp4a", "alac", "flac") } -> false
            else -> listOf("atmos", "ec3", "ec-3", "eac3").any { it in group }
        }
        val ac3 = !atmos && when {
            "ac-3" in formats -> true
            formats.any { it in listOf("mp4a", "alac", "flac") } -> false
            else -> "ac3" in group || "ac-3" in group || channels >= 6
        }
        val aac = !atmos && !ac3 && ("mp4a" in formats || "alac" !in formats && "flac" !in formats && channels <= 2)
        return when (policy) {
            VideoAudioPolicy.ATMOS -> if (atmos) 4 else if (ac3) 3 else if (aac) 2 else 1
            VideoAudioPolicy.AC3 -> if (ac3) 4 else if (aac) 3 else if (atmos) 2 else 1
            VideoAudioPolicy.AAC -> when {
                aac && variant.audio.isNotEmpty() && r.groupId == variant.audio -> 5
                aac -> 4
                ac3 || atmos -> 2
                else -> 1
            }
        }
    }
    return master.audioRenditions().maxWithOrNull(compareBy(::score, { it.bitrateHint }, { it.default }, { it.autoselect }))
}
