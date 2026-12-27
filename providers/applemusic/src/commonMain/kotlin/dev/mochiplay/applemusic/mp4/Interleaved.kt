package dev.mochiplay.applemusic.mp4

import dev.mochiplay.applemusic.subtitles.Track
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

data class InterleavedMuxOptions(
    val interleaveWindow: Duration = 500.milliseconds,
    val majorBrand: String = "mp42",
    val compatibleBrands: List<String> = emptyList(),
    val headPadding: Int = 0,
    val forceCo64: Boolean = false,
    val onProgress: ((written: Int, total: Int) -> Unit)? = null,
    val subtitles: List<Track> = emptyList(),
)

data class InterleavedTrackSummary(
    val trackId: Int, val codec: String, val timescale: Long, val duration: Long,
    val sampleCount: Int, val chunkCount: Int, val usesCo64: Boolean,
    val hasCtts: Boolean, val hasStss: Boolean, val hasElst: Boolean,
)

data class InterleavedMuxResult(
    val bytes: ByteArray,
    val video: InterleavedTrackSummary,
    val audio: InterleavedTrackSummary,
    val subtitles: List<InterleavedTrackSummary>,
    val moovBytes: Int,
    val mdatBytes: Int,
)

fun muxInterleavedMp4(video: ByteArray, audio: ByteArray, opts: InterleavedMuxOptions = InterleavedMuxOptions()): InterleavedMuxResult {
    val picture = sourceTrack(video, "vide", 1)
    val sound = sourceTrack(audio, "soun", 2)
    val tracks = mutableListOf(picture, sound)
    for (sub in opts.subtitles) {
        val track = subtitleTrack(sub, tracks.size + 1, picture.entry.u16(24), picture.entry.u16(26)) ?: continue
        tracks += track
    }
    val result = muxTracks(tracks, opts)
    val summaries = tracks.map { it.summary(opts.forceCo64) }
    return InterleavedMuxResult(result.bytes, summaries[0], summaries[1], summaries.drop(2), result.moovSize, result.payloadSize)
}

internal class SourceTrack(
    val id: Int,
    val source: ByteArray,
    val movie: IsoBox?,
    val track: IsoBox,
    val samples: List<Mp4Sample>,
) {
    val entry = requireNotNull(track.table().child("stsd")).children().first()
    val scale = requireNotNull(track.path("mdia", "mdhd")).timescale()
    val duration = samples.sumOf { it.duration }
    val chunks = mutableListOf<Chunk>()
    init {
        require(scale > 0 && duration > 0 && samples.isNotEmpty()) { "mp4: empty or untimed track" }
        for (i in 1..samples.lastIndex) {
            require(samples[i].dts == samples[i - 1].dts + samples[i - 1].duration) { "mp4: discontinuous decode timeline" }
        }
    }
    fun summary(wide: Boolean) = InterleavedTrackSummary(id, entry.type, scale, duration, samples.size, chunks.size, wide,
        samples.any { it.compositionOffset != 0L }, samples.any { !it.sync }, track.path("edts", "elst") != null)
}

internal fun sourceTrack(bytes: ByteArray, handler: String, id: Int): SourceTrack {
    val movie = movie(bytes)
    val track = requireNotNull(movie.tracks(handler).firstOrNull()) { "mp4: missing $handler track" }
    return SourceTrack(id, bytes, movie, track, readTrackSamples(bytes, track))
}

internal class Chunk(val track: SourceTrack, val first: Int, val count: Int, val description: Int, val offset: Int)
internal class Muxed(val bytes: ByteArray, val moovSize: Int, val payloadSize: Int)

