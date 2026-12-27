package dev.mochiplay.applemusic.mp4

/** All times use the source track's mdhd timescale. Description indices are one-based. */
data class Mp4Sample(
    val offset: Int,
    val size: Int,
    val dts: Long,
    val duration: Long,
    val compositionOffset: Long = 0,
    val sync: Boolean = true,
    val descriptionIndex: Int = 1,
)

internal fun IsoBox.table() = requireNotNull(path("mdia", "minf", "stbl")) { "mp4: missing sample table" }
internal fun IsoBox.trackId(): Int {
    val tkhd = requireNotNull(child("tkhd")) { "mp4: missing tkhd" }
    return tkhd.i32(if (tkhd.version == 1) 20 else 12)
}
internal fun IsoBox.tracks(handler: String) = children().filter { track ->
    if (track.type != "trak") return@filter false
    val kind = track.path("mdia", "hdlr")?.fourCC(8)
    kind == handler || (kind == null && handler == "soun" &&
        track.path("mdia", "minf", "stbl", "stsd")?.children()?.firstOrNull()?.type in audioEntries)
}

fun readAudioSamples(bytes: ByteArray, trackIndex: Int = 0): Sequence<ByteArray> {
    val track = scanBoxes(bytes).firstOrNull { it.type == "moov" }?.tracks("soun")?.getOrNull(trackIndex)
    requireNotNull(track) { "mp4: no audio track $trackIndex" }
    return readTrackSamples(bytes, track).asSequence().map { bytes.copyOfRange(it.offset, it.offset + it.size) }
}

/** Accepts a self-contained movie or an independent fragment and the matching init segment's trak. */
fun readTrackSamples(bytes: ByteArray, track: IsoBox): List<Mp4Sample> {
    require(track.type == "trak")
    val roots = readBoxes(bytes)
    requireClearMedia(roots)
    val init = if (track.bytes === bytes) roots else readBoxes(track.bytes).also(::requireClearMedia)
    val mdats = roots.filter { it.type == "mdat" }
    val out = mutableListOf<Mp4Sample>()
    val table = track.table()
    val descriptions = requireNotNull(table.child("stsd")).children().size
    if (track.bytes === bytes) table.readProgressive(out, bytes.size)
    if (roots.any { it.type == "moof" }) {
        val defaults = init.firstOrNull { it.type == "moov" }?.child("mvex")?.children().orEmpty()
            .filter { it.type == "trex" }.associateBy { it.i32(4) }
        val id = track.trackId()
        for (moof in roots.filter { it.type == "moof" }) moof.appendRuns(out, defaults, id)
    }
    var index = 0
    for (sample in out) {
        require(sample.descriptionIndex in 1..descriptions) { "mp4: invalid sample description index" }
        while (index > 0 && sample.offset < mdats[index].payloadStart) index--
        while (index < mdats.size && sample.offset >= mdats[index].end) index++
        require(index < mdats.size && sample.offset >= mdats[index].payloadStart &&
            sample.size <= mdats[index].end - sample.offset) { "mp4: sample outside mdat" }
    }
    return out
}

private const val MAX_SAMPLES = 4_000_000

internal class SizeTable(private val box: IsoBox) {
    val count = box.i32(8)
    private val uniform = if (box.type == "stsz") box.i32(4) else 0
    private val bits = if (box.type == "stsz") 32 else box.u8(7)
    init {
        require(count >= 0 && uniform >= 0 && bits in setOf(4, 8, 16, 32)) { "mp4: invalid sample size table" }
        require(uniform > 0 || count.toLong() * bits <= (box.payloadSize - 12) * 8L) { "mp4: short sample size table" }
    }
    operator fun get(i: Int): Int = when {
        uniform != 0 -> uniform
        bits == 4 -> (box.u8(12 + i / 2) ushr (if (i % 2 == 0) 4 else 0)) and 15
        bits == 8 -> box.u8(12 + i)
        bits == 16 -> box.u16(12 + i * 2)
        else -> box.u32(12 + i * 4).asIndex()
    }
    fun totalBytes(): Long = if (uniform > 0) count.toLong() * uniform else (0 until count).sumOf { get(it).toLong() }
}

private class Runs(private val table: IsoBox) {
    private val count = table.count(4, 8)
    private var i = 0
    private var left = 0
    private var value = 0L
    fun next(): Long {
        if (left == 0) {
            require(i < count) { "mp4: too few ${table.type} entries" }
            left = table.i32(8 + i * 8)
            require(left > 0) { "mp4: invalid run length" }
            val at = 12 + i * 8
            value = if (table.type == "ctts" && table.version == 1) table.i32(at).toLong() else table.u32(at)
            i++
        }
        left--
        return value
    }
    fun finish() = require(i == count && left == 0) { "mp4: too many ${table.type} entries" }
}

