package dev.mochiplay.applemusic.mp4

const val MIN_MP4_FREE_BOX_BYTES = 8

data class MetadataSlot(
    val udta: Int = 0,
    val udtaEnd: Int = 0,
    val meta: Int = 0,
    val children: Int = 0,
    val metaEnd: Int = 0,
    val ilst: Int = 0,
    val ilstEnd: Int = 0,
    val udtaTrailingNull: Boolean = false,
)

private fun readU32(data: ByteArray, offset: Int): Long =
    (((data[offset].toInt() and 0xFF) shl 24) or
        ((data[offset + 1].toInt() and 0xFF) shl 16) or
        ((data[offset + 2].toInt() and 0xFF) shl 8) or
        (data[offset + 3].toInt() and 0xFF)).toLong() and 0xFFFF_FFFFL

private fun writeU32(data: ByteArray, offset: Int, value: Int) {
    data[offset] = ((value ushr 24) and 0xFF).toByte()
    data[offset + 1] = ((value ushr 16) and 0xFF).toByte()
    data[offset + 2] = ((value ushr 8) and 0xFF).toByte()
    data[offset + 3] = (value and 0xFF).toByte()
}

private fun boxType(data: ByteArray, offset: Int): String =
    data.copyOfRange(offset + 4, offset + 8).decodeToString()

/** Locates the movie-level `udta/meta/ilst` slot inside a `moov` box. */
fun findMetadataSlot(moov: ByteArray): MetadataSlot {
    if (moov.size < 8) return MetadataSlot()
    var start = 8
    var end = moov.size
    var udta = 0; var udtaEnd = 0
    var meta = 0; var children = 0; var metaEnd = 0
    var ilst = 0; var ilstEnd = 0
    var trailingNull = false

    fun findChild(from: Int, to: Int, target: String, allowTrailingNull: Boolean): Pair<Int, Int>? {
        var pos = from
        while (pos + 8 <= to) {
            val size = readU32(moov, pos)
            val boxEnd = if (size == 0L) to else {
                if (size < 8L || pos + size > to) return null
                (pos + size).toInt()
            }
            if (boxType(moov, pos) == target) return pos to boxEnd
            if (allowTrailingNull && boxEnd + 4 <= to && readU32(moov, boxEnd) == 0L) {
                trailingNull = true
                pos = boxEnd + 4
            } else {
                pos = boxEnd
            }
        }
        return null
    }

    val u = findChild(start, end, "udta", false) ?: return MetadataSlot()
    udta = u.first; udtaEnd = u.second
    start = udta + 8; end = udtaEnd

    val m = findChild(start, end, "meta", true) ?: return MetadataSlot(udta, udtaEnd, udtaTrailingNull = trailingNull)
    meta = m.first; metaEnd = m.second
    start = meta + 8; end = metaEnd
    val isQuickTimeMeta = start + 8 <= end && boxType(moov, start) == "hdlr"
    if (!isQuickTimeMeta) start += 4
    if (start > end) return MetadataSlot(udta, udtaEnd, meta, end, metaEnd, udtaTrailingNull = trailingNull)
    children = start

    val il = findChild(children, metaEnd, "ilst", false)
    if (il != null) {
        ilst = il.first; ilstEnd = il.second
    }
    return MetadataSlot(udta, udtaEnd, meta, children, metaEnd, ilst, ilstEnd, trailingNull)
}

/** Builds an ISO/IEC 14496-12 `free` padding box of exact [size] bytes (>= 8). */
fun buildFreeBox(size: Int): ByteArray {
    require(size >= MIN_MP4_FREE_BOX_BYTES) { "free box size must be >= $MIN_MP4_FREE_BOX_BYTES" }
    return ByteArray(size).also {
        writeU32(it, 0, size)
        it[4] = 'f'.code.toByte()
        it[5] = 'r'.code.toByte()
        it[6] = 'e'.code.toByte()
        it[7] = 'e'.code.toByte()
    }
}

/** Inserts or compacts a `free` padding slot inside `moov` without shifting `mdat`. */
fun ensureMoovPadding(moov: ByteArray, paddingBytes: Int): ByteArray {
    require(paddingBytes >= MIN_MP4_FREE_BOX_BYTES) { "padding must be >= $MIN_MP4_FREE_BOX_BYTES bytes" }
    val slot = findMetadataSlot(moov)
    val freeBox = buildFreeBox(paddingBytes)
    if (slot.ilst == 0) {
        val out = ByteArray(moov.size + freeBox.size)
        moov.copyInto(out)
        freeBox.copyInto(out, moov.size)
        writeU32(out, 0, out.size)
        return out
    }
    val out = ByteArray(moov.size + freeBox.size)
    moov.copyInto(out, 0, 0, slot.ilstEnd)
    freeBox.copyInto(out, slot.ilstEnd)
    moov.copyInto(out, slot.ilstEnd + freeBox.size, slot.ilstEnd, moov.size)
    writeU32(out, 0, out.size)
    writeU32(out, slot.udta, (slot.udtaEnd - slot.udta) + freeBox.size)
    writeU32(out, slot.meta, (slot.metaEnd - slot.meta) + freeBox.size)
    writeU32(out, slot.ilst, slot.ilstEnd - slot.ilst)
    return out
}
