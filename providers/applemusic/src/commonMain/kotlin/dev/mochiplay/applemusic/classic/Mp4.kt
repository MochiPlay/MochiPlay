package dev.mochiplay.applemusic.classic

import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amAsciiBytes
import dev.mochiplay.applemusic.internal.platform.amHex
import dev.mochiplay.applemusic.internal.platform.amHexUpper
import dev.mochiplay.applemusic.internal.platform.amLatin1String
import dev.mochiplay.applemusic.internal.platform.amSynchronized

import dev.mochiplay.applemusic.internal.platform.AmByteArrayOutputStream
import dev.mochiplay.applemusic.internal.platform.AmEOFException
import dev.mochiplay.applemusic.internal.platform.AmInputStream
import dev.mochiplay.applemusic.internal.platform.AmOutputStream
import dev.mochiplay.applemusic.internal.platform.AmRandomAccessFile

internal const val CLASSIC_VIDEO_OFFSET = 16
internal const val CLASSIC_VIDEO_STRIDE = 512
internal const val CLASSIC_VIDEO_CHUNK = 32

internal const val DEFAULT_MAX_MOOV_BYTES: Long = 64L shl 20
internal const val DEFAULT_MAX_TAIL_BYTES: Long = 256L shl 20
internal const val MAX_STREAM_SAMPLE_BYTES: Long = 64L shl 20
internal const val STREAM_COPY_BUFFER_BYTES = 32 shl 10

/** Maps canonical Classic track names to their 4CC MP4 hdlr types. */
internal val trackHandlers: Map<String, String> = mapOf(
    "audio" to "soun",
    "video" to "vide",
    "subtitle" to "clcp",
)

internal class SampleSpan(val offset: Long, val size: Long)

/** Summarizes decrypted Classic MP4 tracks and patched moov boxes. */
class DecryptStats {
    val tracksDecrypted: MutableMap<String, Int> = LinkedHashMap()
    val boxesPatched: MutableMap<String, Int> = LinkedHashMap()
    var trackCodecs: Map<String, List<String>> = emptyMap()
    var totalBytes: Int = 0
    var headFaststart: Boolean = false
}

/** Configures [decryptMp4Stream]. */
class DecryptStreamOptions(
    val keepEncryptedBoxes: Boolean = false,
    val onFlush: (() -> Unit)? = null,
    val onProgress: ((Long) -> Unit)? = null,
    val maxMoovBytes: Long = 0L,
    val maxTailBytes: Long = 0L,
)

internal class RawBox(val typ: String, val start: Int, val payload: Int, val end: Int)

internal fun iterRawBoxes(data: ByteArray, start: Int, end: Int): List<RawBox> {
    val out = ArrayList<RawBox>()
    var off = start
    while (off + 8 <= end) {
        val sz0 = data.be32(off).toULong()
        var sz = sz0
        var hdr = 8
        if (sz0 == 1uL) {
            if (off + 16 > end) break
            sz = data.be64(off + 8)
            hdr = 16
        } else if (sz0 == 0uL) {
            sz = (end - off).toULong()
        }
        if (sz < hdr.toULong() || sz > (end - off).toULong()) break
        val typ = amLatin1String(data, off + 4, 4)
        val szInt = sz.toInt()
        out.add(RawBox(typ, off, off + hdr, off + szInt))
        off += szInt
    }
    return out
}

internal fun findRawBox(data: ByteArray, start: Int, end: Int, target: String): RawBox? {
    for (b in iterRawBoxes(data, start, end)) if (b.typ == target) return b
    return null
}

internal fun classicTrackStbl(data: ByteArray, trakPayload: Int, trakEnd: Int): Pair<String, RawBox>? {
    val mdia = findRawBox(data, trakPayload, trakEnd, "mdia") ?: return null
    val hdlr = findRawBox(data, mdia.payload, mdia.end, "hdlr") ?: return null
    if (hdlr.payload + 12 > hdlr.end) return null
    val handler = amLatin1String(data, hdlr.payload + 8, 4)
    val minf = findRawBox(data, mdia.payload, mdia.end, "minf") ?: return null
    val stbl = findRawBox(data, minf.payload, minf.end, "stbl") ?: return null
    return handler to stbl
}

internal class ClassicTrack(val handler: String, val trakStart: Int, val stbl: RawBox)

internal fun listClassicTracks(data: ByteArray): List<ClassicTrack> {
    val moov = findRawBox(data, 0, data.size, "moov")
        ?: throw ClassicException("classic: no moov box in classic media container")
    val tracks = ArrayList<ClassicTrack>()
    for (b in iterRawBoxes(data, moov.payload, moov.end)) {
        if (b.typ != "trak") continue
        val hs = classicTrackStbl(data, b.payload, b.end)
        if (hs != null) tracks.add(ClassicTrack(hs.first, b.start, hs.second))
    }
    return tracks
}

internal fun extractTrackSamples(data: ByteArray, stbl: RawBox): List<SampleSpan> =
    extractTrackSamplesBounded(data, stbl, data.size.toULong())

