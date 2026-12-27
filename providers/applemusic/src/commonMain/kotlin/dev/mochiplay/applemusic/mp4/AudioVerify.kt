package dev.mochiplay.applemusic.mp4

private val ac3BitRates = intArrayOf(32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 448, 512, 576, 640)

// ETSI TS 102 366 table 4.13. Only 44.1 kHz uses the low bit to alternate word counts.
private fun ac3FrameWords(header: Int, offset: Int): Int {
    val code = header and 63
    require(code < 38) { "Invalid AC-3 frmsizecod $code at offset $offset" }
    val rate = ac3BitRates[code ushr 1]
    return when (val fscod = header ushr 6) {
        0 -> 2 * rate
        1 -> 320 * rate / 147 + (code and 1)
        2 -> 3 * rate
        else -> throw IllegalArgumentException("Invalid AC-3 fscod $fscod at offset $offset")
    }
}

/** Check the length and CRCs of every AC-3 or E-AC-3 syncframe in an access unit. */
fun verifyDolbyPacket(packet: ByteArray) = verifyDolbyPacket(packet, 0, packet.size, allowEac3 = true)

private fun verifyDolbyPacket(packet: ByteArray, start: Int, end: Int, allowEac3: Boolean) {
    require(end - start >= 8) { "Dolby packet too short (${end - start} bytes)" }
    var offset = start
    while (offset < end) {
        val remaining = end - offset
        require(remaining >= 8) { "Truncated syncframe at offset $offset" }
        require(packet[offset].toInt() == 0x0b && packet[offset + 1].toInt() == 0x77) {
            "Missing 0x0B77 syncword at offset $offset"
        }
        val bsid = (packet[offset + 5].toInt() and 255) ushr 3
        val ac3 = bsid <= 10
        val words = if (ac3) {
            ac3FrameWords(packet[offset + 4].toInt() and 255, offset)
        } else {
            require(allowEac3 && bsid in 11..16) { "Invalid Dolby bsid $bsid at offset $offset" }
            val size = ((packet[offset + 2].toInt() and 7) shl 8) or (packet[offset + 3].toInt() and 255)
            size + 1
        }
        val size = words * 2
        require(size in 8..remaining) { "Syncframe at offset $offset declares $size bytes, $remaining remain" }
        // AC-3 splits the checksum at 5/8 of the frame, rounded down to a whole word.
        val split = if (ac3) offset + (5 * words / 8) * 2 else offset + 2
        if (ac3) require(ac3Crc16(packet, offset + 2, split) == 0) { "AC-3 crc1 mismatch at offset $offset" }
        require(ac3Crc16(packet, split, offset + size) == 0) { "Dolby crc2 mismatch at offset $offset" }
        offset += size
    }
}

fun plausibleDolby(sample: ByteArray): Boolean = try {
    verifyDolbyPacket(sample)
    true
} catch (_: IllegalArgumentException) {
    false
}

data class AacAudioConfig(val isAac: Boolean = false, val objectType: Int = 0, val channelConfig: Int = 0)

private class AacBits(private val data: ByteArray, private val start: Int, end: Int) {
    private val length = (end - start) * 8L
    private var position = 0
    val remaining: Long get() = length - position

    fun skip(count: Int) {
        require(count <= remaining) { "Truncated AAC block at bit $position (need $count bits)" }
        position += count
    }

    fun read(count: Int): Int {
        val first = position
        skip(count)
        var result = 0
        for (i in first until position) {
            val bit = (data[start + (i ushr 3)].toInt() ushr (7 - (i and 7))) and 1
            result = (result shl 1) or bit
        }
        return result
    }

    fun align() = skip(-position and 7)

    fun verifyIcsInfo() {
        require(read(1) == 0) { "Non-zero ics_reserved_bit" }
        val sequence = read(2)
        skip(1) // window_shape
        if (sequence == 2) {
            skip(4 + 7) // short-window max_sfb and scale_factor_grouping
        } else {
            val maxSfb = read(6)
            require(maxSfb <= 51) { "Invalid AAC max_sfb $maxSfb" }
            skip(1) // predictor_data_present
        }
    }
}

/** Validate leading AAC metadata and the first raw_data_block audio header, not the coded spectrum. */
fun verifyAacPacket(packet: ByteArray, cfg: AacAudioConfig = AacAudioConfig()) =
    verifyAacPacket(AacBits(packet, 0, packet.size), cfg)

private fun verifyAacPacket(bits: AacBits, cfg: AacAudioConfig) {
    require(bits.remaining > 0) { "Empty AAC packet" }
    val monoOrStereo = cfg.channelConfig in 1..2
    repeat(16) {
        when (val element = bits.read(3)) {
            0, 1 -> { // single channel or channel pair
                val tag = bits.read(4)
                require(!monoOrStereo || tag == 0) { "Unexpected AAC instance tag $tag for ${cfg.channelConfig}-channel AAC" }
                val commonWindow = element == 1 && bits.read(1) != 0
                if (!commonWindow) bits.skip(8) // global_gain
                bits.verifyIcsInfo()
                if (commonWindow) require(bits.read(2) != 3) { "Reserved CPE ms_mask_present value 3" }
                return
            }
            2, 3 -> { // coupling or LFE
                require(!monoOrStereo) { "Unexpected multichannel AAC element $element" }
                return
            }
            4 -> { // data stream element
                bits.skip(4)
                val aligned = bits.read(1) != 0
                var count = bits.read(8)
                if (count == 255) count += bits.read(8)
                if (aligned) bits.align()
                bits.skip(count * 8)
            }
            5 -> {
                require(!monoOrStereo) { "Unexpected AAC program configuration element" }
                require(bits.remaining >= 24) { "Truncated PCE element" }
                return
            }
            6 -> { // fill element
                val count = bits.read(4)
                bits.skip(8 * if (count == 15) 14 + bits.read(8) else count)
            }
            7 -> {
                require(bits.remaining < 8) { "Premature ID_END with ${bits.remaining} trailing bits" }
                require(bits.read(bits.remaining.toInt()) == 0) { "Non-zero padding bits after ID_END" }
                return
            }
        }
    }
    throw IllegalArgumentException("Too many leading non-audio AAC elements")
}

