package dev.mochiplay.applemusic.mp4

/** A bounded view into an ISO BMFF file. Offsets are absolute; field accessors are payload-relative. */
class IsoBox internal constructor(
    val bytes: ByteArray,
    val type: String,
    val start: Int,
    val payloadStart: Int,
    val end: Int,
    private val parent: String?,
) {
    val size: Int get() = end - start
    val payloadSize: Int get() = end - payloadStart
    val version: Int get() = u8(0)
    val flags: Int get() = i32(0) and 0xffffff

    fun raw(): ByteArray = bytes.copyOfRange(start, end)
    fun payload(): ByteArray = bytes.copyOfRange(payloadStart, end)

    private fun field(offset: Int, count: Int): Int {
        require(offset >= 0 && offset <= payloadSize - count) { "mp4: truncated $type at +$offset" }
        return payloadStart + offset
    }
    internal fun u8(offset: Int) = bytes[field(offset, 1)].toInt() and 255
    internal fun u16(offset: Int) = (u8(offset) shl 8) or u8(offset + 1)
    internal fun i32(offset: Int) = bytes.intAt(field(offset, 4))
    internal fun u32(offset: Int) = i32(offset).toLong() and 0xffffffffL
    internal fun i64(offset: Int) = (i32(offset).toLong() shl 32) or u32(offset + 4)
    internal fun fourCC(offset: Int) = bytes.codeAt(field(offset, 4))
    internal fun count(offset: Int, stride: Int): Int {
        val count = i32(offset)
        require(count in 0..((payloadSize - offset - 4) / stride)) { "mp4: invalid $type table size" }
        return count
    }

    private fun prefix(): Int? = when {
        parent == "ilst" -> 0
        type in containers -> 0
        type == "meta" -> if (payloadSize >= 8 && fourCC(4) == "hdlr") 0 else 4
        type == "stsd" || type == "dref" -> 8
        type in audioEntries && parent == "stsd" -> when (u16(8)) {
            0 -> 28
            1 -> 44
            2 -> 64
            else -> null
        }
        type in videoEntries && parent == "stsd" -> 78
        type == "wvtt" -> 8
        else -> null
    }

    fun children(): List<IsoBox> {
        val skip = prefix() ?: return emptyList()
        val result = scanBoxes(bytes, field(skip, 0), end, type).toList()
        if (type == "stsd" || type == "dref") require(result.size == i32(4)) { "mp4: wrong $type entry count" }
        return result
    }

    fun child(type: String): IsoBox? = children().firstOrNull { it.type == type }
    fun path(vararg types: String): IsoBox? {
        var node = this
        for (name in types) node = node.child(name) ?: return null
        return node
    }

    fun walk(): Sequence<IsoBox> = sequence {
        val stack = ArrayDeque<Pair<IsoBox, Int>>()
        stack.addLast(this@IsoBox to 0)
        while (stack.isNotEmpty()) {
            val (node, depth) = stack.removeLast()
            require(depth < 96) { "mp4: too many nested boxes" }
            yield(node)
            // ilst values may be opaque legacy atoms rather than data containers.
            if (node.parent != "ilst") for (child in node.children().asReversed()) stack.addLast(child to depth + 1)
        }
    }
}

private val containers = setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "dinf", "mvex", "moof", "traf",
    "mfra", "udta", "ilst", "----", "ludt", "wave", "vttc", "tref", "meco", "strk", "strd", "iprp", "ipco")
internal val audioEntries = setOf("mp4a", "alac", "ac-3", "ec-3", "ac-4", "Opus", "fLaC", "lpcm", "sowt", "twos", "samr", "sawb")
internal val videoEntries = setOf("avc1", "avc3", "hvc1", "hev1", "dvh1", "dvhe", "av01", "vp09", "mp4v")
private val protectedBoxes = setOf("enca", "encv", "encs", "enct", "drms", "drmi", "sinf", "pssh", "senc", "tenc")

/** Reject protected presentations before media extraction or rewriting. */
fun requireClearMedia(boxes: List<IsoBox>) {
    for (root in boxes) for (node in root.walk()) {
        require(node.type !in protectedBoxes) { "mp4: protected media is unsupported" }
    }
}

private fun ByteArray.intAt(at: Int): Int = (this[at].toInt() shl 24) or ((this[at + 1].toInt() and 255) shl 16) or
    ((this[at + 2].toInt() and 255) shl 8) or (this[at + 3].toInt() and 255)

private fun ByteArray.codeAt(at: Int) = CharArray(4) { (this[at + it].toInt() and 255).toChar() }.concatToString()