internal class SampleSizeTable(val box: RawBox, val isStz2: Boolean, val fieldSize: Int, val fixedSize: ULong, val count: ULong) {
    fun sampleSize(data: ByteArray, i: Int): Long {
        if (!isStz2) {
            if (fixedSize != 0uL) return fixedSize.toLong()
            val off = box.payload + 12 + i * 4
            return data.be32(off).toLong()
        }
        return when (fieldSize) {
            16 -> {
                val off = box.payload + 12 + i * 2
                (((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)).toLong()
            }
            8 -> (data[box.payload + 12 + i].toInt() and 0xFF).toLong()
            else -> {
                val b = data[box.payload + 12 + i / 2].toInt() and 0xFF
                (if (i % 2 == 0) b shr 4 else b and 0x0F).toLong()
            }
        }
    }
}

internal class SizeTableResult(val table: SampleSizeTable?, val has: Boolean)

internal fun parseSampleSizeTable(data: ByteArray, stbl: RawBox, containerSize: ULong): SizeTableResult {
    val stsz = findRawBox(data, stbl.payload, stbl.end, "stsz")
    if (stsz != null) {
        if (stsz.payload + 12 > stsz.end) throw ClassicException("classic: truncated stsz box")
        val fixedSize = data.be32(stsz.payload + 4).toULong()
        val count = data.be32(stsz.payload + 8).toULong()
        if (count > 0uL) {
            if (fixedSize == 0uL) {
                if (count > ((stsz.end - stsz.payload - 12) / 4).toULong()) throw ClassicException("classic: truncated stsz table")
            } else if (containerSize > 0uL && count > containerSize / fixedSize) {
                throw ClassicException("classic: stsz fixed sample count $count exceeds container size $containerSize")
            } else if (count > 10_000_000uL) {
                throw ClassicException("classic: stsz fixed sample count $count exceeds streaming safety limit")
            }
        }
        return SizeTableResult(SampleSizeTable(stsz, false, 0, fixedSize, count), true)
    }
    val stz2 = findRawBox(data, stbl.payload, stbl.end, "stz2") ?: return SizeTableResult(null, false)
    if (stz2.payload + 12 > stz2.end) throw ClassicException("classic: truncated stz2 box")
    val fieldSize = data[stz2.payload + 7].toInt() and 0xFF
    if (fieldSize != 4 && fieldSize != 8 && fieldSize != 16) {
        throw ClassicException("classic: unsupported stz2 field size $fieldSize")
    }
    val count = data.be32(stz2.payload + 8).toULong()
    if (count > 10_000_000uL) throw ClassicException("classic: stz2 sample count $count exceeds safety limit")
    val avail = (stz2.end - (stz2.payload + 12)).toULong()
    when (fieldSize) {
        4 -> if ((count + 1uL) / 2uL > avail) throw ClassicException("classic: truncated stz2 table")
        8 -> if (count > avail) throw ClassicException("classic: truncated stz2 table")
        16 -> if (count > avail / 2uL) throw ClassicException("classic: truncated stz2 table")
    }
    return SizeTableResult(SampleSizeTable(stz2, true, fieldSize, 0uL, count), true)
}

internal fun extractTrackSamplesBounded(data: ByteArray, stbl: RawBox, containerSize: ULong): List<SampleSpan> {
    val sizeRes = parseSampleSizeTable(data, stbl, containerSize)
    val sizeTbl = sizeRes.table
    val stsc = findRawBox(data, stbl.payload, stbl.end, "stsc")
    val stco = findRawBox(data, stbl.payload, stbl.end, "stco")
    val co64 = findRawBox(data, stbl.payload, stbl.end, "co64")
    if (!sizeRes.has || sizeTbl == null || stsc == null || (stco == null && co64 == null)) {
        throw ClassicException("classic: missing required sample table boxes (stsz/stz2/stsc/stco/co64)")
    }
    if (stsc.payload + 8 > stsc.end) throw ClassicException("classic: truncated stsc box")
    val sampleCountU64 = sizeTbl.count

    val chunks: LongArray
    if (stco != null) {
        if (stco.payload + 8 > stco.end) throw ClassicException("classic: truncated stco box")
        val chunkCountU64 = data.be32(stco.payload + 4).toULong()
        if (chunkCountU64 > ((stco.end - stco.payload - 8) / 4).toULong()) throw ClassicException("classic: truncated stco table")
        val chunkCount = chunkCountU64.toInt()
        chunks = LongArray(chunkCount)
        for (i in 0 until chunkCount) {
            val off = stco.payload + 8 + i * 4
            chunks[i] = data.be32(off).toLong()
        }
    } else {
        val c = co64!!
        if (c.payload + 8 > c.end) throw ClassicException("classic: truncated co64 box")
        val chunkCountU64 = data.be32(c.payload + 4).toULong()
        if (chunkCountU64 > ((c.end - c.payload - 8) / 8).toULong()) throw ClassicException("classic: truncated co64 table")
        val chunkCount = chunkCountU64.toInt()
        chunks = LongArray(chunkCount)
        for (i in 0 until chunkCount) {
            val off = c.payload + 8 + i * 8
            val v = data.be64(off)
            if ((containerSize > 0uL && v > containerSize) || v > Long.MAX_VALUE.toULong()) {
                throw ClassicException("classic: co64 chunk offset $v exceeds container size $containerSize")
            }
            chunks[i] = v.toLong()
        }
    }
    val stscCountU64 = data.be32(stsc.payload + 4).toULong()
    if (stscCountU64 > ((stsc.end - stsc.payload - 8) / 12).toULong()) throw ClassicException("classic: truncated stsc table")
    if (stscCountU64 == 0uL) {
        if (sampleCountU64 == 0uL) return emptyList()
        throw ClassicException("classic: empty stsc table for non-empty track")
    }
    val stscCount = stscCountU64.toInt()
    val firstChunk = ULongArray(stscCount)
    val samplesPerChunk = ULongArray(stscCount)
    for (i in 0 until stscCount) {
        val off = stsc.payload + 8 + i * 12
        firstChunk[i] = data.be32(off).toULong()
        samplesPerChunk[i] = data.be32(off + 4).toULong()
    }
    var rawMapped = 0uL
    var entIdx = 0
    for (chunkIdx in chunks.indices) {
        val chunkNum = (chunkIdx + 1).toULong()
        while (entIdx + 1 < stscCount && chunkNum >= firstChunk[entIdx + 1]) entIdx++
        val spc = samplesPerChunk[entIdx]
        if (spc > ULong.MAX_VALUE - rawMapped) throw ClassicException("classic: sample table mapping overflows uint64 for $sampleCountU64 samples")
        rawMapped += spc
    }
    if (rawMapped != sampleCountU64) throw ClassicException("classic: sample table maps $rawMapped of $sampleCountU64 samples")
    if (sampleCountU64 == 0uL) return emptyList()

    val samples = ArrayList<SampleSpan>(sampleCountU64.toInt())
    var sampleIdx = 0uL
    entIdx = 0
    for (chunkIdx in chunks.indices) {
        val chunkNum = (chunkIdx + 1).toULong()
        while (entIdx + 1 < stscCount && chunkNum >= firstChunk[entIdx + 1]) entIdx++
        val spc = samplesPerChunk[entIdx]
        var off = chunks[chunkIdx]
        var k = 0uL
        while (k < spc) {
            val sz = sizeTbl.sampleSize(data, sampleIdx.toInt())
            if (off < 0 || sz < 0 || off > Long.MAX_VALUE - sz) {
                throw ClassicException("classic: sample offset overflow (offset=$off size=$sz)")
            }
            samples.add(SampleSpan(off, sz))
            off += sz
            sampleIdx++
            k++
        }
    }
    if (sampleIdx != sampleCountU64) throw ClassicException("classic: sample table maps $sampleIdx of $sampleCountU64 samples")
    return samples
}

internal fun listTrackSamples(data: ByteArray, handler: String): List<SampleSpan> {
    val tracks = listClassicTracks(data)
    val all = ArrayList<SampleSpan>()
    for (tr in tracks) {
        if (tr.handler != handler) continue
        all.addAll(extractTrackSamples(data, tr.stbl))
    }
    return all
}

internal fun decryptAudioSamples(buf: ByteArray, samples: List<SampleSpan>, key: ByteArray, iv: ByteArray): Int {
    if (key.size != 16 && key.size != 24 && key.size != 32) throw ClassicException("classic: audio key: invalid AES key size ${key.size}")
    if (iv.size != 16) throw ClassicException("classic: audio IV must be 16 bytes, got ${iv.size}")
    var decrypted = 0
    val total = buf.size.toLong()
    for (s in samples) {
        if (s.offset < 0 || s.size < 0 || s.offset + s.size > total) {
            throw ClassicException("classic: sample offset out of container bounds (offset=${s.offset} size=${s.size})")
        }
        val nblk = (s.size / 16) * 16
        if (nblk <= 0) continue
        aesCbcDecryptInPlace(key, iv, buf, s.offset.toInt(), nblk.toInt())
        decrypted++
    }
    return decrypted
}

internal fun decryptVideoSamples(buf: ByteArray, samples: List<SampleSpan>, key: ByteArray, iv: ByteArray): Int {
    if (key.size != 16 && key.size != 24 && key.size != 32) throw ClassicException("classic: video key: invalid AES key size ${key.size}")
    if (iv.size != 16) throw ClassicException("classic: video IV must be 16 bytes, got ${iv.size}")
    var decrypted = 0
    val total = buf.size.toLong()
    for (s in samples) {
        if (s.offset < 0 || s.size < 0 || s.offset + s.size > total) {
            throw ClassicException("classic: video sample offset out of container bounds (offset=${s.offset} size=${s.size})")
        }
        val sample = buf.copyOfRange(s.offset.toInt(), (s.offset + s.size).toInt())
        if (decryptOneVideoSample(sample, key, iv)) {
            sample.copyInto(buf, s.offset.toInt())
            decrypted++
        }
    }
    return decrypted
}

internal fun classicSampleEntryChildren(buf: ByteArray, handler: String, entryPayload: Int, entryEnd: Int): List<RawBox> {
    val candidates = ArrayList<Int>()
    when (handler) {
        "vide" -> {
            candidates.add(entryPayload + 78)
            candidates.add(entryPayload + 8)
        }
        "soun" -> {
            if (entryPayload + 28 <= entryEnd) {
                val version = ((buf[entryPayload + 8].toInt() and 0xFF) shl 8) or (buf[entryPayload + 9].toInt() and 0xFF)
                when (version) {
                    0 -> candidates.add(entryPayload + 28)
                    1 -> candidates.add(entryPayload + 44)
                    2 -> candidates.add(entryPayload + 64)
                }
            }
            candidates.add(entryPayload + 8)
        }
        else -> candidates.add(entryPayload + 8)
    }
    for (childStart in candidates) {
        if (childStart > entryEnd) continue
        val boxes = ArrayList<RawBox>()
        var pos = childStart
        var valid = true
        while (pos < entryEnd) {
            if (pos + 8 > entryEnd) { valid = false; break }
            var bSize = buf.be32(pos).toULong()
            val bType = buf.copyOfRange(pos + 4, pos + 8)
            var hdr = 8
            if (bSize == 1uL) {
                if (pos + 16 > entryEnd) { valid = false; break }
                bSize = buf.be64(pos + 8)
                hdr = 16
            } else if (bSize == 0uL) {
                bSize = (entryEnd - pos).toULong()
            }
            if (bSize < hdr.toULong() || bSize > (entryEnd - pos).toULong()) { valid = false; break }
            for (ch in bType) {
                val v = ch.toInt() and 0xFF
                if (v < 0x20 || v > 0x7E) { valid = false; break }
            }
            if (!valid) break
            boxes.add(RawBox(amLatin1String(bType), pos, pos + hdr, pos + bSize.toInt()))
            pos += bSize.toInt()
        }
        if (valid && pos == entryEnd && boxes.isNotEmpty()) return boxes
    }
    return emptyList()
}

internal fun patchClassicCodecBoxes(buf: ByteArray, handlers: List<String>?, allowedTracks: Set<Int>?): MutableMap<String, Int> {
    val counts = LinkedHashMap<String, Int>()
    counts["mp4a"] = 0; counts["avc1"] = 0; counts["free"] = 0
    val moov = findRawBox(buf, 0, buf.size, "moov") ?: return counts
    val allowed = HashSet<String>()
    if (handlers != null) allowed.addAll(handlers)
    val entryMap = mapOf("drms" to "mp4a", "drmi" to "avc1", "encv" to "avc1", "enca" to "mp4a", "p608" to "c608")
    for (b in iterRawBoxes(buf, moov.payload, moov.end)) {
        if (b.typ != "trak") continue
        if (allowedTracks != null && !allowedTracks.contains(b.start)) continue
        val hs = classicTrackStbl(buf, b.payload, b.end) ?: continue
        val handler = hs.first
        val stbl = hs.second
        if (handlers != null && !allowed.contains(handler)) continue
        val stsd = findRawBox(buf, stbl.payload, stbl.end, "stsd") ?: continue
        if (stsd.payload + 8 > stsd.end) continue
        val entryCount = buf.be32(stsd.payload + 4).toInt()
        var seen = 0
        for (e in iterRawBoxes(buf, stsd.payload + 8, stsd.end)) {
            if (seen >= entryCount) break
            seen++
            val children = classicSampleEntryChildren(buf, handler, e.payload, e.end)
            val mapped = entryMap[e.typ]
            if (mapped != null) {
                var newTag = mapped
                val orig = classicSampleEntryOriginalFormat(buf, children)
                if (orig.isNotEmpty()) newTag = orig
                writeFourcc(buf, e.start + 4, newTag)
                counts[newTag] = (counts[newTag] ?: 0) + 1
            }
            for (c in children) {
                if (c.typ == "sinf") {
                    writeFourcc(buf, c.start + 4, "free")
                    buf.fill(0, c.payload, c.end)
                    counts["free"] = (counts["free"] ?: 0) + 1
                }
            }
        }
    }
    return counts
}

private fun writeFourcc(buf: ByteArray, at: Int, tag: String) {
    for (i in 0 until 4) buf[at + i] = tag[i].code.toByte()
}

internal fun classicSampleEntryOriginalFormat(buf: ByteArray, children: List<RawBox>): String {
    for (c in children) {
        if (c.typ != "sinf") continue
        val frma = findRawBox(buf, c.payload, c.end, "frma") ?: continue
        if (frma.payload + 4 > frma.end) continue
        val tag = buf.copyOfRange(frma.payload, frma.payload + 4)
        var valid = true
        for (b in tag) {
            val v = b.toInt() and 0xFF
            if (v < 0x20 || v > 0x7E) { valid = false; break }
        }
        if (valid) return amLatin1String(tag)
    }
    return ""
}

internal fun patchClassicFtyp(buf: ByteArray): Int {
    val ftyp = findRawBox(buf, 0, buf.size, "ftyp") ?: return 0
    if (ftyp.payload + 8 > ftyp.end) return 0
    var patched = 0
    if (amLatin1String(buf, ftyp.payload, 4) == "M4P ") {
        writeFourcc(buf, ftyp.payload, "M4A ")
        patched++
    }
    var pos = ftyp.payload + 8
    while (pos + 4 <= ftyp.end) {
        if (amLatin1String(buf, pos, 4) == "M4P ") {
            writeFourcc(buf, pos, "M4A ")
            patched++
        }
        pos += 4
    }
    return patched
}

internal fun classifyClassicTrackProtection(buf: ByteArray, tr: ClassicTrack): Boolean {
    val stsd = findRawBox(buf, tr.stbl.payload, tr.stbl.end, "stsd") ?: return false
    if (stsd.payload + 8 > stsd.end) return false
    val entryCount = buf.be32(stsd.payload + 4).toInt()
    var sawEncrypted = false
    var sawClear = false
    var seen = 0
    for (e in iterRawBoxes(buf, stsd.payload + 8, stsd.end)) {
        if (seen >= entryCount) break
        seen++
        var entryEncrypted = e.typ == "drms" || e.typ == "drmi" || e.typ == "p608"
        if (!entryEncrypted) {
            for (c in classicSampleEntryChildren(buf, tr.handler, e.payload, e.end)) {
                if (c.typ == "sinf") { entryEncrypted = true; break }
            }
        }
        if (entryEncrypted) sawEncrypted = true else sawClear = true
    }
    if (sawEncrypted && sawClear) {
        throw ClassicException("classic: track \"${tr.handler}\" mixes encrypted and clear sample entries in stsd")
    }
    return sawEncrypted
}

internal fun decryptMP4InPlace(buf: ByteArray, keysByTrack: Map<String, TrackKey>, patchBoxes: Boolean): Pair<ByteArray, DecryptStats> {
    val tracks = listClassicTracks(buf)
    var headFaststart = false
    val moovM = findRawBox(buf, 0, buf.size, "moov")
    if (moovM != null) {
        val mdatD = findRawBox(buf, 0, buf.size, "mdat")
        if (mdatD != null && moovM.start < mdatD.start) headFaststart = true
    }
    val tracksDecrypted = LinkedHashMap<String, Int>()
    val decryptedTrackStarts = HashSet<Int>()
    for (trackName in listOf("audio", "video", "subtitle")) {
        val handler = trackHandlers.getValue(trackName)
        val matching = ArrayList<ClassicTrack>()
        for (tr in tracks) {
            if (tr.handler != handler) continue
            if (classifyClassicTrackProtection(buf, tr)) matching.add(tr)
        }
        if (matching.isEmpty()) continue
        val tk = keysByTrack[trackName] ?: continue
        val works = ArrayList<Pair<ClassicTrack, List<SampleSpan>>>()
        for (tr in matching) {
            val samples = try { extractTrackSamples(buf, tr.stbl) } catch (e: ClassicException) {
                throw ClassicException("classic: $trackName track samples: ${e.message}")
            }
            works.add(tr to samples)
        }
        var total = 0
        for (w in works) {
            val n = try {
                if (trackName == "video") decryptVideoSamples(buf, w.second, tk.key, tk.iv)
                else decryptAudioSamples(buf, w.second, tk.key, tk.iv)
            } catch (e: ClassicException) {
                throw ClassicException("classic: decrypt $trackName track: ${e.message}")
            }
            total += n
            decryptedTrackStarts.add(w.first.trakStart)
        }
        tracksDecrypted[trackName] = total
    }
    if (tracksDecrypted.isEmpty()) throw ClassicException("classic: no matching encrypted tracks decrypted in classic container")
    var patched: MutableMap<String, Int> = linkedMapOf("mp4a" to 0, "avc1" to 0, "free" to 0)
    if (patchBoxes) {
        patched = patchClassicCodecBoxes(buf, null, decryptedTrackStarts)
        if (tracksDecrypted.containsKey("audio")) {
            val n = patchClassicFtyp(buf)
            if (n > 0) patched["ftyp"] = n
        }
    }
    val stats = DecryptStats()
    stats.tracksDecrypted.putAll(tracksDecrypted)
    stats.boxesPatched.putAll(patched)
    stats.trackCodecs = inspectTrackCodecs(buf)
    stats.totalBytes = buf.size
    stats.headFaststart = headFaststart
    return buf to stats
}

/** Decrypts a non-fragmented Classic MP4/M4V/M4P container across audio, video, and subtitle tracks. */
fun decryptMP4(data: ByteArray, keysByTrack: Map<String, TrackKey>, patchBoxes: Boolean): Pair<ByteArray, DecryptStats> =
    decryptMP4InPlace(data.copyOf(), keysByTrack, patchBoxes)

internal class StreamSampleCipher(val name: String, val isVideo: Boolean, val key: ByteArray, val iv: ByteArray)

internal class StreamSample(val offset: Long, val size: Long, val cipher: StreamSampleCipher)

internal fun decryptOneVideoSample(sample: ByteArray, key: ByteArray, iv: ByteArray): Boolean {
    val positions = ArrayList<Int>()
    val lengths = ArrayList<Int>()
    var totalBytes = 0
    var pos = CLASSIC_VIDEO_OFFSET
    while (pos < sample.size) {
        var rem = sample.size - pos
        if (rem > CLASSIC_VIDEO_CHUNK) rem = CLASSIC_VIDEO_CHUNK
        val nblk = (rem / 16) * 16
        if (nblk > 0) {
            positions.add(pos)
            lengths.add(nblk)
            totalBytes += nblk
        }
        pos += CLASSIC_VIDEO_STRIDE
    }
    if (positions.isEmpty()) return false
    val ct = ByteArray(totalBytes)
    var cursor = 0
    for (i in positions.indices) {
        sample.copyInto(ct, cursor, positions[i], positions[i] + lengths[i])
        cursor += lengths[i]
    }
    val dec = aesCbcDecryptNoPad(key, iv, ct)
    cursor = 0
    for (i in positions.indices) {
        dec.copyInto(sample, positions[i], cursor, cursor + lengths[i])
        cursor += lengths[i]
    }
    return true
}

internal fun decryptStreamSampleInPlace(sampleBuf: ByteArray, sc: StreamSampleCipher) {
    if (sc.isVideo) {
        decryptOneVideoSample(sampleBuf, sc.key, sc.iv)
        return
    }
    val nblk = (sampleBuf.size / 16) * 16
    if (nblk > 0) aesCbcDecryptInPlace(sc.key, sc.iv, sampleBuf, 0, nblk)
}

internal class StreamPlan(
    val samples: List<StreamSample>,
    val decryptedTrackStarts: Set<Int>,
    val hasAudio: Boolean,
    val expectedTrackNames: List<String>,
)

internal fun buildStreamDecryptionPlan(moovBuf: ByteArray, keysByTrack: Map<String, TrackKey>, containerSize: ULong): StreamPlan {
    val tracks = listClassicTracks(moovBuf)
    val decryptedTrackStarts = HashSet<Int>()
    val samples = ArrayList<StreamSample>()
    var hasAudio = false
    val expectedTrackNames = ArrayList<String>()
    for (trackName in listOf("audio", "video", "subtitle")) {
        val handler = trackHandlers.getValue(trackName)
        val matching = ArrayList<ClassicTrack>()
        for (tr in tracks) {
            if (tr.handler != handler) continue
            if (classifyClassicTrackProtection(moovBuf, tr)) matching.add(tr)
        }
        if (matching.isEmpty()) continue
        val tk = keysByTrack[trackName] ?: continue
        if (tk.key.size != 16 && tk.key.size != 24 && tk.key.size != 32) {
            throw ClassicException("classic: $trackName key: invalid AES key size ${tk.key.size}")
        }
        if (tk.iv.size != 16) throw ClassicException("classic: $trackName IV must be 16 bytes, got ${tk.iv.size}")
        val sc = StreamSampleCipher(trackName, trackName == "video", tk.key.copyOf(), tk.iv.copyOf())
        for (tr in matching) {
            val spans = try { extractTrackSamplesBounded(moovBuf, tr.stbl, containerSize) } catch (e: ClassicException) {
                throw ClassicException("classic: $trackName track samples: ${e.message}")
            }
            for (sp in spans) {
                if (sp.size > MAX_STREAM_SAMPLE_BYTES) {
                    throw ClassicException("classic: $trackName sample size ${sp.size} exceeds stream limit $MAX_STREAM_SAMPLE_BYTES")
                }
                samples.add(StreamSample(sp.offset, sp.size, sc))
            }
            decryptedTrackStarts.add(tr.trakStart)
        }
        expectedTrackNames.add(trackName)
        if (trackName == "audio") hasAudio = true
    }
    if (expectedTrackNames.isEmpty()) throw ClassicException("classic: no matching encrypted tracks decrypted in classic container")
    val sorted = samples.sortedWith(compareBy<StreamSample> { it.offset }.thenBy { it.size })
    for (i in 1 until sorted.size) {
        val prev = sorted[i - 1]
        if (prev.offset + prev.size > sorted[i].offset) {
            throw ClassicException("classic: overlapping encrypted samples at offset ${prev.offset} and ${sorted[i].offset}")
        }
    }
    return StreamPlan(sorted, decryptedTrackStarts, hasAudio, expectedTrackNames)
}

internal class TopBoxHeader(val hdr: ByteArray, val typ: String, val size: ULong)

internal fun readTopBoxHeader(inp: AmInputStream): TopBoxHeader? {
    val h8 = ByteArray(8)
    val first = inp.read()
    if (first < 0) return null
    h8[0] = first.toByte()
    var got = 1
    while (got < 8) {
        val r = inp.read(h8, got, 8 - got)
        if (r < 0) throw AmEOFException("unexpected EOF reading box header")
        got += r
    }
    var sz = h8.be32(0).toULong()
    val typ = amLatin1String(h8, 4, 4)
    if (sz == 1uL) {
        val h16 = ByteArray(16)
        h8.copyInto(h16, 0, 0, 8)
        var g = 8
        while (g < 16) {
            val r = inp.read(h16, g, 16 - g)
            if (r < 0) throw AmEOFException("unexpected EOF reading 64-bit box header")
            g += r
        }
        sz = h16.be64(8)
        if (sz < 16uL) throw ClassicException("classic: invalid 64-bit box size $sz for \"$typ\"")
        return TopBoxHeader(h16, typ, sz)
    }
    if (sz != 0uL && sz < 8uL) throw ClassicException("classic: invalid box size $sz for \"$typ\"")
    return TopBoxHeader(h8, typ, sz)
}

private fun readTopBoxHeader(raf: AmRandomAccessFile): TopBoxHeader? {
    val h8 = ByteArray(8)
    val first = raf.read()
    if (first < 0) return null
    h8[0] = first.toByte()
    raf.readFully(h8, 1, 7)
    var sz = h8.be32(0).toULong()
    val typ = amLatin1String(h8, 4, 4)
    if (sz == 1uL) {
        val h16 = ByteArray(16)
        h8.copyInto(h16, 0, 0, 8)
        raf.readFully(h16, 8, 8)
        sz = h16.be64(8)
        if (sz < 16uL) throw ClassicException("classic: invalid 64-bit box size $sz for \"$typ\"")
        return TopBoxHeader(h16, typ, sz)
    }
    if (sz != 0uL && sz < 8uL) throw ClassicException("classic: invalid box size $sz for \"$typ\"")
    return TopBoxHeader(h8, typ, sz)
}

private fun readFully(inp: AmInputStream, buf: ByteArray, off: Int = 0, len: Int = buf.size): Int {
    var got = 0
    while (got < len) {
        val r = inp.read(buf, off + got, len - got)
        if (r < 0) throw AmEOFException("unexpected EOF")
        got += r
    }
    return got
}

private fun readUpTo(inp: AmInputStream, limit: Long, out: AmByteArrayOutputStream): Long {
    val buf = ByteArray(STREAM_COPY_BUFFER_BYTES)
    var total = 0L
    while (total < limit) {
        val step = minOf(buf.size.toLong(), limit - total).toInt()
        val r = inp.read(buf, 0, step)
        if (r < 0) break
        out.write(buf, 0, r)
        total += r
    }
    return total
}

private fun copyExact(
    inp: AmInputStream, out: AmOutputStream, n0: Long, buf: ByteArray, written: LongArray, onProgress: ((Long) -> Unit)?,
) {
    var n = n0
    while (n > 0) {
        val step = minOf(buf.size.toLong(), n).toInt()
        val nr = inp.read(buf, 0, step)
        if (nr < 0) throw AmEOFException("unexpected EOF")
        if (nr > 0) {
            out.write(buf, 0, nr)
            n -= nr
            written[0] += nr
            onProgress?.invoke(written[0])
        }
    }
}

/** Decrypts a non-fragmented Classic MP4/M4V/M4P stream from input into output. */
fun decryptMp4Stream(
    input: AmInputStream, output: AmOutputStream, keysByTrack: Map<String, TrackKey>,
    opts: DecryptStreamOptions = DecryptStreamOptions(),
): DecryptStats = decryptMp4Stream(input, output, keysByTrack, opts, null)

/**
 * Variant accepting a AmRandomAccessFile for the O(moov) tail-moov path when mdat precedes moov.
 * When seekable is null, tail-moov containers are buffered up to opts.maxTailBytes (default 256 MiB).
 */
fun decryptMp4Stream(
    input: AmInputStream, output: AmOutputStream, keysByTrack: Map<String, TrackKey>,
    opts: DecryptStreamOptions, seekable: AmRandomAccessFile?,
): DecryptStats {
    val maxMoov = if (opts.maxMoovBytes <= 0) DEFAULT_MAX_MOOV_BYTES else opts.maxMoovBytes
    val maxTail = if (opts.maxTailBytes <= 0) DEFAULT_MAX_TAIL_BYTES else opts.maxTailBytes
    val br = input
    val prefix = AmByteArrayOutputStream()
    var sawMdat = false
    var sawMoov = false
    while (true) {
        val h = readTopBoxHeader(br) ?: break
        if (h.typ == "mdat") {
            sawMdat = true
            if (seekable != null) return decryptTailMoovSeekable(seekable, output, keysByTrack, opts, maxMoov)
            return decryptTailMoovBuffered(br, prefix.toByteArray(), h.hdr, output, keysByTrack, opts, maxTail)
        }
        if (h.size == 0uL) {
            val limit = maxMoov - prefix.size() + 1
            val rest = AmByteArrayOutputStream()
            val got = readUpTo(br, limit, rest)
            if (prefix.size().toLong() + h.hdr.size + got > maxMoov) {
                throw ClassicException("classic: pre-mdat box \"${h.typ}\" exceeds $maxMoov-byte limit")
            }
            prefix.write(h.hdr)
            prefix.write(rest.toByteArray())
            if (h.typ == "moov") sawMoov = true
            break
        }
        if (prefix.size().toLong() + h.size.toLong() > maxMoov) {
            throw ClassicException("classic: pre-mdat box \"${h.typ}\" (${h.size} bytes) exceeds $maxMoov-byte limit")
        }
        prefix.write(h.hdr)
        val payloadLen = h.size.toLong() - h.hdr.size.toLong()
        val buf = ByteArray(STREAM_COPY_BUFFER_BYTES)
        copyToStream(br, prefix, payloadLen, buf)
        if (h.typ == "moov") { sawMoov = true; break }
    }
    if (!sawMoov || sawMdat) throw ClassicException("classic: no moov box in classic media container")
    val prefixBytes = prefix.toByteArray()
    val moovEnd = prefixBytes.size.toLong()
    val plan = buildStreamDecryptionPlan(prefixBytes, keysByTrack, 0uL)
    for (s in plan.samples) {
        if (s.offset < moovEnd) throw ClassicException("classic: encrypted sample at offset ${s.offset} precedes moov end $moovEnd")
    }
    var patched: MutableMap<String, Int> = linkedMapOf("mp4a" to 0, "avc1" to 0, "free" to 0)
    if (!opts.keepEncryptedBoxes) {
        patched = patchClassicCodecBoxes(prefixBytes, null, plan.decryptedTrackStarts)
        if (plan.hasAudio) {
            val n = patchClassicFtyp(prefixBytes)
            if (n > 0) patched["ftyp"] = n
        }
    }
    output.write(prefixBytes)
    var written = moovEnd
    opts.onFlush?.invoke()
    opts.onProgress?.invoke(written)
    val tracksDecrypted = LinkedHashMap<String, Int>()
    for (name in plan.expectedTrackNames) tracksDecrypted[name] = 0
    val copyBuf = ByteArray(STREAM_COPY_BUFFER_BYTES)
    val writtenRef = longArrayOf(written)
    var pos = moovEnd
    for (s in plan.samples) {
        val gap = s.offset - pos
        if (gap > 0) {
            copyExact(br, output, gap, copyBuf, writtenRef, opts.onProgress)
            pos = s.offset
        }
        if (s.size == 0L) continue
        val sampleBuf = ByteArray(s.size.toInt())
        readFully(br, sampleBuf)
        if (s.cipher.isVideo) {
            if (decryptOneVideoSample(sampleBuf, s.cipher.key, s.cipher.iv)) {
                tracksDecrypted[s.cipher.name] = tracksDecrypted.getValue(s.cipher.name) + 1
            }
        } else {
            val nblk = (sampleBuf.size / 16) * 16
            if (nblk > 0) {
                aesCbcDecryptInPlace(s.cipher.key, s.cipher.iv, sampleBuf, 0, nblk)
                tracksDecrypted[s.cipher.name] = tracksDecrypted.getValue(s.cipher.name) + 1
            }
        }
        output.write(sampleBuf)
        pos += s.size
        written += s.size
        writtenRef[0] = written
        opts.onProgress?.invoke(written)
    }
    while (true) {
        val nr = br.read(copyBuf)
        if (nr < 0) break
        if (nr > 0) {
            output.write(copyBuf, 0, nr)
            written += nr
            writtenRef[0] = written
            opts.onProgress?.invoke(written)
        }
    }
    val stats = DecryptStats()
    stats.tracksDecrypted.putAll(tracksDecrypted)
    stats.boxesPatched.putAll(patched)
    stats.trackCodecs = inspectTrackCodecs(prefixBytes)
    stats.totalBytes = written.toInt()
    stats.headFaststart = true
    return stats
}

private fun copyToStream(inp: AmInputStream, out: AmOutputStream, n0: Long, buf: ByteArray) {
    var n = n0
    while (n > 0) {
        val step = minOf(buf.size.toLong(), n).toInt()
        val nr = inp.read(buf, 0, step)
        if (nr < 0) throw AmEOFException("unexpected EOF")
        if (nr > 0) { out.write(buf, 0, nr); n -= nr }
    }
}

private fun decryptTailMoovBuffered(
    br: AmInputStream, prefix: ByteArray, mdatHdr: ByteArray, w: AmOutputStream,
    keysByTrack: Map<String, TrackKey>, opts: DecryptStreamOptions, maxTail: Long,
): DecryptStats {
    val all = AmByteArrayOutputStream()
    all.write(prefix)
    all.write(mdatHdr)
    val rem = maxTail - all.size().toLong()
    if (rem < 0) throw ClassicException("classic: tail-moov container exceeds $maxTail-byte limit")
    val n = readUpTo(br, rem + 1, all)
    if (n > rem) throw ClassicException("classic: tail-moov container exceeds $maxTail-byte limit")
    val (plain, stats) = decryptMP4InPlace(all.toByteArray(), keysByTrack, !opts.keepEncryptedBoxes)
    w.write(plain)
    opts.onFlush?.invoke()
    opts.onProgress?.invoke(plain.size.toLong())
    return stats
}

private class PatchRegion(val start: Long, val end: Long, val data: ByteArray?, val sample: StreamSample?)

private fun decryptTailMoovSeekable(
    raf: AmRandomAccessFile, w: AmOutputStream, keysByTrack: Map<String, TrackKey>, opts: DecryptStreamOptions, maxMoov: Long,
): DecryptStats {
    val fileSize = raf.length()
    var ftypStart = -1L
    var ftypEnd = -1L
    var moovStart = -1L
    var moovEnd = -1L
    var off = 0L
    while (off + 8 <= fileSize) {
        raf.seek(off)
        val h = readTopBoxHeader(raf) ?: break
        var sz = h.size
        if (sz == 0uL) sz = (fileSize - off).toULong()
        if (sz < h.hdr.size.toULong() || sz > (fileSize - off).toULong()) {
            throw ClassicException("classic: invalid box \"${h.typ}\" size $sz at offset $off")
        }
        val end = off + sz.toLong()
        if (h.typ == "ftyp" && ftypStart < 0) { ftypStart = off; ftypEnd = end }
        if (h.typ == "moov" && moovStart < 0) { moovStart = off; moovEnd = end }
        off = end
    }
    if (moovStart < 0) throw ClassicException("classic: no moov box in classic media container")
    val moovSize = moovEnd - moovStart
    if (moovSize > maxMoov) throw ClassicException("classic: moov box ($moovSize bytes) exceeds $maxMoov-byte limit")
    val moovBuf = ByteArray(moovSize.toInt())
    raf.seek(moovStart)
    raf.readFully(moovBuf)
    val plan = buildStreamDecryptionPlan(moovBuf, keysByTrack, fileSize.toULong())
    for (s in plan.samples) {
        if (s.offset + s.size > fileSize) {
            throw ClassicException("classic: sample offset out of container bounds (offset=${s.offset} size=${s.size})")
        }
        if (s.offset < moovEnd && s.offset + s.size > moovStart) {
            throw ClassicException("classic: encrypted sample at offset ${s.offset} overlaps moov")
        }
        if (ftypStart >= 0 && s.offset < ftypEnd && s.offset + s.size > ftypStart) {
            throw ClassicException("classic: encrypted sample at offset ${s.offset} overlaps ftyp")
        }
    }
    var ftypBuf: ByteArray? = null
    if (ftypStart >= 0 && ftypEnd - ftypStart <= maxMoov) {
        ftypBuf = ByteArray((ftypEnd - ftypStart).toInt())
        raf.seek(ftypStart)
        raf.readFully(ftypBuf)
    }
    var patched: MutableMap<String, Int> = linkedMapOf("mp4a" to 0, "avc1" to 0, "free" to 0)
    if (!opts.keepEncryptedBoxes) {
        patched = patchClassicCodecBoxes(moovBuf, null, plan.decryptedTrackStarts)
        if (plan.hasAudio && ftypBuf != null && ftypBuf.isNotEmpty()) {
            val n = patchClassicFtyp(ftypBuf)
            if (n > 0) patched["ftyp"] = n
        }
    }
    val regions = ArrayList<PatchRegion>()
    if (ftypBuf != null && ftypBuf.isNotEmpty()) regions.add(PatchRegion(ftypStart, ftypEnd, ftypBuf, null))
    regions.add(PatchRegion(moovStart, moovEnd, moovBuf, null))
    for (s in plan.samples) if (s.size > 0) regions.add(PatchRegion(s.offset, s.offset + s.size, null, s))
    regions.sortBy { it.start }
    raf.seek(0)
    val tracksDecrypted = LinkedHashMap<String, Int>()
    for (name in plan.expectedTrackNames) tracksDecrypted[name] = 0
    val copyBuf = ByteArray(STREAM_COPY_BUFFER_BYTES)
    val writtenRef = longArrayOf(0)
    var pos = 0L
    for (reg in regions) {
        val gap = reg.start - pos
        if (gap > 0) {
            copyExactRaf(raf, w, gap, copyBuf, writtenRef, opts.onProgress)
            pos = reg.start
        }
        val size = reg.end - reg.start
        if (reg.data != null) {
            skipRaf(raf, size, copyBuf)
            w.write(reg.data)
        } else {
            val sampleBuf = ByteArray(size.toInt())
            raf.readFully(sampleBuf)
            val s = reg.sample!!
            if (s.cipher.isVideo) {
                if (decryptOneVideoSample(sampleBuf, s.cipher.key, s.cipher.iv)) {
                    tracksDecrypted[s.cipher.name] = tracksDecrypted.getValue(s.cipher.name) + 1
                }
            } else {
                val nblk = (sampleBuf.size / 16) * 16
                if (nblk > 0) {
                    aesCbcDecryptInPlace(s.cipher.key, s.cipher.iv, sampleBuf, 0, nblk)
                    tracksDecrypted[s.cipher.name] = tracksDecrypted.getValue(s.cipher.name) + 1
                }
            }
            w.write(sampleBuf)
        }
        pos = reg.end
        writtenRef[0] += size
        opts.onProgress?.invoke(writtenRef[0])
    }
    val tail = fileSize - pos
    if (tail > 0) {
        copyExactRaf(raf, w, tail, copyBuf, writtenRef, opts.onProgress)
    }
    opts.onFlush?.invoke()
    val stats = DecryptStats()
    stats.tracksDecrypted.putAll(tracksDecrypted)
    stats.boxesPatched.putAll(patched)
    stats.trackCodecs = inspectTrackCodecs(moovBuf)
    stats.totalBytes = writtenRef[0].toInt()
    stats.headFaststart = false
    return stats
}

private fun skipRaf(raf: AmRandomAccessFile, n0: Long, buf: ByteArray) {
    var n = n0
    while (n > 0) {
        val step = minOf(buf.size.toLong(), n).toInt()
        raf.readFully(buf, 0, step)
        n -= step
    }
}

private fun copyExactRaf(
    raf: AmRandomAccessFile, out: AmOutputStream, n0: Long, buf: ByteArray, written: LongArray, onProgress: ((Long) -> Unit)?,
) {
    var n = n0
    while (n > 0) {
        val step = minOf(buf.size.toLong(), n).toInt()
        raf.readFully(buf, 0, step)
        out.write(buf, 0, step)
        n -= step
        written[0] += step
        onProgress?.invoke(written[0])
    }
}

/** InspectTrackCodecs returns each track handler's sample entry 4CC tags. */
fun inspectTrackCodecs(data: ByteArray): Map<String, List<String>> {
    val out = LinkedHashMap<String, MutableList<String>>()
    val tracks = try { listClassicTracks(data) } catch (e: ClassicException) { return out }
    for (tr in tracks) {
        val stsd = findRawBox(data, tr.stbl.payload, tr.stbl.end, "stsd") ?: continue
        if (stsd.payload + 8 > stsd.end) continue
        val entryCount = data.be32(stsd.payload + 4).toInt()
        var seen = 0
        for (e in iterRawBoxes(data, stsd.payload + 8, stsd.end)) {
            if (seen >= entryCount) break
            seen++
            out.getOrPut(tr.handler) { ArrayList() }.add(e.typ)
        }
    }
    return out
}