private fun IsoBox.readProgressive(out: MutableList<Mp4Sample>, fileSize: Int) {
    val sizes = SizeTable(child("stsz") ?: child("stz2") ?: return)
    if (sizes.count == 0) return
    require(sizes.count <= MAX_SAMPLES && sizes.totalBytes() <= fileSize) { "mp4: excessive sample count or bytes" }
    val times = Runs(requireNotNull(child("stts")))
    val composition = child("ctts")?.let(::Runs)
    val sync = child("stss")
    val keyCount = sync?.count(4, 4) ?: 0
    var keyIndex = 0
    val offsets = requireNotNull(child("co64") ?: child("stco"))
    val step = if (offsets.type == "co64") 8 else 4
    val chunks = offsets.count(4, step)
    val mapping = requireNotNull(child("stsc"))
    val entries = mapping.count(4, 12)
    require(entries in 1..chunks && mapping.i32(8) == 1)
    var map = 0
    var dts = 0L
    for (chunk in 0 until chunks) {
        if (map + 1 < entries && mapping.i32(20 + map * 12) == chunk + 1) map++
        val n = mapping.i32(12 + map * 12)
        val description = mapping.i32(16 + map * 12)
        require(n in 1..(sizes.count - out.size)) { "mp4: invalid samples per chunk" }
        val at = 8 + chunk * step
        var offset = (if (step == 8) offsets.i64(at) else offsets.u32(at)).asIndex()
        repeat(n) {
            val i = out.size
            val isSync = sync == null || keyIndex < keyCount && sync.i32(8 + keyIndex * 4) == i + 1
            if (isSync && sync != null) keyIndex++
            val duration = times.next()
            val size = sizes[i]
            require(offset <= fileSize - size) { "mp4: truncated sample" }
            out += Mp4Sample(offset, size, dts, duration, composition?.next() ?: 0, isSync, description)
            offset += size
            dts += duration
        }
    }
    require(out.size == sizes.count && map + 1 == entries && keyIndex == keyCount) { "mp4: inconsistent sample table" }
    times.finish()
    composition?.finish()
}

private fun IsoBox.appendRuns(out: MutableList<Mp4Sample>, defaults: Map<Int, IsoBox>, id: Int) {
    var implicitBase = start.toLong()
    for (traf in children().filter { it.type == "traf" }) {
        val header = requireNotNull(traf.child("tfhd"))
        val track = header.i32(4)
        val trex = defaults[track]
        val flags = header.flags
        var pos = 8
        val base = when {
            flags and 1 != 0 -> header.i64(pos).also { pos += 8 }
            flags and 0x020000 != 0 -> start.toLong()
            else -> implicitBase
        }
        require(base in 0..bytes.size.toLong())
        fun default(mask: Int, at: Int, fallback: Int = 0): Int = if (flags and mask != 0)
            header.i32(pos).also { pos += 4 } else trex?.i32(at) ?: fallback
        val description = default(2, 8, 1)
        val duration = default(8, 12)
        val size = default(16, 16)
        val sampleFlags = default(32, 20)
        var offset = base
        var dts = traf.child("tfdt")?.let { if (it.version == 1) it.i64(4) else it.u32(4) }
            ?: out.lastOrNull()?.let { it.dts + it.duration } ?: 0
        require(dts >= 0)
        for (run in traf.children().filter { it.type == "trun" }) {
            var cursor = 8
            fun word(): Int = run.i32(cursor).also { cursor += 4 }
            val mask = run.flags
            val count = run.i32(4)
            require(count in 0..MAX_SAMPLES && (track != id || count <= MAX_SAMPLES - out.size))
            if (mask and 1 != 0) offset = base + word()
            val first = if (mask and 4 != 0) word() else sampleFlags
            val stride = (mask and 0xf00).countOneBits() * 4
            require(count.toLong() * stride <= run.payloadSize - cursor) { "mp4: short trun" }
            repeat(count) { i ->
                val dur = (if (mask and 0x100 != 0) word() else duration).toLong() and 0xffffffffL
                val n = if (mask and 0x200 != 0) word() else size
                val opts = if (mask and 0x400 != 0) word() else if (i == 0) first else sampleFlags
                val composition = if (mask and 0x800 != 0) word().toLong() else 0L
                require(n >= 0 && offset in 0..(bytes.size - n).toLong() && dur <= Long.MAX_VALUE - dts) { "mp4: invalid run" }
                if (track == id) out += Mp4Sample(offset.toInt(), n, dts, dur,
                    if (run.version == 1) composition else composition and 0xffffffffL, opts and 0x10000 == 0, description)
                offset += n
                dts += dur
            }
        }
        implicitBase = offset
    }
}
