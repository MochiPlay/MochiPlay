package dev.mochiplay.applemusic.mp4

enum class ItunesAdvisory(val code: Int) { NONE(0), EXPLICIT(1), CLEAN(2) }

/** Keep unrecognized stik values round-trippable. */
data class ItunesMediaType(val code: Int) {
    init { require(code in 0..255) }

    companion object {
        val NONE = ItunesMediaType(0)
        val MUSIC = ItunesMediaType(1)
        val AUDIOBOOK = ItunesMediaType(2)
        val MUSIC_VIDEO = ItunesMediaType(6)
        val MOVIE = ItunesMediaType(9)
        val TV_SHOW = ItunesMediaType(10)
        val PODCAST = ItunesMediaType(21)
    }
}

data class ImageFormat(val code: Int) {
    companion object {
        val AUTO = ImageFormat(0)
        val GIF = ImageFormat(12)
        val JPEG = ImageFormat(13)
        val PNG = ImageFormat(14)
        val BMP = ImageFormat(27)
    }
}

data class TrackPicture(val data: ByteArray, val format: ImageFormat = ImageFormat.AUTO) {
    override fun equals(other: Any?): Boolean =
        other is TrackPicture && other.format == format && other.data.contentEquals(data)

    override fun hashCode(): Int = 31 * format.hashCode() + data.contentHashCode()
}

/** [custom] exposes the first value. Nonempty [multiCustom] entries take precedence on write. */
data class TrackTags(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val composer: String = "",
    val genre: String = "",
    val lyrics: String = "",
    val trackNumber: Int = 0,
    val trackTotal: Int = 0,
    val discNumber: Int = 0,
    val discTotal: Int = 0,
    val date: String = "",
    val copyright: String = "",
    val publisher: String = "",
    val titleSort: String = "",
    val artistSort: String = "",
    val albumSort: String = "",
    val albumArtistSort: String = "",
    val composerSort: String = "",
    val advisory: ItunesAdvisory = ItunesAdvisory.NONE,
    val mediaType: ItunesMediaType = ItunesMediaType.NONE,
    val compilation: Boolean = false,
    val albumId: Long = 0,
    val artistId: Long = 0,
    val catalogId: Long = 0,
    val composerId: Long = 0,
    val genreId: Long = 0,
    val storefrontId: Long = 0,
    val pictures: List<TrackPicture> = emptyList(),
    val custom: Map<String, String> = emptyMap(),
    val multiCustom: Map<String, List<String>> = emptyMap(),
)

/** Deletions precede additions. Empty fields leave the original item unchanged by default. */
data class TagWriteOptions(
    val replaceAll: Boolean = false,
    val deleteAtoms: Collection<String> = emptyList(),
    val replaceCustomKeys: Collection<String> = emptyList(),
    val deleteAllCustom: Boolean = false,
    val maxFreePaddingBytes: Int = 0,
)

private const val ITUNES_MEAN = "com.apple.iTunes"
private const val UTF8_DATA = 1
private const val INTEGER_DATA = 21

private fun ByteArray.singleBox(type: String): IsoBox {
    val node = readBoxes(this).singleOrNull()
    require(node != null && node.type == type) { "mp4: expected a single $type box" }
    return node
}

private fun locateIlst(bytes: ByteArray): IsoBox? {
    val moov = requireNotNull(readBoxes(bytes).firstOrNull { it.type == "moov" }) { "mp4: missing moov" }
    return moov.path("udta", "meta", "ilst")
}

/** Reads the movie-level iTunes tags, not metadata attached to individual tracks. */
fun readTags(bytes: ByteArray): TrackTags {
    val ilst = locateIlst(bytes) ?: return TrackTags()
    require(ilst.size <= 64 * 1024 * 1024) { "mp4: ilst exceeds 64 MiB" }
    return decodeIlst(ilst)
}

/** Accepts one complete ilst box, including its header. */
fun parseIlstBox(ilstBox: ByteArray): TrackTags = decodeIlst(ilstBox.singleBox("ilst"))

/** Probe only the lyrics; artwork and unrelated values are not copied. */
fun readLyrics(bytes: ByteArray): String {
    val data = locateIlst(bytes)?.path("©lyr", "data") ?: return ""
    require(data.payloadSize in 8..(8 + 4 * 1024 * 1024)) { "mp4: invalid lyrics size" }
    require(data.i32(0) in 0..2) { "mp4: unsupported lyrics type" }
    return requireNotNull(data.itunesText()) { "mp4: invalid lyrics encoding" }
}

/** Returns null when the movie has no positive 32- or 64-bit cnID. */
fun readCatalogId(bytes: ByteArray): Long? {
    val id = locateIlst(bytes)?.child("cnID") ?: return null
    if (id.size > 64) return null
    return id.child("data")?.itunesId()?.takeIf { it > 0 }
}