/** Plan relative chunk offsets once; a second pass updates the fixed-width offset tables only. */
internal fun muxTracks(tracks: List<SourceTrack>, opts: InterleavedMuxOptions, reserve: Int = 0, tail: Boolean = false): Muxed {
    require(opts.headPadding == 0 || opts.headPadding in 8..(64 shl 20))
    val brands = linkedSetOf(opts.majorBrand, "isom", "iso2", "mp41")
    for (track in tracks) if (track.entry.type in videoEntries) brands += track.entry.type
    brands += opts.compatibleBrands
    require(brands.all { it.length == 4 && it.all { c -> c in ' '..'~' } }) { "mp4: invalid brand" }
    val ftyp = box("ftyp", fourCC(opts.majorBrand), be32(0), *brands.map(::fourCC).toTypedArray())
    val window = opts.interleaveWindow.takeIf { it > Duration.ZERO } ?: 500.milliseconds
    val chunks = mutableListOf<Chunk>()
    val next = IntArray(tracks.size)
    var size = 0L
    while (true) {
        var selected = -1
        var earliest = Double.POSITIVE_INFINITY
        for ((i, track) in tracks.withIndex()) {
            val sample = track.samples.getOrNull(next[i]) ?: continue
            val time = (sample.dts - track.samples.first().dts).toDouble() / track.scale
            if (time < earliest) { selected = i; earliest = time }
        }
        if (selected < 0) break
        val track = tracks[selected]
        val first = next[selected]
        val start = track.samples[first]
        val offset = size.asIndex()
        val ticks = (window.inWholeMicroseconds.toDouble() * track.scale / 1_000_000).coerceAtLeast(1.0)
        var last = first
        do {
            size += track.samples[last++].size
            val sample = track.samples.getOrNull(last) ?: break
            if (sample.descriptionIndex != start.descriptionIndex || sample.dts - start.dts >= ticks) break
        } while (true)
        val chunk = Chunk(track, first, last - first, start.descriptionIndex, offset)
        track.chunks += chunk
        chunks += chunk
        next[selected] = last
    }
    val total = size.asIndex()
    val movie = requireNotNull(tracks.first().movie)
    val mvhd = requireNotNull(movie.child("mvhd"))
    val scale = mvhd.timescale()
    require(scale > 0)
    val durations = tracks.map { track -> track.movieDuration(scale) }
    val header = mvhd.withDuration(durations.max()).also { it.put32(it.size - 4, tracks.size + 1) }
    val metadata = movie.children().filter { it.type == "udta" || it.type == "meta" }.map { it.raw() }
    val encoded = tracks.mapIndexed { i, track -> track.encode(scale, durations[i], opts.forceCo64) }
    val moov = box("moov", header, *encoded.toTypedArray(), *metadata.toTypedArray())
    val padding = if (tail) 0 else maxOf(opts.headPadding, (reserve - moov.size).takeIf { it >= 8 } ?: 0)
    val output = ByteArray((ftyp.size.toLong() + moov.size + padding + 8 + total).asIndex())
    val mdat = ftyp.size + if (tail) 0 else moov.size + padding
    val data = mdat + 8
    val finalMovie = patchOffsets(moov) { it + data }
    ftyp.copyInto(output)
    finalMovie.copyInto(output, if (tail) data + total else ftyp.size)
    if (padding != 0) output.freeAt(mdat - padding, padding)
    output.put32(mdat, total + 8)
    fourCC("mdat").copyInto(output, mdat + 4)
    var at = data
    for (chunk in chunks) {
        for (i in chunk.first until chunk.first + chunk.count) {
            val sample = chunk.track.samples[i]
            chunk.track.source.copyInto(output, at, sample.offset, sample.offset + sample.size)
            at += sample.size
        }
        opts.onProgress?.invoke(at - data, total)
    }
    return Muxed(output, moov.size, total)
}

private fun IsoBox.withDuration(value: Long): ByteArray {
    val offset = if (type == "tkhd") 20 else 16
    val p = payload()
    require(value >= 0 && version in 0..1 && p.size >= offset + if (version == 1) 16 else 4)
    if (version == 1) p.put64(offset + 8, value)
    else if (value < 0xffffffffL) p.put32(offset, value.toInt())
    else {
        p[0] = 1
        return box(type, p.copyOfRange(0, 4), be64(u32(4)), be64(u32(8)), p.copyOfRange(12, offset),
            be64(value), p.copyOfRange(offset + 4, p.size))
    }
    return box(type, p)
}

private fun rescale(time: Long, from: Long, to: Long): Long {
    require(time >= 0 && from > 0 && to > 0)
    if (from == to) return time
    val whole = time / from
    val fraction = ((time % from).toDouble() * to / from).roundToLong()
    require(whole <= (Long.MAX_VALUE - fraction) / to) { "mp4: duration overflow" }
    return whole * to + fraction
}

private fun SourceTrack.movieDuration(scale: Long): Long {
    val original = movie?.child("mvhd")?.timescale() ?: scale
    val tkhd = requireNotNull(track.child("tkhd"))
    val ticks = if (tkhd.version == 1) tkhd.i64(28) else tkhd.u32(20)
    return if (track.path("edts", "elst") != null && ticks in 1 until 0xffffffffL)
        rescale(ticks, original, scale) else rescale(duration, this.scale, scale)
}