private data class Descriptor(val start: Int, val end: Int)

// MPEG-4 Systems descriptor sizes are one to four base-128 bytes, often padded to four.
private fun IsoBox.descriptor(tag: Int, start: Int, end: Int): Descriptor? {
    var pos = start
    while (pos < end) {
        val id = u8(pos++)
        var length = 0
        var octets = 0
        do {
            if (pos >= end || ++octets > 4) return null
            val octet = u8(pos++)
            length = (length shl 7) or (octet and 127)
        } while (octet and 128 != 0)
        if (length > end - pos) return null
        if (id == tag) return Descriptor(pos, pos + length)
        pos += length
    }
    return null
}

/** Return null for non-AAC entries. Accept both mp4a/esds and QuickTime mp4a/wave/esds. */
fun aacConfigFromAudioEntry(entry: IsoBox): AacAudioConfig? {
    if (entry.type != "mp4a") return null
    // A caller may supply a standalone sample entry, without its stsd parent.
    val children = scanBoxes(entry.bytes, entry.start, entry.end, "stsd").single().children()
    val esds = children.firstOrNull { it.type == "esds" }
        ?: children.firstNotNullOfOrNull { if (it.type == "wave") it.child("esds") else null }
        ?: return null
    val es = esds.descriptor(3, 4, esds.payloadSize) ?: return null
    if (es.end - es.start < 3) return null
    val flags = esds.u8(es.start + 2)
    var pos = es.start + 3
    if (flags and 0x80 != 0) pos += 2 // dependsOn_ES_ID
    if (flags and 0x40 != 0) {
        if (pos >= es.end) return null
        val length = 1 + esds.u8(pos) // URLlength + URLstring
        if (length > es.end - pos) return null
        pos += length
    }
    if (flags and 0x20 != 0) pos += 2 // OCR_ES_Id
    val decoder = esds.descriptor(4, pos, es.end) ?: return null
    if (decoder.end - decoder.start < 13 || esds.u8(decoder.start) != 0x40) return null
    val config = esds.descriptor(5, decoder.start + 13, decoder.end)
    if (config == null || config.end - config.start < 2) return AacAudioConfig(isAac = true)
    val bits = AacBits(esds.bytes, esds.payloadStart + config.start, esds.payloadStart + config.end)
    val aot = bits.read(5)
    if (aot !in 1..5 && aot != 29) return null
    val explicitRate = bits.read(4) == 15
    if (explicitRate && bits.remaining < 28) return AacAudioConfig(true, aot)
    if (explicitRate) bits.skip(24)
    return AacAudioConfig(true, aot, bits.read(4))
}

private fun normalizedCodec(codec: String): String = when (val name = codec.trim().lowercase()) {
    "ac3" -> "ac-3"
    "ec3" -> "ec-3"
    "aac", "aac-lc", "aac-he", "he-aac" -> "mp4a"
    else -> name
}

private class PacketFormat(val codec: String, val aac: AacAudioConfig? = null)

/** Verify matching clear audio tracks. An empty [codec] selects AC-3, E-AC-3 and AAC. */
fun scanNonAlacPackets(bytes: ByteArray, codec: String = "", cfg: AacAudioConfig = AacAudioConfig()) {
    val boxes = readBoxes(bytes)
    requireClearMedia(boxes)
    val moov = requireNotNull(boxes.firstOrNull { it.type == "moov" }) { "mp4: missing moov" }
    val filter = normalizedCodec(codec)
    val custom = cfg.takeIf { it.isAac || it.channelConfig > 0 || it.objectType > 0 }
    for ((index, track) in moov.tracks("soun").withIndex()) {
        val entries = track.table().child("stsd")?.children() ?: continue
        val formats = entries.map { entry ->
            if (filter.isNotEmpty() && entry.type != filter) return@map null
            when (entry.type) {
                "mp4a" -> (custom ?: aacConfigFromAudioEntry(entry))?.let { PacketFormat(entry.type, it) }
                "ac-3", "ec-3" -> PacketFormat(entry.type)
                else -> null
            }
        }
        if (formats.all { it == null }) continue
        val samples = readTrackSamples(bytes, track)
        for ((i, sample) in samples.withIndex()) {
            val format = formats[sample.descriptionIndex - 1] ?: continue
            val end = sample.offset + sample.size
            try {
                if (format.aac != null) {
                    verifyAacPacket(AacBits(bytes, sample.offset, end), format.aac)
                } else {
                    verifyDolbyPacket(bytes, sample.offset, end, allowEac3 = format.codec == "ec-3")
                }
            } catch (e: IllegalArgumentException) {
                val where = "${format.codec} packet ${i + 1} of ${samples.size} on audio track ${index + 1}"
                throw IllegalArgumentException("mp4: $where: ${e.message}", e)
            }
        }
    }
}
