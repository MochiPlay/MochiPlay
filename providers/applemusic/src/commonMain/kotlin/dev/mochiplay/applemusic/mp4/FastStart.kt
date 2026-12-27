package dev.mochiplay.applemusic.mp4

enum class FaststartState { COMPLIANT, NEEDS_MIGRATION, UNSUPPORTED }

data class FaststartStatus(
    val state: FaststartState,
    val reason: String,
    val fileSize: Int,
    val mdatSize: Long,
)

private fun List<IsoBox>.checkedMovie(): IsoBox {
    requireClearMedia(this)
    require(none { it.type in setOf("moof", "mfra", "sidx") }) { "mp4: fragmented or indexed media layout" }
    require(any { it.type == "mdat" }) { "mp4: no mdat" }
    return requireNotNull(singleOrNull { it.type == "moov" }) { "mp4: expected one moov" }
}

fun probeFaststart(bytes: ByteArray): FaststartStatus = try {
    val roots = readBoxes(bytes)
    val moov = roots.checkedMovie()
    val media = roots.filter { it.type == "mdat" }
    val state = if (moov.start < media.first().start) FaststartState.COMPLIANT else FaststartState.NEEDS_MIGRATION
    FaststartStatus(state, "", bytes.size, media.sumOf { it.payloadSize.toLong() })
} catch (e: IllegalArgumentException) {
    FaststartStatus(FaststartState.UNSUPPORTED, e.message.orEmpty(), bytes.size, 0)
}

/** Move the movie header before media data, adjusting each chunk relative to its own mdat. */
fun migrateToFaststart(bytes: ByteArray): ByteArray {
    val roots = readBoxes(bytes)
    val moov = roots.checkedMovie()
    val first = roots.first { it.type == "mdat" }
    if (moov.start < first.start) return bytes
    val head = moov.raw()
    if (head.take(4).all { it == 0.toByte() }) head.put32(0, head.size)
    val patched = patchOffsets(head) { offset ->
        require(roots.any { it.type == "mdat" && offset >= it.payloadStart && offset < it.end }) { "mp4: invalid chunk offset" }
        if (offset < moov.start) offset + moov.size else offset
    }
    val out = ByteArray(bytes.size)
    bytes.copyInto(out, 0, 0, first.start)
    patched.copyInto(out, first.start)
    bytes.copyInto(out, first.start + moov.size, first.start, moov.start)
    bytes.copyInto(out, moov.end, moov.end)
    return out
}

/**
 * Preserve all media offsets. Prefer existing metadata padding and adjacent free/skip slots.
 * If the header outgrows its slot, replace the old moov with free and append the new moov.
 */
fun writeTags(bytes: ByteArray, tags: TrackTags, opts: TagWriteOptions = TagWriteOptions()): ByteArray {
    val roots = readBoxes(bytes)
    val moov = roots.checkedMovie()
    val compact = replaceMoovMetaCompact(moov.raw(), tags, opts)
    val index = roots.indexOf(moov)
    var left = index
    var right = index
    fun spare(node: IsoBox) = node.type == "free" || node.type == "skip"
    while (left > 0 && spare(roots[left - 1])) left--
    while (right < roots.lastIndex && spare(roots[right + 1])) right++
    val start = roots[left].start
    val end = roots[right].end
    if (end == bytes.size) return bytes.copyOf((start.toLong() + compact.size).asIndex()).also { compact.copyInto(it, start) }
    val remain = end - start - compact.size
    if (remain == 0 || remain >= 8 && (opts.maxFreePaddingBytes <= 0 || remain <= opts.maxFreePaddingBytes)) {
        val out = bytes.copyOf()
        compact.copyInto(out, start)
        if (remain > 0) out.freeAt(start + compact.size, remain)
        return out
    }
    val out = bytes.copyOf((bytes.size.toLong() + compact.size).asIndex())
    out.freeAt(start, end - start)
    val tail = roots.last()
    if ((0..3).all { out[tail.start + it] == 0.toByte() }) out.put32(tail.start, tail.size)
    compact.copyInto(out, bytes.size)
    return out
}

internal fun ByteArray.freeAt(start: Int, size: Int) {
    require(size >= 8 && start >= 0 && start <= this.size - size)
    put32(start, size)
    fourCC("free").copyInto(this, start + 4)
    fill(0, start + 8, start + size)
}
