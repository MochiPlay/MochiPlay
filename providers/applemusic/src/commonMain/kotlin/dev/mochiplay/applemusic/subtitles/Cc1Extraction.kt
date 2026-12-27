package dev.mochiplay.applemusic.subtitles

/** Extract the Field 1 pairs carried by length-prefixed AVC or HEVC NAL units. */
fun extractCc1FromSample(sample: ByteArray, nalLenSize: Int, isHevc: Boolean): List<Pair<Int, Int>> =
    buildList { scanVideo(sample, 0, sample.size, nalLenSize, isHevc) { a, b -> add(a to b) } }

/** The NAL header must be present; omit the length prefix or Annex B start code. */
fun extractCc1FromNalUnit(nal: ByteArray, isHevc: Boolean): List<Pair<Int, Int>> =
    buildList { scanNal(nal, 0, nal.size, isHevc) { a, b -> add(a to b) } }

fun extractCc1FromClcpSample(sample: ByteArray): List<Pair<Int, Int>> =
    buildList { scanClcp(sample, 0, sample.size) { a, b -> add(a to b) } }

private fun ByteArray.u8(at: Int) = this[at].toInt() and 255

private fun ByteArray.lengthAt(at: Int, width: Int): Int {
    var length = 0
    for (p in at until at + width) length = (length shl 8) or u8(p)
    return length
}

private fun ByteArray.readPair(at: Int, emit: (Int, Int) -> Unit) {
    val a = u8(at) and 0x7f
    val b = u8(at + 1) and 0x7f
    if (a != 0 || b != 0) emit(a, b)
}

internal fun scanClcp(bytes: ByteArray, start: Int, end: Int, emit: (Int, Int) -> Unit) {
    var pos = start
    while (pos <= end - 8) {
        val size = bytes.lengthAt(pos, 4)
        if (size !in 8..(end - pos)) break
        // cdat carries Field 1. cdt2 contains Field 2 and must not enter the CC1 decoder.
        if (bytes.lengthAt(pos + 4, 4) == 0x63646174) {
            for (p in pos + 8 until pos + size - 1 step 2) bytes.readPair(p, emit)
        }
        pos += size
    }
}

internal fun scanVideo(
    bytes: ByteArray,
    start: Int,
    end: Int,
    nalLenSize: Int,
    isHevc: Boolean,
    emit: (Int, Int) -> Unit,
) {
    val width = if (nalLenSize in 1..4) nalLenSize else 4
    var pos = start
    while (pos <= end - width) {
        val size = bytes.lengthAt(pos, width)
        pos += width
        if (size <= 0 || size > end - pos) break
        scanNal(bytes, pos, pos + size, isHevc, emit)
        pos += size
    }
}

private fun scanNal(bytes: ByteArray, start: Int, end: Int, isHevc: Boolean, emit: (Int, Int) -> Unit) {
    if (end - start < 3) return
    val header = bytes.u8(start)
    if (isHevc) {
        if ((header shr 1) and 0x3f !in 39..40) return // Prefix/suffix SEI
    } else if (header and 0x1f != 6) return

    // Remove emulation-prevention bytes before interpreting SEI message lengths.
    val body = start + if (isHevc) 2 else 1
    val rbsp = ByteArray(end - body)
    var count = 0
    var zeros = 0
    for (i in body until end) {
        val value = bytes.u8(i)
        if (zeros >= 2 && value == 3) {
            zeros = 0
            continue
        }
        rbsp[count++] = bytes[i]
        zeros = if (value == 0) zeros + 1 else 0
    }
    var pos = 0
    fun readField(): Long {
        var value = 0L
        while (pos < count) {
            val part = rbsp.u8(pos++)
            value += part
            if (part != 255) return value
        }
        return -1
    }
    while (pos < count - 1) {
        val type = readField()
        val length = readField()
        if (length < 0 || length > count - pos) break
        val next = pos + length.toInt()
        if (type == 4L) scanT35(rbsp, pos, next, emit)
        pos = next
    }
}

private fun scanT35(data: ByteArray, start: Int, end: Int, emit: (Int, Int) -> Unit) {
    // Registered ATSC A/53 data: USA, provider 0x0031, GA94, type 3.
    if (end - start < 10 || data.u8(start) != 0xb5 || data.lengthAt(start + 1, 2) != 0x31 ||
        data.lengthAt(start + 3, 4) != 0x47413934 || data.u8(start + 7) != 3
    ) return
    val flags = data.u8(start + 8)
    if (flags and 0x40 == 0) return
    val count = minOf(flags and 0x1f, (end - start - 10) / 3)
    repeat(count) { i ->
        val at = start + 10 + 3 * i
        if (data.u8(at) and 7 == 4) data.readPair(at + 1, emit)
    }
}