// Offsets into data include the 4-byte type indicator and 4-byte locale.
private fun IsoBox.itunesId(): Long = when (payloadSize) {
    12 -> i32(8).toLong()
    16 -> i64(8)
    else -> 0L
}

private fun IsoBox.itunesText(): String? {
    if (payloadSize < 8) return null
    return when (i32(0)) {
        0, UTF8_DATA, 4, 6, 7, 9, 10, 15, 25 -> bytes.decodeToString(payloadStart + 8, end)
        2, 5 -> {
            if (payloadSize % 2 != 0) return null
            val start = if (payloadSize >= 10 && u16(8) == 0xfeff) 10 else 8
            buildString((payloadSize - start) / 2) {
                for (i in start until payloadSize step 2) append(u16(i).toChar())
            }
        }
        else -> null
    }
}

private fun String.foldTagName() = trim().uppercase()

private fun List<IsoBox>.itunesName(): String? {
    fun string(type: String): String? {
        val field = firstOrNull { it.type == type && it.payloadSize >= 4 } ?: return null
        return field.bytes.decodeToString(field.payloadStart + 4, field.end)
    }
    if (!ITUNES_MEAN.equals(string("mean"), ignoreCase = true)) return null
    return string("name")?.takeIf { it.isNotBlank() }
}

// Some vendors put opaque binary records in ilst; only interpret recognized data containers.
private fun IsoBox.itemChildren(): List<IsoBox> = try {
    children()
} catch (_: IllegalArgumentException) {
    emptyList()
}

private fun decodeIlst(ilst: IsoBox): TrackTags {
    val items = mutableMapOf<String, IsoBox>()
    val pictures = mutableListOf<TrackPicture>()
    val canonical = mutableMapOf<String, String>()
    val values = mutableMapOf<String, MutableList<String>>()
    for (item in ilst.children()) {
        when (item.type) {
            "----" -> {
                val parts = item.itemChildren()
                val name = parts.itunesName() ?: continue
                for (part in parts) {
                    if (part.type != "data") continue
                    val text = part.itunesText() ?: continue
                    val key = canonical.getOrPut(name.foldTagName()) { name }
                    values.getOrPut(key) { mutableListOf() }.add(text)
                }
            }
            "covr" -> for (part in item.children()) {
                if (part.type == "data" && part.payloadSize >= 8) {
                    pictures += TrackPicture(part.bytes.copyOfRange(part.payloadStart + 8, part.end), ImageFormat(part.i32(0)))
                }
            }
            else -> items[item.type] = item
        }
    }
    // Look up known items lazily so opaque vendor records are never traversed.
    fun data(type: String) = items[type]?.itemChildren()?.firstOrNull { it.type == "data" && it.payloadSize >= 8 }
    fun text(type: String) = data(type)?.itunesText().orEmpty()
    fun id(type: String) = data(type)?.itunesId() ?: 0L
    fun flag(type: String) = data(type)?.takeIf { it.payloadSize > 8 }?.u8(8) ?: 0
    fun IsoBox?.number(offset: Int) = if (this != null && payloadSize >= offset + 2) u16(offset) else 0
    val track = data("trkn")
    val disc = data("disk")
    return TrackTags(
        title = text("©nam"), artist = text("©ART"), album = text("©alb"), albumArtist = text("aART"),
        composer = text("©wrt"), genre = text("©gen"), lyrics = text("©lyr"),
        trackNumber = track.number(10), trackTotal = track.number(12),
        discNumber = disc.number(10), discTotal = disc.number(12),
        date = text("©day"), copyright = text("cprt"), publisher = text("©pub"),
        titleSort = text("sonm"), artistSort = text("soar"), albumSort = text("soal"),
        albumArtistSort = text("soaa"), composerSort = text("soco"),
        advisory = when (flag("rtng")) {
            1, 4 -> ItunesAdvisory.EXPLICIT
            2 -> ItunesAdvisory.CLEAN
            else -> ItunesAdvisory.NONE
        },
        mediaType = ItunesMediaType(flag("stik")), compilation = flag("cpil") != 0,
        albumId = id("plID"), artistId = id("atID"), catalogId = id("cnID"),
        composerId = id("cmID"), genreId = id("geID"), storefrontId = id("sfID"),
        pictures = pictures,
        custom = values.mapValues { it.value.first() },
        multiCustom = values.filterValues { it.size > 1 },
    )
}

private fun TrackPicture.detectFormat(): ImageFormat? {
    fun startsWith(vararg prefix: Int) = data.size >= prefix.size && prefix.indices.all { data[it] == prefix[it].toByte() }
    return when {
        data.isEmpty() -> null
        format != ImageFormat.AUTO -> format
        startsWith(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) -> ImageFormat.PNG
        startsWith(0xff, 0xd8, 0xff) -> ImageFormat.JPEG
        data.size >= 6 && data.decodeToString(0, 6) in listOf("GIF87a", "GIF89a") -> ImageFormat.GIF
        startsWith('B'.code, 'M'.code) -> ImageFormat.BMP
        else -> null
    }
}

