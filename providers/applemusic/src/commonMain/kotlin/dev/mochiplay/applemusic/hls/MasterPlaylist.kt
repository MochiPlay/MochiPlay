package dev.mochiplay.applemusic.hls

data class MediaRendition(
    val type: String,
    val groupId: String,
    val name: String = "",
    val uri: String = "",
    val language: String = "",
    val channels: String = "",
    val instreamId: String = "",
    val default: Boolean = false,
    val autoselect: Boolean = false,
    val forced: Boolean = false,
    val characteristics: String = "",
    val stableId: String = "",
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
) {
    val isAudio: Boolean get() = type.equals("AUDIO", true)
    val isSubtitles: Boolean get() = type.equals("SUBTITLES", true)
    val isClosedCaptions: Boolean get() = type.equals("CLOSED-CAPTIONS", true)
    val isSpatialDownmix: Boolean get() = isSpatialGroup(groupId, channels)
    val bitrateHint: Int get() = groupId.split('-').asReversed().firstNotNullOfOrNull {
        it.toIntOrNull()?.takeIf { n -> n > 0 }
    } ?: 0
}

internal fun isSpatialGroup(group: String, channels: String): Boolean =
    (group.split('-') + channels.split('/')).any { it.equals("downmix", true) || it.equals("binaural", true) }

data class MasterPlaylist(val variants: List<VideoVariant>, val media: List<MediaRendition> = emptyList()) {
    fun audioRenditions(groupId: String = ""): List<MediaRendition> = media.filter {
        it.isAudio && it.uri.isNotEmpty() && (groupId.isEmpty() || groupId == it.groupId)
    }

    fun subtitleRenditions(groupId: String = ""): List<MediaRendition> = media.filter {
        it.isSubtitles && it.uri.isNotEmpty() && (groupId.isEmpty() || groupId == it.groupId)
    }

    fun closedCaptionRenditions(groupId: String = ""): List<MediaRendition> =
        if (groupId.equals("NONE", true)) emptyList() else media.filter {
            it.isClosedCaptions && (groupId.isEmpty() || groupId == it.groupId)
        }

    fun selectAudioFor(variant: VideoVariant): MediaRendition? {
        if (variant.audio.isNotEmpty()) {
            audioRenditions(variant.audio).maxWithOrNull(compareBy({ it.default }, { it.autoselect }, { it.bitrateHint }))
                ?.let { return it }
        }
        return audioRenditions().maxWithOrNull(
            compareBy({ !it.isSpatialDownmix }, { it.bitrateHint }, { it.default }, { it.autoselect }),
        )
    }

    fun selectVideo(quality: String = "best", preferHevc: Boolean = true): VideoVariant =
        selectVideoByQuality(variants, quality, preferHevc)

    fun selectAudioGroup(groupId: String): VideoVariant = requireNotNull(
        variants.filter { it.audio == groupId.trim() }.maxWithOrNull(
            compareBy({ !it.isVideo }, { it.bandwidth }, { it.sampleRate }),
        ),
    ) { "HLS: no matching audio group" }

    fun byQuality(quality: String, alacMax: Int = 0): VideoVariant? {
        val name = quality.trim()
        if (isAudioGroupQuality(name)) return if (variants.any { it.audio == name }) selectAudioGroup(name) else null
        val q = name.lowercase()
        if (q == "auto") return listOf("hi-res", "alac", "atmos", "ac3", "aac").firstNotNullOfOrNull {
            byQuality(it, alacMax)
        }
        val audio = variants.filterNot { it.isVideo }
        return when (q) {
            "alac", "hi-res" -> audio.filter {
                it.isAlac && (alacMax <= 0 || it.sampleRate <= alacMax) && (q == "alac" || it.isHiRes)
            }.maxWithOrNull(compareBy({ it.sampleRate }, { it.bitDepth }, { it.bandwidth }))
            "atmos", "ec3" -> audio.filter { it.isAtmos }.maxByOrNull { it.bandwidth }
            "ac3" -> audio.filter { it.isAc3 }.maxByOrNull { it.bandwidth }
            "aac" -> audio.filter { it.isAac }.maxWithOrNull(
                compareBy({ !isSpatialGroup(it.audio, it.channels) }, { it.bandwidth }),
            )
            else -> null
        }
    }
}

private fun Map<String, String>.positive(name: String): Int = this[name]?.toIntOrNull()?.takeIf { it > 0 } ?: 0
private fun Map<String, String>.rate() = positive("SAMPLE-RATE").takeIf { it > 0 } ?: positive("sample_rate")
private fun Map<String, String>.depth() = positive("BIT-DEPTH").takeIf { it > 0 } ?: positive("bit_depth")

