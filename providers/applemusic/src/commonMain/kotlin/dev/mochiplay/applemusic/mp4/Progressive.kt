package dev.mochiplay.applemusic.mp4

data class HeadReserveHint(
    val durationMs: Int = 0,
    val hasLyrics: Boolean = false,
    val embedCover: Boolean = false,
    val embedLyrics: Boolean = false,
    val coverBytes: Int = 0,
)

data class ProgressiveMuxOptions(
    val verifyInline: Boolean = false,
    val forceCo64: Boolean = false,
    val headReserve: Int = 0,
    val headReserveHint: HeadReserveHint? = null,
    val disableHeadReserve: Boolean = false,
    val sampleObserver: ((Mp4Sample, ByteArray) -> Unit)? = null,
)

data class ProgressiveMuxResult(
    val bytes: ByteArray,
    val codec: String,
    val sampleCount: Int,
    val mdatBytes: Int,
    val headFaststart: Boolean,
    val verified: Boolean,
)

fun estimateHeadReserve(hint: HeadReserveHint, initMoov: IsoBox? = null, codec: String = "", alacMaxSamples: Int = 0): Int {
    val scale = initMoov?.tracks("soun")?.firstOrNull()?.path("mdia", "mdhd")?.timescale()?.takeIf { it > 0 } ?: 48000L
    val frame = when (codec) {
        "alac" -> alacMaxSamples.takeIf { it > 0 } ?: 4096
        "ec-3", "ac-3" -> 1536
        else -> 1024
    }
    val table = if (hint.durationMs > 0) {
        val count = hint.durationMs * scale / (1000L * frame) + 32
        count * 4 + count / 2 + 512
    } else 16384L
    var total = 4096 + table + 16384
    if (hint.embedLyrics && hint.hasLyrics) total += 4096
    if (hint.embedCover && hint.coverBytes > 0) total += hint.coverBytes + 512L
    return ((total + 7) and -8L).coerceIn(8, 64L shl 20).toInt()
}

fun normalizeAlacSampleEntry(entry: IsoBox): ByteArray {
    require(entry.type == "alac" && entry.payloadSize >= 28)
    val cookie = entry.child("alac") ?: entry.path("wave", "alac") ?: return entry.raw()
    val params = parseAlacMagicCookie(cookie.raw())
    var rate = params.sampleRate
    while (rate > 65535) rate /= 2
    val header = entry.payloadStart - entry.start
    return entry.raw().also {
        it[header + 18] = 0
        it[header + 19] = params.sampleSize.toByte()
        it.put32(header + 24, rate shl 16)
    }
}

/** Rebuild the first clear sound track as progressive M4A. Fragment offsets are local to each input. */
fun muxProgressive(
    init: ByteArray,
    fragments: List<ByteArray> = emptyList(),
    opts: ProgressiveMuxOptions = ProgressiveMuxOptions(),
): ProgressiveMuxResult {
    val source = if (fragments.isEmpty()) sourceTrack(init, "soun", 1) else {
        val movie = movie(init)
        val track = requireNotNull(movie.tracks("soun").firstOrNull()) { "mp4: no audio track" }
        val samples = mutableListOf<Mp4Sample>()
        var offset = 0L
        var nextTime = 0L
        for (fragment in fragments) {
            val batch = readTrackSamples(fragment, track)
            val initial = batch.firstOrNull()?.dts ?: 0L
            for (sample in batch) {
                samples += sample.copy(offset = (sample.offset + offset).asIndex(), dts = nextTime + (sample.dts - initial))
            }
            offset += fragment.size
            nextTime = samples.last().let { it.dts + it.duration }
        }
        SourceTrack(1, joinBytes(fragments), movie, track, samples)
    }
    val codec = source.entry.type
    val alac = if (codec == "alac") {
        val cookie = source.entry.child("alac") ?: source.entry.path("wave", "alac")
        parseAlacMagicCookie(requireNotNull(cookie) { "mp4: missing ALAC configuration" }.raw())
    } else null
    if (opts.verifyInline || opts.sampleObserver != null) {
        val decoder = if (opts.verifyInline && alac != null) AlacDecoder(alac) else null
        val aac = if (codec == "mp4a") aacConfigFromAudioEntry(source.entry) ?: AacAudioConfig() else null
        for (sample in source.samples) {
            val packet = source.source.copyOfRange(sample.offset, sample.offset + sample.size)
            if (opts.verifyInline) when {
                decoder != null -> decoder.decodePacket(packet)
                aac != null -> verifyAacPacket(packet, aac)
                codec == "ac-3" || codec == "ec-3" -> verifyDolbyPacket(packet)
                else -> throw IllegalArgumentException("mp4: cannot verify $codec")
            }
            opts.sampleObserver?.invoke(sample, packet)
        }
    }
    val reserve = when {
        opts.disableHeadReserve -> 0
        opts.headReserve > 0 -> opts.headReserve.coerceIn(8, 64 shl 20)
        opts.headReserveHint != null -> estimateHeadReserve(opts.headReserveHint, source.movie, codec, alac?.maxSamplesPerFrame ?: 0)
        else -> 65536
    }
    val result = muxTracks(listOf(source), InterleavedMuxOptions(majorBrand = "M4A ", forceCo64 = opts.forceCo64), reserve, opts.disableHeadReserve)
    return ProgressiveMuxResult(result.bytes, codec, source.samples.size, result.payloadSize, !opts.disableHeadReserve, opts.verifyInline)
}