private fun dataBox(code: Int, value: ByteArray) = box("data", be32(code), be32(0), value)

private fun TrackTags.standardAtoms(): Map<String, ByteArray> = buildMap {
    fun text(type: String, value: String) {
        if (value.isNotEmpty()) put(type, box(type, dataBox(UTF8_DATA, value.encodeToByteArray())))
    }
    fun pair(type: String, number: Int, total: Int) {
        if (number <= 0 && total <= 0) return
        val value = ByteArray(if (type == "trkn") 8 else 6)
        value.put32(2, (number.coerceIn(0, 65535) shl 16) or total.coerceIn(0, 65535))
        put(type, box(type, dataBox(0, value)))
    }
    fun flag(type: String, value: Int) {
        if (value != 0) put(type, box(type, dataBox(INTEGER_DATA, byteArrayOf(value.toByte()))))
    }
    fun id(type: String, value: Long) {
        if (value <= 0) return
        val payload = if (type == "plID" || value > Int.MAX_VALUE) be64(value) else be32(value.toInt())
        put(type, box(type, dataBox(INTEGER_DATA, payload)))
    }
    text("©nam", title)
    text("©ART", artist)
    text("©alb", album)
    text("aART", albumArtist)
    text("©wrt", composer)
    text("©gen", genre)
    text("©lyr", lyrics)
    pair("trkn", trackNumber, trackTotal)
    pair("disk", discNumber, discTotal)
    text("©day", date)
    text("cprt", copyright)
    text("©pub", publisher)
    text("sonm", titleSort)
    text("soar", artistSort)
    text("soal", albumSort)
    text("soaa", albumArtistSort)
    text("soco", composerSort)
    flag("rtng", advisory.code)
    flag("stik", mediaType.code)
    if (compilation) flag("cpil", 1)
    id("plID", albumId)
    id("atID", artistId)
    id("cnID", catalogId)
    id("cmID", composerId)
    id("geID", genreId)
    id("sfID", storefrontId)
    val images = pictures.mapNotNull { picture -> picture.detectFormat()?.let { dataBox(it.code, picture.data) } }
    if (images.isNotEmpty()) put("covr", box("covr", *images.toTypedArray()))
}

private data class CustomTag(val name: String, val values: List<String>) {
    fun encode(): ByteArray = box(
        "----",
        box("mean", be32(0), ITUNES_MEAN.encodeToByteArray()),
        box("name", be32(0), name.encodeToByteArray()),
        *values.map { dataBox(UTF8_DATA, it.encodeToByteArray()) }.toTypedArray(),
    )
}

private fun TrackTags.customAtoms(): Map<String, CustomTag> = buildMap {
    for (name in custom.keys.sorted()) {
        val value = custom.getValue(name)
        if (name.isNotBlank() && value.isNotEmpty()) put(name.foldTagName(), CustomTag(name, listOf(value)))
    }
    for (name in multiCustom.keys.sorted()) {
        val entries = multiCustom.getValue(name).filter { it.isNotEmpty() }
        if (name.isNotBlank() && entries.isNotEmpty()) put(name.foldTagName(), CustomTag(name, entries))
    }
}

private val mdtaAliases = mapOf(
    "title" to "©nam", "artist" to "©ART", "album" to "©alb", "album_artist" to "aART",
    "genre" to "©gen", "composer" to "©wrt", "date" to "©day", "lyrics" to "©lyr",
    "track" to "trkn", "disc" to "disk", "copyright" to "cprt", "publisher" to "©pub", "compilation" to "cpil",
)

// FFmpeg may store duplicate fields as 1-based indices. Never renumber the keys table.
private fun markReplacedIndices(children: List<IsoBox>, replaced: MutableSet<String>) {
    val handler = children.firstOrNull { it.type == "hdlr" } ?: return
    if (handler.payloadSize < 12 || handler.fourCC(8) != "mdta") return
    val keys = children.firstOrNull { it.type == "keys" } ?: return
    var offset = 8
    repeat(keys.count(4, 8)) { i ->
        val size = keys.i32(offset)
        require(size in 8..(keys.payloadSize - offset)) { "mp4: invalid metadata key" }
        if (keys.fourCC(offset + 4) == "mdta") {
            val start = keys.payloadStart + offset
            val name = keys.bytes.decodeToString(start + 8, start + size).lowercase()
            val type = mdtaAliases[name]
            if (type != null && type in replaced) {
                replaced += CharArray(4) { ((i + 1) ushr (24 - it * 8) and 255).toChar() }.concatToString()
            }
        }
        offset += size
    }
}