private fun SourceTrack.encode(movieScale: Long, movieDuration: Long, wide: Boolean): ByteArray {
    val media = requireNotNull(track.child("mdia"))
    val minf = requireNotNull(media.child("minf"))
    val tkhd = requireNotNull(track.child("tkhd")).withDuration(movieDuration)
    tkhd.put32(if (tkhd[8].toInt() == 1) 28 else 20, id)
    val originalScale = movie?.child("mvhd")?.timescale() ?: movieScale
    val edits = track.path("edts", "elst")?.let { list ->
        val step = if (list.version == 1) 20 else 12
        val payload = list.payload()
        repeat(list.count(4, step)) { i ->
            val at = 8 + i * step
            val n = if (list.version == 1) list.i64(at) else list.u32(at)
            val new = if (n == 0L && i == 0) movieDuration else rescale(n, originalScale, movieScale)
            if (list.version == 1) payload.put64(at, new) else {
                require(new <= 0xffffffffL) { "mp4: edit duration too large" }
                payload.put32(at, new.toInt())
            }
        }
        box("edts", box("elst", payload))
    } ?: byteArrayOf()
    val mediaInfo = minf.children().map { if (it.type == "stbl") sampleTable(wide) else it.raw() }
    val mdia = media.children().map {
        when (it.type) {
            "mdhd" -> it.withDuration(duration)
            "minf" -> box("minf", *mediaInfo.toTypedArray())
            else -> it.raw()
        }
    }
    val extra = track.children().filter { it.type == "udta" || it.type == "meta" }.map { it.raw() }
    return box("trak", tkhd, edits, box("mdia", *mdia.toTypedArray()), *extra.toTypedArray())
}

private fun SourceTrack.sampleTable(wide: Boolean): ByteArray {
    val stsd = requireNotNull(track.table().child("stsd"))
    val descriptions = stsd.children().map { entry ->
        if (entry.type != "alac") entry.raw() else normalizeAlacSampleEntry(entry)
    }
    val parts = mutableListOf(box("stsd", be32(0), be32(descriptions.size), *descriptions.toTypedArray()))
    fun runs(type: String, signed: Boolean, value: (Mp4Sample) -> Long) {
        val data = ByteArray(8 * samples.size)
        var count = 0
        var i = 0
        while (i < samples.size) {
            val start = i
            val n = value(samples[i++])
            require(if (signed) n in Int.MIN_VALUE..Int.MAX_VALUE else n in 0..0xffffffffL)
            while (i < samples.size && value(samples[i]) == n) i++
            data.put32(count * 8, i - start)
            data.put32(count * 8 + 4, n.toInt())
            count++
        }
        parts += box(type, be32(if (signed) 1 shl 24 else 0), be32(count), data.copyOf(count * 8))
    }
    runs("stts", false) { it.duration }
    if (samples.any { it.compositionOffset != 0L }) runs("ctts", samples.any { it.compositionOffset < 0 }) { it.compositionOffset }
    if (samples.any { !it.sync }) {
        val indices = ByteArray(samples.count { it.sync } * 4)
        var at = 0
        samples.forEachIndexed { i, sample -> if (sample.sync) { indices.put32(at, i + 1); at += 4 } }
        parts += box("stss", be32(0), be32(at / 4), indices)
    }
    val map = ByteArray(chunks.size * 12)
    var count = 0
    for ((i, chunk) in chunks.withIndex()) {
        if (i > 0 && chunks[i - 1].count == chunk.count && chunks[i - 1].description == chunk.description) continue
        map.put32(count * 12, i + 1)
        map.put32(count * 12 + 4, chunk.count)
        map.put32(count * 12 + 8, chunk.description)
        count++
    }
    parts += box("stsc", be32(0), be32(count), map.copyOf(count * 12))
    val sizes = ByteArray(samples.size * 4)
    samples.forEachIndexed { i, sample -> sizes.put32(i * 4, sample.size) }
    parts += box("stsz", ByteArray(8), be32(samples.size), sizes)
    val offsets = ByteArray(chunks.size * if (wide) 8 else 4)
    chunks.forEachIndexed { i, chunk -> if (wide) offsets.put64(8 * i, chunk.offset.toLong()) else offsets.put32(4 * i, chunk.offset) }
    parts += box(if (wide) "co64" else "stco", be32(0), be32(chunks.size), offsets)
    return box("stbl", *parts.toTypedArray())
}