private fun rendition(attrs: Map<String, String>, baseUrl: String) = MediaRendition(
    type = attrs["TYPE"].orEmpty(),
    groupId = attrs["GROUP-ID"].orEmpty(),
    name = attrs["NAME"].orEmpty(),
    uri = attrs["URI"]?.takeIf { it.isNotBlank() }?.let { resolveMediaUrl(baseUrl, it) }.orEmpty(),
    language = attrs["LANGUAGE"].orEmpty(),
    channels = attrs["CHANNELS"].orEmpty(),
    instreamId = attrs["INSTREAM-ID"].orEmpty(),
    default = attrs["DEFAULT"].equals("YES", true),
    autoselect = attrs["AUTOSELECT"].equals("YES", true),
    forced = attrs["FORCED"].equals("YES", true),
    characteristics = attrs["CHARACTERISTICS"].orEmpty(),
    stableId = attrs["STABLE-RENDITION-ID"].orEmpty(),
    sampleRate = attrs.rate(),
    bitDepth = attrs.depth(),
)

private fun variant(uri: String, attrs: Map<String, String>, group: MediaRendition?): VideoVariant {
    val resolution = attrs["RESOLUTION"].orEmpty().lowercase()
    val w = resolution.substringBefore('x', "").toIntOrNull() ?: 0
    val h = resolution.substringAfter('x', "").toIntOrNull() ?: 0
    val avg = attrs.positive("AVERAGE-BANDWIDTH")
    val audio = attrs["AUDIO"].orEmpty()
    val alac = parseAlacAudioGroup(audio)
    return VideoVariant(
        uri = uri,
        width = if (w > 0 && h > 0) w else 0,
        height = if (w > 0 && h > 0) h else 0,
        codecs = attrs["CODECS"].orEmpty(),
        audio = audio,
        subtitles = attrs["SUBTITLES"].orEmpty(),
        closedCaptions = attrs["CLOSED-CAPTIONS"].orEmpty(),
        bandwidth = if (avg > 0) avg else attrs.positive("BANDWIDTH"),
        averageBandwidth = avg,
        frameRate = attrs["FRAME-RATE"]?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: 0.0,
        videoRange = attrs["VIDEO-RANGE"].orEmpty(),
        sampleRate = group?.sampleRate?.takeIf { it > 0 } ?: attrs.rate().takeIf { it > 0 } ?: alac?.sampleRate ?: 0,
        bitDepth = group?.bitDepth?.takeIf { it > 0 } ?: attrs.depth().takeIf { it > 0 } ?: alac?.bitDepth ?: 0,
        channels = group?.channels?.takeIf { it.isNotEmpty() } ?: attrs["CHANNELS"].orEmpty(),
    )
}

internal fun readMaster(body: String, baseUrl: String): MasterPlaylist {
    val media = mutableListOf<MediaRendition>()
    val streams = mutableListOf<Pair<String, Map<String, String>>>()
    var pending: Map<String, String>? = null
    for (line in playlistLines(body)) {
        when {
            line.startsWith("#EXT-X-MEDIA:") -> media += rendition(parseAttrs(line.substringAfter(':')), baseUrl)
            line.startsWith("#EXT-X-STREAM-INF:") -> {
                val attrs = parseAttrs(line.substringAfter(':'))
                if (attrs["HDCP-LEVEL"]?.equals("NONE", true) == false || "ALLOWED-CPC" in attrs) {
                    throw ProtectedMediaException()
                }
                pending = attrs
            }
            !line.startsWith('#') && pending != null -> {
                streams += resolveMediaUrl(baseUrl, line) to pending
                pending = null
            }
        }
    }
    // Renditions can be declared after the streams referencing them.
    val groups = media.filter { it.isAudio || it.type.isEmpty() }.associateBy { it.groupId }
    return MasterPlaylist(streams.map { (uri, attrs) -> variant(uri, attrs, groups[attrs["AUDIO"]]) }, media)
}

fun parseMasterPlaylist(body: String, baseUrl: String): MasterPlaylist = readMaster(body, baseUrl).also {
    require(it.variants.isNotEmpty()) { "HLS: no variants in master playlist" }
}

fun parseVideoMaster(body: String, baseUrl: String): List<VideoVariant> = parseMasterPlaylist(body, baseUrl).variants