private fun mergeIlst(children: List<IsoBox>, tags: TrackTags, opts: TagWriteOptions): ByteArray {
    val standard = tags.standardAtoms()
    val custom = tags.customAtoms()
    val parts = mutableListOf<ByteArray>()
    if (!opts.replaceAll && children.any { it.type == "ilst" }) {
        val replaced = opts.deleteAtoms.toMutableSet().apply { addAll(standard.keys) }
        markReplacedIndices(children, replaced)
        val names = opts.replaceCustomKeys.mapTo(mutableSetOf()) { it.foldTagName() }.apply { addAll(custom.keys) }
        for (ilst in children.filter { it.type == "ilst" }) {
            for (item in ilst.children()) {
                if (item.type == "----") {
                    val name = item.itemChildren().itunesName()
                    if (name != null && (opts.deleteAllCustom || name.foldTagName() in names)) continue
                } else if (item.type in replaced) continue
                parts += item.explicitRaw()
            }
        }
    }
    parts += standard.values
    for (entry in custom.values.sortedBy { it.name }) parts += entry.encode()
    return box("ilst", *parts.toTypedArray())
}

/** A size-zero item would otherwise absorb any newly appended siblings. */
private fun IsoBox.explicitRaw(): ByteArray = raw().also { out ->
    if ((0..3).all { out[it] == 0.toByte() }) out.put32(0, size)
}

private fun itunesHandler() = box("hdlr", ByteArray(8), fourCC("mdir"), fourCC("appl"), ByteArray(9))

fun buildIlstBox(tags: TrackTags): ByteArray = mergeIlst(emptyList(), tags, TagWriteOptions())

fun buildUdtaMetaBox(tags: TrackTags): ByteArray = box("udta", box("meta", be32(0), itunesHandler(), buildIlstBox(tags)))

/** Replace only movie-level metadata. Reuse padding when possible; this does not patch chunk offsets. */
fun replaceMoovMeta(moovRaw: ByteArray, tags: TrackTags, opts: TagWriteOptions = TagWriteOptions()): ByteArray =
    rewriteMetadata(moovRaw, tags, opts, keepSize = true)

internal fun replaceMoovMetaCompact(moovRaw: ByteArray, tags: TrackTags, opts: TagWriteOptions): ByteArray =
    rewriteMetadata(moovRaw, tags, opts, keepSize = false)

private fun rewriteMetadata(moovRaw: ByteArray, tags: TrackTags, opts: TagWriteOptions, keepSize: Boolean): ByteArray {
    val moov = moovRaw.singleBox("moov")
    val udta = moov.child("udta")
    val meta = udta?.child("meta")
    val children = meta?.children().orEmpty()
    val ilst = mergeIlst(children, tags, opts)
    val parts = mutableListOf<ByteArray>()
    // QuickTime can omit the FullBox flags. Keep the original prefix, including nonzero flags.
    parts += if (meta == null) be32(0) else moovRaw.copyOfRange(meta.payloadStart, children.firstOrNull()?.start ?: meta.end)
    if (children.none { it.type == "hdlr" }) parts += itunesHandler()
    var ilstIndex = -1
    for (child in children) {
        when (child.type) {
            "free", "skip" -> continue
            "ilst" -> if (ilstIndex < 0) ilstIndex = parts.size
            else -> parts += child.explicitRaw()
        }
    }
    if (ilstIndex < 0) ilstIndex = parts.size
    parts.add(ilstIndex, ilst)
    if (keepSize && meta != null) {
        val remaining = meta.size - 8 - parts.sumOf { it.size.toLong() }
        if (remaining >= 8) parts.add(ilstIndex + 1, box("free", ByteArray(remaining.toInt() - 8)))
    }
    val newMeta = box("meta", *parts.toTypedArray())
    val replacement = if (udta == null) box("udta", newMeta) else newMeta
    // Insert before a QuickTime udta terminator or a size-zero sibling, not into its payload.
    val parent = udta ?: moov
    val start = meta?.start ?: parent.insertionPoint()
    val end = meta?.end ?: start
    val delta = replacement.size - (end - start)
    val result = ByteArray((moovRaw.size.toLong() + delta).asIndex())
    moovRaw.copyInto(result, 0, 0, start)
    replacement.copyInto(result, start)
    moovRaw.copyInto(result, start + replacement.size, end)
    for (node in listOfNotNull(moov, udta)) {
        val size = node.size + delta
        if (node.payloadStart - node.start == 16) result.put64(node.start + 8, size.toLong())
        else result.put32(node.start, size)
    }
    return result
}

private fun IsoBox.insertionPoint(): Int {
    val last = children().lastOrNull() ?: return payloadStart
    return if ((0..3).all { bytes[last.start + it] == 0.toByte() }) last.start else last.end
}