internal fun scanBoxes(bytes: ByteArray, start: Int = 0, end: Int = bytes.size, parent: String? = null): Sequence<IsoBox> = sequence {
    require(start >= 0 && end in start..bytes.size) { "mp4: invalid box bounds" }
    var at = start
    while (at < end) {
        val remaining = end - at
        if (parent == "udta" && remaining == 4 && bytes.intAt(at) == 0) break
        require(remaining >= 8) { "mp4: incomplete box header at $at" }
        val type = bytes.codeAt(at + 4)
        var header = 8
        val size = when (val word = bytes.intAt(at)) {
            0 -> remaining
            1 -> {
                require(remaining >= 16 && bytes.intAt(at + 8) == 0) { "mp4: invalid extended $type size" }
                header += 8
                bytes.intAt(at + 12)
            }
            else -> word
        }
        if (type == "uuid") header += 16
        require(size in header..remaining) { "mp4: invalid $type box at $at ($size bytes)" }
        yield(IsoBox(bytes, type, at, at + header, at + size, parent))
        at += size
    }
}

fun readBoxes(bytes: ByteArray, start: Int = 0, end: Int = bytes.size): List<IsoBox> = scanBoxes(bytes, start, end).toList()

internal fun ByteArray.put32(at: Int, value: Int) {
    for (i in 0..3) this[at + i] = (value ushr (24 - i * 8)).toByte()
}
internal fun ByteArray.put64(at: Int, value: Long) {
    put32(at, (value ushr 32).toInt())
    put32(at + 4, value.toInt())
}
internal fun be32(value: Int): ByteArray = ByteArray(4).also { it.put32(0, value) }
internal fun be64(value: Long): ByteArray = ByteArray(8).also { it.put64(0, value) }
internal fun fourCC(type: String): ByteArray {
    require(type.length == 4 && type.all { it.code < 256 }) { "mp4: invalid fourCC $type" }
    return ByteArray(4) { type[it].code.toByte() }
}
internal fun Long.asIndex(): Int {
    require(this in 0..Int.MAX_VALUE.toLong()) { "mp4: value exceeds addressable range: $this" }
    return toInt()
}
internal fun joinBytes(parts: List<ByteArray>): ByteArray {
    val out = ByteArray(parts.sumOf { it.size.toLong() }.asIndex())
    var at = 0
    for (part in parts) {
        part.copyInto(out, at)
        at += part.size
    }
    return out
}
fun box(type: String, vararg payload: ByteArray): ByteArray {
    val size = (8 + payload.sumOf { it.size.toLong() }).asIndex()
    return joinBytes(listOf(be32(size), fourCC(type)) + payload)
}

/** Remap offsets for a layout change without altering the input or unrecognized payloads. */
fun patchOffsets(bytes: ByteArray, relocate: (Long) -> Long): ByteArray {
    val boxes = readBoxes(bytes)
    requireClearMedia(boxes)
    val out = bytes.copyOf()
    for (root in boxes) {
        if (root.type == "moov") for (track in root.children().filter { it.type == "trak" }) {
            val table = track.path("mdia", "minf", "stbl") ?: continue
            for (chunk in table.children().filter { it.type == "stco" || it.type == "co64" }) {
                val step = if (chunk.type == "co64") 8 else 4
                repeat(chunk.count(4, step)) { i ->
                    val at = 8 + i * step
                    val old = if (step == 8) chunk.i64(at) else chunk.u32(at)
                    require(old >= 0)
                    val new = relocate(old)
                    require(new >= 0 && (step == 8 || new <= 0xffffffffL)) { "mp4: chunk offset overflow" }
                    if (step == 8) out.put64(chunk.payloadStart + at, new) else out.put32(chunk.payloadStart + at, new.toInt())
                }
            }
        }
        if (root.type != "moof") continue
        for ((index, traf) in root.children().filter { it.type == "traf" }.withIndex()) {
            val tfhd = requireNotNull(traf.child("tfhd")) { "mp4: missing tfhd" }
            val absolute = tfhd.flags and 1 != 0
            require(absolute || index == 0 || tfhd.flags and 0x020000 != 0) { "mp4: ambiguous implicit base offset" }
            val oldBase = if (absolute) tfhd.i64(8) else root.start.toLong()
            require(oldBase >= 0)
            val newBase = relocate(oldBase)
            require(newBase >= 0)
            if (absolute) out.put64(tfhd.payloadStart + 8, newBase)
            for (run in traf.children().filter { it.type == "trun" && it.flags and 1 != 0 }) {
                val target = oldBase + run.i32(8)
                require(target >= 0)
                val moved = relocate(target)
                require(moved >= 0 && moved - newBase in Int.MIN_VALUE..Int.MAX_VALUE) { "mp4: trun offset overflow" }
                out.put32(run.payloadStart + 8, (moved - newBase).toInt())
            }
        }
    }
    return out
}
