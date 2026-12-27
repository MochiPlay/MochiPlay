package dev.mochiplay.applemusic.classic

import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amAsciiBytes
import dev.mochiplay.applemusic.internal.platform.amHex
import dev.mochiplay.applemusic.internal.platform.amHexUpper
import dev.mochiplay.applemusic.internal.platform.amLatin1String
import dev.mochiplay.applemusic.internal.platform.amSynchronized

import dev.mochiplay.applemusic.internal.platform.AmByteArrayOutputStream
import dev.mochiplay.applemusic.internal.platform.AmBigInt
import dev.mochiplay.applemusic.internal.platform.amBigIntFromHex
import dev.mochiplay.applemusic.internal.platform.amBigIntFromString
import dev.mochiplay.applemusic.internal.platform.amBigIntModPow
import dev.mochiplay.applemusic.internal.platform.amBigIntOf
import dev.mochiplay.applemusic.internal.platform.amBigIntPositive
import dev.mochiplay.applemusic.internal.platform.amBigIntToFixed
import dev.mochiplay.applemusic.internal.platform.amBigIntToUnsignedBytes
import dev.mochiplay.applemusic.internal.platform.amBigIntLow64

internal const val DEFAULT_FMP4_TARGET_SEGMENT_NANOS: Long = 4_000_000_000L
internal const val DEFAULT_FMP4_MAX_SEGMENT_BYTES: Long = 64L shl 20
internal const val FMP4_COALESCE_GAP_BYTES: Long = 256L shl 10

/** Configures [openFMP4Segmenter]. Durations are in nanoseconds (Go time.Duration). */
class FMP4Options(
    val initialProbeBytes: Long = 0L,
    val maxMoovBytes: Long = 0L,
    val targetSegmentDurNanos: Long = 0L,
    val maxSegmentBytes: Long = 0L,
) {
    val targetSegmentDur: Long get() = targetSegmentDurNanos
}

/** Describes one keyframe-aligned fMP4 segment pair on the movie presentation timeline. */
class FMP4SegmentInfo(
    val index: Int,
    val startNanos: Long,
    val durationNanos: Long,
    val videoSampleStart: Int,
    val videoSampleCount: Int,
    val audioSampleStart: Int,
    val audioSampleCount: Int,
)

internal class Fmp4TrackSample(
    val offset: Long, val size: Long, val decodeTime: ULong, val pts: Long,
    val dur: UInt, val cto: Int, val isSync: Boolean,
)

internal class Fmp4EditTiming(val emptyDelayTicks: ULong, val mediaTimeOffset: ULong)

internal class Fmp4TrackPlan(
    val timescale: UInt,
    val totalDur: ULong,
    val presDur: ULong,
    val mimeType: String,
    val initBytes: ByteArray,
    val samples: List<Fmp4TrackSample>,
    val cipher: StreamSampleCipher?,
    val hasSignedCTO: Boolean,
)

internal class Fmp4ParseException(message: String) : Exception(message)

// ---------------------------------------------------------------------------
// Minimal ISO-BMFF moov parser sufficient for the mp4ff structures used above.
// ---------------------------------------------------------------------------

internal class ParsedMvhd(val timescale: UInt)

internal class ParsedTkhd(val width: UInt, val height: UInt)

internal class ParsedElstEntry(val segmentDuration: ULong, val mediaTime: Long, val mediaRateInteger: Int, val mediaRateFraction: Int)

internal class ParsedElst(val version: Int, val flags: Int, val entries: List<ParsedElstEntry>)

internal class ParsedMdhd(val timescale: UInt, val language: String)

internal class ParsedSttsEntry(val count: UInt, val delta: UInt)

internal class ParsedCtts(val version: Int, val counts: List<UInt>, val offsets: List<Int>)

internal class ParsedStss(val sampleNumbers: List<UInt>)

internal class ParsedStsc(val entryIds: List<UInt>)

internal class ParsedSampleEntry(
    val typ: String,
    val isVideo: Boolean,
    val width: Int,
    val height: Int,
    val horizResolution: UInt,
    val vertResolution: UInt,
    val frameCount: Int,
    val depth: Int,
    val channelCount: Int,
    val sampleSize: Int,
    val sampleRate: UInt,
    val children: List<RawBox>,
    val source: RawBox,
)

internal class ParsedTrak(
    val tkhd: ParsedTkhd?,
    val elsts: List<ParsedElst>,
    val hasEdts: Boolean,
    val mdhd: ParsedMdhd?,
    val handler: String,
    val entries: List<ParsedSampleEntry>,
    val stts: List<ParsedSttsEntry>?,
    val ctts: ParsedCtts?,
    val stss: ParsedStss?,
    val stsc: ParsedStsc?,
    val stblBox: RawBox,
)

private fun needBytes(data: ByteArray, off: Int, len: Int, msg: String) {
    if (off < 0 || len < 0 || off + len > data.size || off + len < off) throw ClassicException(msg)
}

internal fun parseMp4Moov(moov: ByteArray): Pair<ParsedMvhd, List<ParsedTrak>> {
    val moovBox = findRawBox(moov, 0, moov.size, "moov") ?: throw ClassicException("classic: decoded header is not a moov box")
    var mvhd: ParsedMvhd? = null
    val traks = ArrayList<ParsedTrak>()
    for (b in iterRawBoxes(moov, moovBox.payload, moovBox.end)) {
        when (b.typ) {
            "mvhd" -> {
                needBytes(moov, b.payload, 24, "classic: truncated mvhd box")
                val version = moov[b.payload].toInt() and 0xFF
                val ts = if (version == 1) {
                    needBytes(moov, b.payload, 24, "classic: truncated mvhd box")
                    moov.be32(b.payload + 20)
                } else moov.be32(b.payload + 12)
                mvhd = ParsedMvhd(ts)
            }
            "trak" -> traks.add(parseTrak(moov, b))
        }
    }
    return (mvhd ?: ParsedMvhd(0u)) to traks
}

private fun parseTrak(moov: ByteArray, trak: RawBox): ParsedTrak {
    var tkhd: ParsedTkhd? = null
    var mdhd: ParsedMdhd? = null
    var handler = ""
    var entries: List<ParsedSampleEntry> = emptyList()
    var stts: List<ParsedSttsEntry>? = null
    var ctts: ParsedCtts? = null
    var stss: ParsedStss? = null
    var stsc: ParsedStsc? = null
    var stblBox: RawBox? = null
    var hasEdts = false
    val elsts = ArrayList<ParsedElst>()
    for (child in iterRawBoxes(moov, trak.payload, trak.end)) {
        when (child.typ) {
            "tkhd" -> {
                needBytes(moov, child.payload, 84, "classic: truncated tkhd box")
                val version = moov[child.payload].toInt() and 0xFF
                if (version == 0) {
                    tkhd = ParsedTkhd(moov.be32(child.payload + 76), moov.be32(child.payload + 80))
                } else {
                    needBytes(moov, child.payload, 96, "classic: truncated tkhd box")
                    tkhd = ParsedTkhd(moov.be32(child.payload + 88), moov.be32(child.payload + 92))
                }
            }
            "edts" -> {
                hasEdts = true
                for (e in iterRawBoxes(moov, child.payload, child.end)) {
                    if (e.typ == "elst") elsts.add(parseElst(moov, e))
                }
            }
            "mdia" -> {
                for (m in iterRawBoxes(moov, child.payload, child.end)) {
                    when (m.typ) {
                        "mdhd" -> {
                            needBytes(moov, m.payload, 24, "classic: truncated mdhd box")
                            val version = moov[m.payload].toInt() and 0xFF
                            val timescale: UInt
                            val langOff: Int
                            if (version == 1) {
                                needBytes(moov, m.payload, 36, "classic: truncated mdhd box")
                                timescale = moov.be32(m.payload + 20)
                                langOff = 32
                            } else {
                                timescale = moov.be32(m.payload + 12)
                                langOff = 20
                            }
                            val lang = ((moov[langOff + m.payload].toInt() and 0xFF) shl 8) or (moov[langOff + m.payload + 1].toInt() and 0xFF)
                            val a = ((lang shr 10) and 0x1F) + 0x60
                            val bb = ((lang shr 5) and 0x1F) + 0x60
                            val cc = (lang and 0x1F) + 0x60
                            mdhd = ParsedMdhd(timescale, charArrayOf(a.toChar(), bb.toChar(), cc.toChar()).concatToString())
                        }
                        "hdlr" -> {
                            needBytes(moov, m.payload, 12, "classic: truncated hdlr box")
                            handler = amLatin1String(moov, m.payload + 8, 4)
                        }
                        "minf" -> {
                            for (mi in iterRawBoxes(moov, m.payload, m.end)) {
                                if (mi.typ != "stbl") continue
                                stblBox = mi
                                for (sb in iterRawBoxes(moov, mi.payload, mi.end)) {
                                    when (sb.typ) {
                                        "stsd" -> entries = parseStsd(moov, sb, handler)
                                        "stts" -> stts = parseStts(moov, sb)
                                        "ctts" -> ctts = parseCtts(moov, sb)
                                        "stss" -> stss = parseStss(moov, sb)
                                        "stsc" -> stsc = parseStsc(moov, sb)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    return ParsedTrak(tkhd, elsts, hasEdts, mdhd, handler, entries, stts, ctts, stss, stsc,
        stblBox ?: RawBox("stbl", 0, 0, 0))
}

private fun parseElst(moov: ByteArray, box: RawBox): ParsedElst {
    needBytes(moov, box.payload, 12, "classic: truncated elst box")
    val version = moov[box.payload].toInt() and 0xFF
    val flags = (moov[box.payload + 1].toInt() and 0xFF) shl 16 or ((moov[box.payload + 2].toInt() and 0xFF) shl 8) or (moov[box.payload + 3].toInt() and 0xFF)
    val count = moov.be32(box.payload + 4).toInt()
    val entries = ArrayList<ParsedElstEntry>(count)
    var off = box.payload + 8
    for (i in 0 until count) {
        if (version == 1) {
            needBytes(moov, off, 20, "classic: truncated elst box")
            entries.add(ParsedElstEntry(moov.be64(off), moov.be64(off + 8).toLong(), moov.be16Signed(off + 16), moov.be16Signed(off + 18)))
            off += 20
        } else {
            needBytes(moov, off, 12, "classic: truncated elst box")
            entries.add(ParsedElstEntry(moov.be32(off).toULong(), moov.be32(off + 4).toInt().toLong(), moov.be16Signed(off + 8), moov.be16Signed(off + 10)))
            off += 12
        }
    }
    return ParsedElst(version, flags, entries)
}

private fun ByteArray.be16Signed(off: Int): Int = (((this[off].toInt() and 0xFF) shl 8) or (this[off + 1].toInt() and 0xFF)).toShort().toInt()

private fun parseStts(moov: ByteArray, box: RawBox): List<ParsedSttsEntry> {
    needBytes(moov, box.payload, 8, "classic: truncated stts box")
    val count = moov.be32(box.payload + 4).toInt()
    needBytes(moov, box.payload + 8, count * 8, "classic: truncated stts box")
    val out = ArrayList<ParsedSttsEntry>(count)
    for (i in 0 until count) {
        val o = box.payload + 8 + i * 8
        out.add(ParsedSttsEntry(moov.be32(o), moov.be32(o + 4)))
    }
    return out
}

private fun parseCtts(moov: ByteArray, box: RawBox): ParsedCtts {
    needBytes(moov, box.payload, 8, "classic: truncated ctts box")
    val version = moov[box.payload].toInt() and 0xFF
    val count = moov.be32(box.payload + 4).toInt()
    needBytes(moov, box.payload + 8, count * 8, "classic: truncated ctts box")
    val counts = ArrayList<UInt>(count)
    val offsets = ArrayList<Int>(count)
    for (i in 0 until count) {
        val o = box.payload + 8 + i * 8
        counts.add(moov.be32(o))
        offsets.add(moov.be32(o + 4).toInt())
    }
    return ParsedCtts(version, counts, offsets)
}

private fun parseStss(moov: ByteArray, box: RawBox): ParsedStss {
    needBytes(moov, box.payload, 8, "classic: truncated stss box")
    val count = moov.be32(box.payload + 4).toInt()
    needBytes(moov, box.payload + 8, count * 4, "classic: truncated stss box")
    val nums = ArrayList<UInt>(count)
    for (i in 0 until count) nums.add(moov.be32(box.payload + 8 + i * 4))
    return ParsedStss(nums)
}

private fun parseStsc(moov: ByteArray, box: RawBox): ParsedStsc {
    needBytes(moov, box.payload, 8, "classic: truncated stsc box")
    val count = moov.be32(box.payload + 4).toInt()
    needBytes(moov, box.payload + 8, count * 12, "classic: truncated stsc box")
    val ids = ArrayList<UInt>(count)
    for (i in 0 until count) ids.add(moov.be32(box.payload + 8 + i * 12 + 8))
    return ParsedStsc(ids)
}

private fun parseStsd(moov: ByteArray, box: RawBox, handler: String): List<ParsedSampleEntry> {
    if (box.payload + 8 > box.end) return emptyList()
    val entryCount = moov.be32(box.payload + 4).toInt()
    val out = ArrayList<ParsedSampleEntry>()
    var seen = 0
    for (e in iterRawBoxes(moov, box.payload + 8, box.end)) {
        if (seen >= entryCount) break
        seen++
        val isVideo = handler == "vide"
        val children = classicSampleEntryChildren(moov, handler, e.payload, e.end)
        if (isVideo) {
            needBytes(moov, e.payload, 78, "classic: truncated visual sample entry")
            val width = ((moov[e.payload + 24].toInt() and 0xFF) shl 8) or (moov[e.payload + 25].toInt() and 0xFF)
            val height = ((moov[e.payload + 26].toInt() and 0xFF) shl 8) or (moov[e.payload + 27].toInt() and 0xFF)
            val horiz = moov.be32(e.payload + 28)
            val vert = moov.be32(e.payload + 32)
            val frameCount = ((moov[e.payload + 40].toInt() and 0xFF) shl 8) or (moov[e.payload + 41].toInt() and 0xFF)
            val depth = ((moov[e.payload + 74].toInt() and 0xFF) shl 8) or (moov[e.payload + 75].toInt() and 0xFF)
            out.add(ParsedSampleEntry(e.typ, true, width, height, horiz, vert, frameCount, depth, 0, 0, 0u, children, e))
        } else {
            needBytes(moov, e.payload, 28, "classic: truncated audio sample entry")
            val version = ((moov[e.payload + 8].toInt() and 0xFF) shl 8) or (moov[e.payload + 9].toInt() and 0xFF)
            var base = 28
            when (version) {
                1 -> base = 44
                2 -> base = 64
            }
            // Prefer children parsed by classicSampleEntryChildren; fall back to version-specific base.
            var kids = children
            if (kids.isEmpty() && base != 28) {
                kids = classicSampleEntryChildren(moov, handler, e.payload, e.end)
            }
            val channelCount = ((moov[e.payload + 16].toInt() and 0xFF) shl 8) or (moov[e.payload + 17].toInt() and 0xFF)
            val sampleSize = ((moov[e.payload + 18].toInt() and 0xFF) shl 8) or (moov[e.payload + 19].toInt() and 0xFF)
            val sampleRate = moov.be32(e.payload + 24) shr 16
            out.add(ParsedSampleEntry(e.typ, false, 0, 0, 0u, 0u, 0, 0, channelCount, sampleSize, sampleRate, kids, e))
        }
    }
    return out
}

// ---------------------------------------------------------------------------
// fMP4 planning, init segment generation, fragment encoding.
// ---------------------------------------------------------------------------

private fun parseTrackEditTiming(trak: ParsedTrak, trackTimescale: UInt, mvhdTimescale: UInt): Pair<Fmp4EditTiming, ParsedElst?> {
    if (!trak.hasEdts || trak.elsts.isEmpty() || trak.elsts[0].entries.isEmpty()) return Fmp4EditTiming(0uL, 0uL) to null
    if (trak.elsts.size > 1) throw ClassicException("classic: multiple elst boxes in track edts are not supported for MSE fMP4")
    val src = trak.elsts[0]
    val entries = src.entries
    var timing = Fmp4EditTiming(0uL, 0uL)
    val outEntries = ArrayList<ParsedElstEntry>()
    when (entries.size) {
        1 -> {
            val e = entries[0]
            if (e.mediaTime < 0 || e.mediaRateInteger != 1 || e.mediaRateFraction != 0) {
                throw ClassicException("classic: unsupported single elst entry (mediaTime=${e.mediaTime} rate=${e.mediaRateInteger}.${e.mediaRateFraction})")
            }
            timing = Fmp4EditTiming(0uL, e.mediaTime.toULong())
            outEntries.add(ParsedElstEntry(0uL, e.mediaTime, e.mediaRateInteger, e.mediaRateFraction))
        }
        2 -> {
            val e0 = entries[0]
            val e1 = entries[1]
            if (e0.mediaTime != -1L || e0.segmentDuration == 0uL) {
                throw ClassicException("classic: unsupported multi-entry elst (first entry mediaTime=${e0.mediaTime} segDur=${e0.segmentDuration})")
            }
            if (e1.mediaTime < 0 || e1.mediaRateInteger != 1 || e1.mediaRateFraction != 0) {
                throw ClassicException("classic: unsupported second elst entry (mediaTime=${e1.mediaTime} rate=${e1.mediaRateInteger}.${e1.mediaRateFraction})")
            }
            val scale = if (mvhdTimescale == 0u) trackTimescale else mvhdTimescale
            val delay = rescaleUint64(e0.segmentDuration, scale, trackTimescale)
            timing = Fmp4EditTiming(delay, e1.mediaTime.toULong())
            outEntries.add(e0)
            outEntries.add(ParsedElstEntry(0uL, e1.mediaTime, e1.mediaRateInteger, e1.mediaRateFraction))
        }
        else -> throw ClassicException("classic: edit list with ${entries.size} entries is not supported for MSE fMP4")
    }
    return timing to ParsedElst(src.version, src.flags, outEntries)
}

private fun resolveTrackSampleDescriptionIndex(trak: ParsedTrak): Int {
    if (trak.entries.isEmpty()) throw ClassicException("stsd has no sample entries")
    val stsc = trak.stsc
    if (stsc == null || stsc.entryIds.isEmpty()) return 0
    var chosen = 0u
    for (id in stsc.entryIds) {
        if (id == 0u || id.toLong() > trak.entries.size) {
            throw ClassicException("stsc references invalid sample_description_index $id (stsd count=${trak.entries.size})")
        }
        if (chosen == 0u) chosen = id
        else if (chosen != id) throw ClassicException("multiple sample_description_index values ($chosen, $id) in one track are not supported for fMP4")
    }
    if (chosen == 0u) return 0
    return (chosen - 1u).toInt()
}

private fun sttsSampleDurations(stts: List<ParsedSttsEntry>, nr: Int): UIntArray {
    val durs = ArrayList<UInt>(nr)
    for (e in stts) {
        if (durs.size.toLong() + e.count.toLong() > nr.toLong()) {
            throw ClassicException("stts covers more than the $nr declared samples")
        }
        for (j in 0u until e.count) durs.add(e.delta)
    }
    if (durs.size != nr) throw ClassicException("stts covers ${durs.size} samples, not the $nr declared")
    return UIntArray(nr) { durs[it] }
}

private fun cttsCompositionOffsets(ctts: ParsedCtts, nr: Int): IntArray {
    val ctss = IntArray(nr)
    val count = ctts.counts.size
    if (count == 0) {
        if (nr == 0) return ctss
        throw ClassicException("ctts covers 0 samples, not the $nr declared")
    }
    val endSampleNr = UIntArray(count + 1)
    var end = 0u
    endSampleNr[0] = 0u
    for (i in 0 until count) {
        end += ctts.counts[i]
        endSampleNr[i + 1] = end
    }
    if (endSampleNr[count] != nr.toUInt()) {
        throw ClassicException("ctts covers ${endSampleNr[count]} samples, not the $nr declared")
    }
    for (i in 0 until count) {
        if (endSampleNr[i] > endSampleNr[i + 1] || endSampleNr[i + 1] > nr.toUInt()) {
            throw ClassicException("ctts entry ${i + 1} covers samples (${endSampleNr[i]}, ${endSampleNr[i + 1]}], outside the $nr declared samples")
        }
        var n = endSampleNr[i]
        while (n < endSampleNr[i + 1]) {
            ctss[n.toInt()] = ctts.offsets[i]
            n++
        }
    }
    return ctss
}

private fun stssSampleIsSync(stss: ParsedStss, nr: Int): BooleanArray {
    val sync = BooleanArray(nr)
    for (sampleNr in stss.sampleNumbers) {
        if (sampleNr < 1u || sampleNr.toLong() > nr.toLong()) {
            throw ClassicException("stss entry $sampleNr outside the $nr declared samples")
        }
        sync[(sampleNr - 1u).toInt()] = true
    }
    return sync
}

private fun buildFMP4TrackPlan(
    trak: ParsedTrak, spans: List<SampleSpan>, sc: StreamSampleCipher?, isVideo: Boolean, mvhdTimescale: UInt,
): Triple<Fmp4TrackPlan, Int, Int> {
    if (spans.isEmpty()) throw ClassicException("track has no samples")
    if (trak.mdhd == null || trak.stts == null) throw ClassicException("track missing stts or stsd")
    val timescale = trak.mdhd.timescale
    if (timescale == 0u) throw ClassicException("track timescale is zero")
    val (editTiming, fragElst) = parseTrackEditTiming(trak, timescale, mvhdTimescale)
    val descIdx = resolveTrackSampleDescriptionIndex(trak)
    val nr = spans.size
    val durs = try { sttsSampleDurations(trak.stts!!, nr) } catch (e: ClassicException) {
        throw ClassicException("stts durations: ${e.message}")
    }
    var ctos: IntArray? = null
    var hasSignedCTO = false
    if (trak.ctts != null) {
        ctos = try { cttsCompositionOffsets(trak.ctts, nr) } catch (e: ClassicException) {
            throw ClassicException("ctts offsets: ${e.message}")
        }
        for (off in ctos) {
            if (trak.ctts.version == 0 && off < 0) {
                throw ClassicException("classic: unsigned ctts v0 composition offset exceeds signed int32 range")
            }
            if (off < 0) hasSignedCTO = true
        }
    }
    var syncMap: BooleanArray? = null
    if (isVideo && trak.stss != null) {
        syncMap = try { stssSampleIsSync(trak.stss, nr) } catch (e: ClassicException) {
            throw ClassicException("stss sync samples: ${e.message}")
        }
        if (syncMap.isNotEmpty() && !syncMap[0]) throw ClassicException("classic: video track does not start with a sync sample")
    }
    val samples = ArrayList<Fmp4TrackSample>(nr)
    var decTime = 0uL
    var maxPresEnd = 0L
    for (i in 0 until nr) {
        val sp = spans[i]
        if (sp.size > MAX_STREAM_SAMPLE_BYTES) {
            throw ClassicException("sample $i size ${sp.size} exceeds limit $MAX_STREAM_SAMPLE_BYTES")
        }
        val cto = if (ctos != null && i < ctos.size) ctos[i] else 0
        val isSync = if (isVideo && syncMap != null) syncMap[i] else true
        val pts = decTime.toLong() + cto.toLong() - editTiming.mediaTimeOffset.toLong() + editTiming.emptyDelayTicks.toLong()
        val end = pts + durs[i].toLong()
        if (end > maxPresEnd) maxPresEnd = end
        samples.add(Fmp4TrackSample(sp.offset, sp.size, decTime, pts, durs[i], cto, isSync))
        decTime += durs[i].toULong()
    }
    val presDur = if (maxPresEnd > 0) maxPresEnd.toULong() else 0uL
    val built = buildSingleTrackInit(trak, descIdx, isVideo, timescale, presDur, hasSignedCTO, fragElst, mvhdTimescale)
    return Triple(
        Fmp4TrackPlan(timescale, decTime, presDur, built.mimeType, built.initBytes, samples, sc, hasSignedCTO),
        built.width, built.height,
    )
}

private class BuiltInit(val initBytes: ByteArray, val mimeType: String, val width: Int, val height: Int)

private fun buildSingleTrackInit(
    srcTrak: ParsedTrak, descIdx: Int, isVideo: Boolean, timescale: UInt, presTrackDur: ULong,
    hasSignedCTO: Boolean, fragElst: ParsedElst?, mvhdTimescaleIn: UInt,
): BuiltInit {
    if (descIdx < 0 || descIdx >= srcTrak.entries.size) throw ClassicException("stsd missing referenced sample entry")
    val srcEntry = srcTrak.entries[descIdx]
    var width = 0
    var height = 0
    val mimeType: String
    val entryBytes: ByteArray
    if (isVideo) {
        if (!srcEntry.isVideo) throw ClassicException("unexpected video sample entry type ${srcEntry.typ}")
        width = srcEntry.width
        height = srcEntry.height
        mimeType = visualMIMEType(srcEntry)
        entryBytes = buildSanitizedVisualEntry(srcEntry)
    } else {
        if (srcEntry.isVideo) throw ClassicException("unexpected audio sample entry type ${srcEntry.typ}")
        val clean = sanitizeAudioEntry(srcEntry)
        mimeType = audioMIMEType(clean)
        entryBytes = buildSanitizedAudioEntry(clean)
    }

    val mvhdTimescale = if (mvhdTimescaleIn > 0u) mvhdTimescaleIn else timescale
    val lang = if (srcTrak.mdhd != null && srcTrak.mdhd.language.isNotEmpty()) srcTrak.mdhd.language else "und"
    val mediaType = if (isVideo) "video" else "audio"
    val handlerType = if (isVideo) "vide" else "soun"
    val handlerName = if (isVideo) "mp4ff video handler" else "mp4ff audio handler"

    // tkhd
    var tkhdWidth = 0u
    var tkhdHeight = 0u
    if (isVideo) {
        val srcW = srcTrak.tkhd?.width ?: 0u
        val srcH = srcTrak.tkhd?.height ?: 0u
        if (srcW > 0u && srcH > 0u) {
            tkhdWidth = srcW
            tkhdHeight = srcH
            if (width == 0) width = (srcW shr 16).toInt()
            if (height == 0) height = (srcH shr 16).toInt()
        } else {
            tkhdWidth = width.toUInt() shl 16
            tkhdHeight = height.toUInt() shl 16
        }
    }
    val tkhdPayload = ByteArray(84)
    tkhdPayload.putBe32(0, 3) // flags: enabled | in_movie
    tkhdPayload.putBe32(12, 1) // track_ID
    if (!isVideo) tkhdPayload[36] = 0x01 // volume 0x0100 (hi byte)
    val unity = intArrayOf(0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000)
    for (i in unity.indices) tkhdPayload.putBe32(40 + 4 * i, unity[i])
    tkhdPayload.putBe32(76, tkhdWidth)
    tkhdPayload.putBe32(80, tkhdHeight)
    val tkhdBox = Mp4BoxWriter.box("tkhd", tkhdPayload)

    // mdhd
    val lang16 = encodeLanguage3(lang)
    val mdhd = ByteArray(24)
    mdhd.putBe32(0, 0) // version/flags
    mdhd.putBe32(12, timescale)
    mdhd.putBe16(20, lang16)
    val mdhdBox = Mp4BoxWriter.box("mdhd", mdhd)

    // hdlr
    val hdlrNameBytes = handlerName.let { amAsciiBytes(it) }
    val hdlrBody = ByteArray(24 + hdlrNameBytes.size + 1)
    hdlrBody.putBe32(4, 0) // pre_defined
    for (i in 0 until 4) hdlrBody[8 + i] = handlerType[i].code.toByte()
    hdlrNameBytes.copyInto(hdlrBody, 24)
    val hdlrBox = Mp4BoxWriter.box("hdlr", hdlrBody)

    // minf children
    val mediaHeader: ByteArray = if (isVideo) {
        val p = ByteArray(12)
        p.putBe32(0, 1) // vmhd flags=1
        Mp4BoxWriter.box("vmhd", p)
    } else {
        val p = ByteArray(8)
        Mp4BoxWriter.box("smhd", p)
    }
    val urlBox = Mp4BoxWriter.box("url ", byteArrayOf(0, 0, 0, 1))
    val drefBody = ByteArray(8 + urlBox.size)
    drefBody.putBe32(4, 1)
    urlBox.copyInto(drefBody, 8)
    val dinfBox = Mp4BoxWriter.box("dinf", Mp4BoxWriter.box("dref", drefBody))

    val stsdBody = ByteArray(8 + entryBytes.size)
    stsdBody.putBe32(4, 1)
    entryBytes.copyInto(stsdBody, 8)
    val stsdBox = Mp4BoxWriter.box("stsd", stsdBody)
    val sttsBox = Mp4BoxWriter.box("stts", ByteArray(8))
    val stscBox = Mp4BoxWriter.box("stsc", ByteArray(8))
    val stszBox = Mp4BoxWriter.box("stsz", ByteArray(12))
    val stcoBox = Mp4BoxWriter.box("stco", ByteArray(8))
    val stblBox = Mp4BoxWriter.box("stbl", listOf(stsdBox, sttsBox, stscBox, stszBox, stcoBox))
    val minfBox = Mp4BoxWriter.box("minf", listOf(mediaHeader, dinfBox, stblBox))
    val mdiaBox = Mp4BoxWriter.box("mdia", listOf(mdhdBox, hdlrBox, minfBox))
    val trakChildren = ArrayList<ByteArray>()
    trakChildren.add(tkhdBox)
    trakChildren.add(mdiaBox)
    if (fragElst != null) {
        val elstBody = ByteArray(8 + fragElst.entries.size * if (fragElst.version == 1) 20 else 12)
        elstBody.putBe32(0, (fragElst.version shl 24) or (fragElst.flags and 0xFFFFFF))
        elstBody.putBe32(4, fragElst.entries.size)
        var off = 8
        for (e in fragElst.entries) {
            if (fragElst.version == 1) {
                elstBody.putBe64(off, e.segmentDuration)
                elstBody.putBe64(off + 8, e.mediaTime.toULong())
                elstBody.putBe16(off + 16, e.mediaRateInteger and 0xFFFF)
                elstBody.putBe16(off + 18, e.mediaRateFraction and 0xFFFF)
                off += 20
            } else {
                elstBody.putBe32(off, e.segmentDuration.toUInt())
                elstBody.putBe32(off + 4, e.mediaTime.toInt())
                elstBody.putBe16(off + 8, e.mediaRateInteger and 0xFFFF)
                elstBody.putBe16(off + 10, e.mediaRateFraction and 0xFFFF)
                off += 12
            }
        }
        val elstBox = Mp4BoxWriter.box("elst", elstBody)
        trakChildren.add(Mp4BoxWriter.box("edts", elstBox))
    }
    val trakBox = Mp4BoxWriter.box("trak", trakChildren)

    // trex & mehd
    val trexBody = ByteArray(24)
    trexBody.putBe32(4, 1) // TrackID
    trexBody.putBe32(8, 1) // DefaultSampleDescriptionIndex
    val trexBox = Mp4BoxWriter.box("trex", trexBody)
    val mehdDur = rescaleUint64(presTrackDur, timescale, mvhdTimescale)
    val mehdBody = ByteArray(12)
    mehdBody.putBe32(0, 1 shl 24) // version 1
    mehdBody.putBe64(4, mehdDur)
    val mehdBox = Mp4BoxWriter.box("mehd", mehdBody)
    val mvexBox = Mp4BoxWriter.box("mvex", listOf(trexBox, mehdBox))

    // mvhd
    val mvhdBody = ByteArray(100)
    mvhdBody.putBe32(12, mvhdTimescale)
    mvhdBody.putBe32(16, 0u) // duration 0
    mvhdBody.putBe32(20, 0x00010000u)
    mvhdBody.putBe16(24, 0x0100)
    mvhdBody.putBe32(36, 0x00010000u)
    mvhdBody.putBe32(52, 0x00010000u)
    mvhdBody.putBe32(68, 0x40000000u)
    mvhdBody.putBe32(96, 2u) // next_track_ID
    val mvhdBox = Mp4BoxWriter.box("mvhd", mvhdBody)

    val moovBox = Mp4BoxWriter.box("moov", listOf(mvhdBox, mvexBox, trakBox))
    // GenerateFtyp: fragments declare DefaultBaseIsMoof, Tfdt and TrunV1(hasSignedCTO) -> iso6 level.
    // IsoBrandLevel is iso6 because Tfdt is always declared; compatible brands are [mp42, iso6].
    val ftypBody = ByteArray(16)
    "mp42".let { amAsciiBytes(it) }.copyInto(ftypBody, 0)
    ftypBody.putBe32(4, 0)
    "mp42".let { amAsciiBytes(it) }.copyInto(ftypBody, 8)
    "iso6".let { amAsciiBytes(it) }.copyInto(ftypBody, 12)
    val ftypBox = Mp4BoxWriter.box("ftyp", ftypBody)
    val out = ByteArray(ftypBox.size + moovBox.size)
    ftypBox.copyInto(out, 0)
    moovBox.copyInto(out, ftypBox.size)
    return BuiltInit(out, mimeType, width, height)
}

private fun encodeLanguage3(lang: String): Int {
    var l = 0
    val s = if (lang.length == 3) lang else "und"
    for (i in 0 until 3) {
        l = l or (((s[i].code - 0x60) and 0x1F) shl (5 * (2 - i)))
    }
    return l
}

private fun buildSanitizedVisualEntry(src: ParsedSampleEntry): ByteArray {
    val out = AmByteArrayOutputStream()
    val hdr = ByteArray(78)
    hdr[7] = 1 // data_reference_index = 1
    hdr.putBe16(24, src.width and 0xFFFF)
    hdr.putBe16(26, src.height and 0xFFFF)
    hdr.putBe32(28, if (src.horizResolution == 0u) 0x00480000u else src.horizResolution)
    hdr.putBe32(32, if (src.vertResolution == 0u) 0x00480000u else src.vertResolution)
    hdr.putBe16(40, (if (src.frameCount == 0) 1 else src.frameCount) and 0xFFFF)
    // compressor name length stays 0 (31 zero bytes)
    hdr.putBe16(74, (if (src.depth == 0) 0x0018 else src.depth) and 0xFFFF)
    hdr.putBe16(76, 0xFFFF) // ColorTableID = -1
    out.write(hdr)
    for (c in src.children) {
        if (c.typ == "free" || c.typ == "skip" || c.typ == "sinf") continue
        out.write(RawBoxBytes.of(src, c))
    }
    return Mp4BoxWriter.box(src.typ, out.toByteArray())
}

internal object RawBoxBytes {
    private val childMap = LinkedHashMap<ParsedSampleEntry, Map<RawBox, ByteArray>>()
    private val entryMap = LinkedHashMap<ParsedSampleEntry, ByteArray>()
    fun attach(entry: ParsedSampleEntry, bytes: Map<RawBox, ByteArray>) { childMap[entry] = bytes }
    fun attachRawEntry(entry: ParsedSampleEntry, bytes: ByteArray) { entryMap[entry] = bytes }
    fun rawEntry(entry: ParsedSampleEntry): ByteArray = entryMap[entry]
        ?: throw ClassicException("classic: missing parsed sample entry bytes")
    fun of(entry: ParsedSampleEntry, c: RawBox): ByteArray = childMap[entry]?.get(c)
        ?: throw ClassicException("classic: missing parsed sample entry child bytes")
}

private class CleanAudioEntry(
    val typ: String, val channelCount: Int, val sampleSize: Int, val sampleRate: UInt,
    val children: List<Pair<RawBox, ByteArray>>,
)

private fun sanitizeAudioEntry(src: ParsedSampleEntry): CleanAudioEntry =
    sanitizeAudioEntryImpl(src, RawBoxBytes.rawEntry(src))

private fun sanitizeAudioEntryImpl(src: ParsedSampleEntry, rawEntry: ByteArray): CleanAudioEntry {
    val version = ((rawEntry[8].toInt() and 0xFF) shl 8) or (rawEntry[9].toInt() and 0xFF)
    val childrenPairs = src.children.map { it to RawBoxBytes.of(src, it) }
    var clonedVersion = version
    var clonedEsds: ByteArray? = childrenPairs.firstOrNull { it.first.typ == "esds" }?.second
    var clonedChildren = childrenPairs
    var normalized = false
    if (clonedVersion != 0) {
        if (clonedEsds == null) {
            // Look for esds inside wave
            for ((box, bytes) in childrenPairs) {
                if (box.typ == "wave") {
                    val waveChildren = iterRawBoxes(bytes, 8, bytes.size)
                    val es = waveChildren.firstOrNull { it.typ == "esds" }
                    if (es != null) {
                        clonedEsds = bytes.copyOfRange(es.start, es.end)
                        // only accept safe wave: only frma/esds/terminator/entry stub/zeros
                        var safe = true
                        for (wc in waveChildren) {
                            if (wc.typ == "frma" || wc.typ == "esds" || wc.typ == "free" || wc.typ == "wave") continue
                            val s = amLatin1String(bytes, wc.start + 4, 4)
                            if (s != src.typ && s != "\u0000\u0000\u0000\u0000") { safe = false; break }
                            if (s == src.typ && wc.end - wc.start > 12) { safe = false; break }
                        }
                        if (safe) normalized = true
                    }
                }
            }
        } else {
            // Direct esds present. Ensure wave (if any) is droppable safely.
            var safe = true
            for ((box, bytes) in childrenPairs) {
                if (box.typ != "wave") continue
                val waveChildren = iterRawBoxes(bytes, 8, bytes.size)
                for (wc in waveChildren) {
                    if (wc.typ == "frma" || wc.typ == "esds") continue
                    val s = amLatin1String(bytes, wc.start + 4, 4)
                    if (s != src.typ && s != "\u0000\u0000\u0000\u0000") { safe = false; break }
                    if (s == src.typ && wc.end - wc.start > 12) { safe = false; break }
                }
            }
            if (safe) normalized = true
        }
        if (!normalized) {
            throw ClassicException("classic: QuickTime sound sample entry v$clonedVersion (\"${src.typ}\") cannot be normalized to ISO BMFF for MSE")
        }
        clonedVersion = 0
    }
    val outChildren = ArrayList<Pair<RawBox, ByteArray>>()
    var hasEsds = false
    for ((box, bytes) in childrenPairs) {
        when (box.typ) {
            "free", "skip", "sinf" -> continue
            "esds" -> { outChildren.add(box to bytes); hasEsds = true }
            "wave" -> {
                if (clonedVersion == 0 && clonedEsds != null) continue
                throw ClassicException("classic: unnormalized QuickTime wave box in audio sample entry \"${src.typ}\"")
            }
            else -> outChildren.add(box to bytes)
        }
    }
    if (!hasEsds && clonedEsds != null) {
        val esdsRaw = clonedEsds
        val fake = RawBox("esds", 0, 8, esdsRaw.size)
        outChildren.add(fake to esdsRaw)
    }
    return CleanAudioEntry(
        src.typ,
        if (src.channelCount == 0) 2 else src.channelCount,
        if (src.sampleSize == 0) 16 else src.sampleSize,
        src.sampleRate,
        outChildren,
    )
}

private fun buildSanitizedAudioEntry(clean: CleanAudioEntry): ByteArray {
    val hdr = ByteArray(28)
    hdr[7] = 1 // data_reference_index
    hdr.putBe16(16, clean.channelCount and 0xFFFF)
    hdr.putBe16(18, clean.sampleSize and 0xFFFF)
    hdr.putBe32(24, clean.sampleRate shl 16)
    val out = AmByteArrayOutputStream()
    out.write(hdr)
    for ((_, bytes) in clean.children) out.write(bytes)
    return Mp4BoxWriter.box(clean.typ, out.toByteArray())
}

internal fun visualMIMEType(vse: ParsedSampleEntry): String {
    val typ = vse.typ
    return when (typ) {
        "avc1", "avc3" -> {
            val avcc = vse.children.firstOrNull { it.typ == "avcC" }
                ?: throw ClassicException("classic: $typ sample entry missing avcC box")
            val b = RawBoxBytes.of(vse, avcc)
            if (b.size < 12) throw ClassicException("classic: $typ sample entry truncated avcC box")
            "video/mp4; codecs=\"$typ.${amHex(b[9].toInt() and 0xFF, 2)}${amHex(b[10].toInt() and 0xFF, 2)}${amHex(b[11].toInt() and 0xFF, 2)}\""
        }
        "hvc1", "hev1" -> {
            val hvcc = vse.children.firstOrNull { it.typ == "hvcC" }
                ?: throw ClassicException("classic: $typ sample entry missing hvcC box")
            "video/mp4; codecs=\"${hevcCodecString(typ, RawBoxBytes.of(vse, hvcc))}\""
        }
        else -> "video/mp4; codecs=\"$typ\""
    }
}

internal fun hevcCodecString(sampleEntry: String, hvccBox: ByteArray): String {
    if (hvccBox.size < 13) throw ClassicException("classic: $sampleEntry truncated hvcC box")
    val byte1 = hvccBox[1].toInt() and 0xFF
    val profileSpaceId = (byte1 shr 6) and 3
    val tierFlag = ((byte1 shr 5) and 1) != 0
    val profileIdc = byte1 and 0x1F
    val compat = hvccBox.be32(2)
    val cif0 = hvccBox.be64(6) and 0xFFFFFFFFFFFFuL
    val levelIdc = hvccBox[12].toInt() and 0xFF
    val profileSpace = when (profileSpaceId) {
        1 -> "A"; 2 -> "B"; 3 -> "C"; else -> ""
    }
    val tier = if (tierFlag) "H" else "L"
    val v = compat.toInt()
    val compatRev = (((v and 0xFF) shl 24) or ((v and 0xFF00) shl 8) or ((v ushr 8) and 0xFF00) or ((v ushr 24) and 0xFF)).toUInt()
    var cif = cif0
    var nrBytes = 6
    for (i in 0 until 5) {
        if ((cif and 0xFFuL) == 0uL) { cif = cif shr 8; nrBytes-- } else break
    }
    val constraints = StringBuilder()
    for (i in 0 until nrBytes) {
        val v = ((cif shr ((nrBytes - 1 - i) * 8)) and 0xFFuL).toInt()
        constraints.append(".${amHexUpper(v)}")
    }
    return "$sampleEntry.$profileSpace$profileIdc.${amHexUpper(compatRev.toInt())}.$tier$levelIdc$constraints"
}

private fun audioMIMEType(clean: CleanAudioEntry): String {
    val typ = clean.typ
    if (typ == "mp4a") {
        val esdsPair = clean.children.firstOrNull { (box, _) -> box.typ == "esds" }
            ?: throw ClassicException("classic: mp4a sample entry missing esds decoder configuration")
        val esds = parseEsdsForMime(esdsPair.second)
        val dcd = esds.decConfig ?: throw ClassicException("classic: mp4a sample entry missing esds decoder configuration")
        val oti = dcd.objectType
        if (oti == 0) throw ClassicException("classic: mp4a esds missing objectTypeIndication")
        if (oti == 0x40) {
            val asc = dcd.decSpecificConfig
            if (asc == null || asc.isEmpty()) throw ClassicException("classic: mp4a esds missing AudioSpecificConfig for MPEG-4 Audio")
            val a0 = asc[0].toInt() and 0xFF
            var aot = a0 shr 3
            if (aot == 31) {
                if (asc.size < 2) throw ClassicException("classic: truncated extended AudioObjectType in mp4a esds")
                val a1 = asc[1].toInt() and 0xFF
                aot = 32 + (((a0 and 0x07) shl 3) or (a1 shr 5))
            }
            if (aot <= 0) throw ClassicException("classic: invalid AudioObjectType 0 in mp4a esds")
            return "audio/mp4; codecs=\"mp4a.40.$aot\""
        }
        return "audio/mp4; codecs=\"mp4a.${amHexUpper(oti, 2)}\""
    }
    return "audio/mp4; codecs=\"$typ\""
}

private class EsdsInfo(val decConfig: DecConfigInfo?)

private class DecConfigInfo(val objectType: Int, val decSpecificConfig: ByteArray?)

private fun readDescriptorHeader(data: ByteArray, start: Int, end: Int): Pair<Int, Int>? {
    var pos = start
    if (pos >= end) return null
    pos++ // tag
    if (pos >= end) return null
    var len = 0
    var count = 0
    while (pos < end && count < 4) {
        val b = data[pos++].toInt() and 0xFF
        len = (len shl 7) or (b and 0x7F)
        count++
        if ((b and 0x80) == 0) break
    }
    return (pos to len)
}

private fun parseEsdsForMime(box: ByteArray): EsdsInfo {
    if (box.size < 8 + 4) throw ClassicException("classic: truncated esds box")
    var pos = 8 + 4 // skip box header and version/flags
    val end = box.size
    if (pos >= end || (box[pos].toInt() and 0xFF) != 0x03) return EsdsInfo(null)
    var hdr = readDescriptorHeader(box, pos, end) ?: return EsdsInfo(null)
    pos = hdr.first
    val esEnd = minOf(end, pos + hdr.second)
    if (pos + 3 > esEnd) return EsdsInfo(null)
    val flags = box[pos + 2].toInt() and 0xFF
    pos += 3
    if (flags and 0x80 != 0) pos += 2
    if (flags and 0x40 != 0) {
        if (pos >= esEnd) return EsdsInfo(null)
        val urlLen = box[pos].toInt() and 0xFF
        pos += 1 + urlLen
    }
    if (flags and 0x20 != 0) pos += 2
    while (pos < esEnd) {
        val tag = box[pos].toInt() and 0xFF
        val dh = readDescriptorHeader(box, pos, esEnd) ?: break
        val bodyStart = dh.first
        val dEnd = minOf(esEnd, bodyStart + dh.second)
        if (tag == 0x04) {
            if (bodyStart + 13 > dEnd) return EsdsInfo(null)
            val oti = box[bodyStart].toInt() and 0xFF
            var p = bodyStart + 13
            var asc: ByteArray? = null
            while (p < dEnd) {
                val t2 = box[p].toInt() and 0xFF
                val dh2 = readDescriptorHeader(box, p, dEnd) ?: break
                val b2 = dh2.first
                val e2 = minOf(dEnd, b2 + dh2.second)
                if (t2 == 0x05) {
                    asc = box.copyOfRange(b2, e2)
                }
                p = e2
            }
            return EsdsInfo(DecConfigInfo(oti, asc))
        }
        pos = dEnd
    }
    return EsdsInfo(null)
}

internal fun buildFMP4SegmentIndex(video: Fmp4TrackPlan, audio: Fmp4TrackPlan?, targetDurNanos: Long): List<FMP4SegmentInfo> {
    if (video.samples.isEmpty()) return emptyList()
    val keyframes = ArrayList<Int>()
    for (i in video.samples.indices) if (video.samples[i].isSync) keyframes.add(i)
    if (keyframes.isEmpty()) return emptyList()
    var targetTicks = (targetDurNanos.toDouble() / 1_000_000_000.0 * video.timescale.toDouble()).toULong()
    if (targetTicks == 0uL) targetTicks = video.timescale.toULong()
    class VSpan(val startIdx: Int, val endIdx: Int)
    val vSpans = ArrayList<VSpan>()
    var curStart = keyframes[0]
    for (k in 1 until keyframes.size) {
        val nextIdx = keyframes[k]
        if (nonNegativeTicks(video.samples[nextIdx].pts) - nonNegativeTicks(video.samples[curStart].pts) >= targetTicks) {
            vSpans.add(VSpan(curStart, nextIdx))
            curStart = nextIdx
        }
    }
    vSpans.add(VSpan(curStart, video.samples.size))
    val segments = ArrayList<FMP4SegmentInfo>(vSpans.size)
    var audioCursor = 0
    for (i in vSpans.indices) {
        val vs = vSpans[i]
        val vStartPTS = nonNegativeTicks(video.samples[vs.startIdx].pts)
        var vEndPTS = if (vs.endIdx < video.samples.size) nonNegativeTicks(video.samples[vs.endIdx].pts) else video.presDur
        if (vEndPTS < vStartPTS) vEndPTS = vStartPTS
        val aStart = audioCursor
        var aEnd = audioCursor
        if (audio != null && audio.samples.isNotEmpty()) {
            if (i == vSpans.size - 1) {
                aEnd = audio.samples.size
            } else {
                // sort.Search: first idx where compareTrackTime >= 0
                var lo = 0
                var hi = audio.samples.size
                while (lo < hi) {
                    val mid = (lo + hi) ushr 1
                    val cmp = compareTrackTime(nonNegativeTicks(audio.samples[mid].pts), audio.timescale, vEndPTS, video.timescale)
                    if (cmp >= 0) hi = mid else lo = mid + 1
                }
                aEnd = lo
                if (aEnd < aStart) aEnd = aStart
            }
            audioCursor = aEnd
        }
        segments.add(
            FMP4SegmentInfo(
                index = i,
                startNanos = ticksToDurationNanos(vStartPTS, video.timescale),
                durationNanos = ticksToDurationNanos(vEndPTS - vStartPTS, video.timescale),
                videoSampleStart = vs.startIdx,
                videoSampleCount = vs.endIdx - vs.startIdx,
                audioSampleStart = aStart,
                audioSampleCount = aEnd - aStart,
            )
        )
    }
    return segments
}

private fun nonNegativeTicks(v: Long): ULong = if (v <= 0) 0uL else v.toULong()

internal fun compareTrackTime(t1: ULong, scale1: UInt, t2: ULong, scale2: UInt): Int {
    val lhs = amBigIntFromString(t1.toString()) * amBigIntFromString(scale2.toString())
    val rhs = amBigIntFromString(t2.toString()) * amBigIntFromString(scale1.toString())
    return lhs.compareTo(rhs)
}

internal fun rescaleUint64(value: ULong, fromScale: UInt, toScale: UInt): ULong {
    if (fromScale == 0u || toScale == 0u || fromScale == toScale) return value
    val num = amBigIntFromString(value.toString()) * amBigIntFromString(toScale.toString())
    val den = amBigIntFromString(fromScale.toString())
    return num.divide(den).toString().toULong()
}

internal fun ticksToDurationNanos(ticks: ULong, timescale: UInt): Long {
    if (timescale == 0u) return 0L
    val num = amBigIntFromString(ticks.toString()) * amBigIntOf(1_000_000_000L)
    val den = amBigIntFromString(timescale.toString())
    return num.divide(den).toString().toLong()
}

internal class ByteSpan(val start: Long, val end: Long)
internal class FetchedSpan(val start: Long, val end: Long, val data: ByteArray)

private fun fetchSamplesBounded(
    src: RangeSource, fileSize: Long, maxSegmentBytes: Long, lists: List<List<Fmp4TrackSample>>,
): List<FetchedSpan> {
    val rawSpans = ArrayList<ByteSpan>()
    var payloadBytes = 0L
    for (list in lists) {
        for (sp in list) {
            if (sp.size == 0L) continue
            if (sp.size > maxSegmentBytes - payloadBytes) {
                throw ClassicException("classic: fmp4 segment payload exceeds limit $maxSegmentBytes bytes")
            }
            payloadBytes += sp.size
            rawSpans.add(ByteSpan(sp.offset, sp.offset + sp.size))
        }
    }
    if (rawSpans.isEmpty()) return emptyList()
    rawSpans.sortWith(compareBy<ByteSpan> { it.start }.thenBy { it.end })
    val merged = ArrayList<ByteSpan>()
    var cur = rawSpans[0]
    for (i in 1 until rawSpans.size) {
        val sp = rawSpans[i]
        if (sp.start <= cur.end + FMP4_COALESCE_GAP_BYTES) {
            if (sp.end > cur.end) cur = ByteSpan(cur.start, sp.end)
            continue
        }
        merged.add(cur)
        cur = sp
    }
    merged.add(cur)
    var totalFetch = 0L
    for (m in merged) {
        val spanLen = m.end - m.start
        if (spanLen > maxSegmentBytes - totalFetch) {
            throw ClassicException("classic: fmp4 segment Range fetch (${totalFetch + spanLen} bytes) exceeds limit $maxSegmentBytes bytes")
        }
        totalFetch += spanLen
    }
    val out = ArrayList<FetchedSpan>()
    for (m in merged) {
        val data = readRangeExact(src, fileSize, m.start, m.end - m.start)
        out.add(FetchedSpan(m.start, m.end, data))
    }
    return out
}

private fun sliceFromFetchedSpans(spans: List<FetchedSpan>, offset: Long, size: Long): ByteArray {
    if (size == 0L) return ByteArray(0)
    val end = offset + size
    var lo = 0
    var hi = spans.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (spans[mid].end > offset) hi = mid else lo = mid + 1
    }
    if (lo >= spans.size || spans[lo].start > offset || spans[lo].end < end) {
        throw ClassicException("classic: sample [$offset,+$size) not covered by fetched spans")
    }
    val rel = (offset - spans[lo].start).toInt()
    return spans[lo].data.copyOfRange(rel, rel + size.toInt())
}

private fun encodeFragmentFromSpans(
    spans: List<FetchedSpan>, samples: List<Fmp4TrackSample>, sc: StreamSampleCipher?, isVideo: Boolean, seqNumberIn: UInt,
): ByteArray {
    val seqNumber = if (seqNumberIn == 0u) 1u else seqNumberIn
    // Decrypt all sample payloads into one mdat buffer; empty samples contribute zero bytes.
    val mdatPayload = AmByteArrayOutputStream()
    val payloadSizes = IntArray(samples.size)
    for (i in samples.indices) {
        val sp = samples[i]
        val data = sliceFromFetchedSpans(spans, sp.offset, sp.size)
        if (sc != null) decryptStreamSampleInPlace(data, sc)
        payloadSizes[i] = data.size
        mdatPayload.write(data)
    }
    val baseDecodeTime = if (samples.isNotEmpty()) samples[0].decodeTime else 0uL
    val tfdtVersion = if (baseDecodeTime >= 4294967296uL) 1 else 0
    val tfdtBoxSize = 8 + 4 + 4 + 4 * tfdtVersion
    val trunBodySize = 4 + 4 + 4 + samples.size * 20
    val trunSize = 8 + trunBodySize
    val tfhdSize = 16
    val tfhdBox = Mp4BoxWriter.box("tfhd", ByteArray(8).also { p -> p.putBe32(0, 0x00020000u); p.putBe32(4, 1u) })
    val tfdtBody = ByteArray(4 + 4 + 4 * tfdtVersion)
    tfdtBody.putBe32(0, (tfdtVersion shl 24).toUInt())
    if (tfdtVersion == 0) tfdtBody.putBe32(4, baseDecodeTime.toUInt()) else tfdtBody.putBe64(4, baseDecodeTime)
    val tfdtBox = Mp4BoxWriter.box("tfdt", tfdtBody)
    val mfhdBox = Mp4BoxWriter.box("mfhd", ByteArray(8).also { p -> p.putBe32(0, 0u); p.putBe32(4, seqNumber) })
    val trafSize = 8 + tfhdSize + tfdtBoxSize + trunSize
    val moofSize = 8 + 16 + trafSize
    val dataOffset = moofSize + 8
    val trunBody = ByteArray(12 + samples.size * 20)
    trunBody.putBe32(0, (1 shl 24) or 0x0f01)
    trunBody.putBe32(4, samples.size.toUInt())
    trunBody.putBe32(8, dataOffset.toUInt())
    var off = 12
    for (i in samples.indices) {
        val sp = samples[i]
        val flags: UInt = if (isVideo && !sp.isSync) 0x00010000u else 0x02000000u
        trunBody.putBe32(off, sp.dur)
        trunBody.putBe32(off + 4, payloadSizes[i].toUInt())
        trunBody.putBe32(off + 8, flags)
        trunBody.putBe32(off + 12, sp.cto)
        off += 20
    }
    val trunBox = Mp4BoxWriter.box("trun", trunBody)
    val trafBox = Mp4BoxWriter.box("traf", listOf(tfhdBox, tfdtBox, trunBox))
    val moofBox = Mp4BoxWriter.box("moof", listOf(mfhdBox, trafBox))
    val mdatBytes = mdatPayload.toByteArray()
    val mdatHeader = Mp4BoxWriter.header("mdat", 8 + mdatBytes.size)
    val out = ByteArray(moofBox.size + mdatHeader.size + mdatBytes.size)
    moofBox.copyInto(out, 0)
    mdatHeader.copyInto(out, moofBox.size)
    mdatBytes.copyInto(out, moofBox.size + mdatHeader.size)
    return out
}

internal object Mp4BoxWriter {
    fun header(type: String, totalSize: Int): ByteArray {
        val h = ByteArray(8)
        h.putBe32(0, totalSize)
        for (i in 0 until 4) h[4 + i] = type[i].code.toByte()
        return h
    }

    fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        header(type, out.size).copyInto(out, 0)
        payload.copyInto(out, 8)
        return out
    }

    fun box(type: String, children: List<ByteArray>): ByteArray {
        var size = 8
        for (c in children) size += c.size
        val out = ByteArray(size)
        header(type, size).copyInto(out, 0)
        var off = 8
        for (c in children) { c.copyInto(out, off); off += c.size }
        return out
    }
}

private fun ByteArray.putBe16(off: Int, v: Int) {
    this[off] = ((v ushr 8) and 0xFF).toByte()
    this[off + 1] = (v and 0xFF).toByte()
}

/** On-demand keyframe-aligned fMP4 segmenter over a Classic encrypted/cleartext container. */
class FMP4Segmenter internal constructor(
    private val src: RangeSource,
    private val fileSize: Long,
    private val maxSegmentBytes: Long,
    private val durationNanos: Long,
    private val widthPx: Int,
    private val heightPx: Int,
    private val video: Fmp4TrackPlan,
    private val audio: Fmp4TrackPlan?,
    private val segments: List<FMP4SegmentInfo>,
) {
    fun durationNanos(): Long = durationNanos
    val duration: Long get() = durationNanos
    fun width(): Int = widthPx
    fun height(): Int = heightPx
    fun hasAudio(): Boolean = audio != null && audio.samples.isNotEmpty()
    fun videoMIMEType(): String = video.mimeType
    fun audioMIMEType(): String = audio?.mimeType ?: ""
    fun videoInit(): ByteArray = video.initBytes.copyOf()
    fun audioInit(): ByteArray? = audio?.initBytes?.copyOf()
    fun segmentCount(): Int = segments.size
    fun segmentInfo(index: Int): FMP4SegmentInfo? = if (index < 0 || index >= segments.size) null else segments[index]
    fun segmentIndexForTimeNanos(d: Long): Int {
        if (segments.isEmpty() || d <= 0L) return 0
        var lo = 0
        var hi = segments.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (segments[mid].startNanos > d) hi = mid else lo = mid + 1
        }
        var idx = lo - 1
        if (idx < 0) return 0
        if (idx >= segments.size) return segments.size - 1
        return idx
    }
    fun segmentIndexForTimeMs(ms: Long): Int = segmentIndexForTimeNanos(ms * 1_000_000L)

    fun readVideoSegment(index: Int, seqNumber: Int): ByteArray {
        val info = segmentInfo(index)
            ?: throw ClassicException("classic: fmp4 segment index $index out of range [0, ${segments.size})")
        val samples = video.samples.subList(info.videoSampleStart, info.videoSampleStart + info.videoSampleCount)
        val spans = fetchSamplesBounded(src, fileSize, maxSegmentBytes, listOf(samples))
        return encodeFragmentFromSpans(spans, samples, video.cipher, true, seqNumber.toUInt())
    }

    fun readAudioSegment(index: Int, seqNumber: Int): ByteArray? {
        val info = segmentInfo(index)
            ?: throw ClassicException("classic: fmp4 segment index $index out of range [0, ${segments.size})")
        if (audio == null || info.audioSampleCount == 0) return null
        val samples = audio.samples.subList(info.audioSampleStart, info.audioSampleStart + info.audioSampleCount)
        val spans = fetchSamplesBounded(src, fileSize, maxSegmentBytes, listOf(samples))
        return encodeFragmentFromSpans(spans, samples, audio.cipher, false, seqNumber.toUInt())
    }

    fun readSegmentPair(index: Int, seqNumber: Int): Pair<ByteArray, ByteArray?> {
        val info = segmentInfo(index)
            ?: throw ClassicException("classic: fmp4 segment index $index out of range [0, ${segments.size})")
        val vSamples = video.samples.subList(info.videoSampleStart, info.videoSampleStart + info.videoSampleCount)
        val aSamples: List<Fmp4TrackSample> = if (audio != null && info.audioSampleCount > 0) {
            audio.samples.subList(info.audioSampleStart, info.audioSampleStart + info.audioSampleCount)
        } else emptyList()
        val spans = fetchSamplesBounded(src, fileSize, maxSegmentBytes, listOf(vSamples, aSamples))
        val videoFrag = encodeFragmentFromSpans(spans, vSamples, video.cipher, true, seqNumber.toUInt())
        val audioFrag = if (aSamples.isNotEmpty()) encodeFragmentFromSpans(spans, aSamples, audio!!.cipher, false, seqNumber.toUInt()) else null
        return videoFrag to audioFrag
    }
}

private fun buildTrackCipher(
    moovBuf: ByteArray, tr: ClassicTrack, trackName: String, keysByTrack: Map<String, TrackKey>, decryptedStarts: MutableSet<Int>,
): StreamSampleCipher? {
    val enc = classifyClassicTrackProtection(moovBuf, tr)
    if (!enc) return null
    val tk = keysByTrack[trackName] ?: throw ClassicException("classic: missing decryption key for encrypted $trackName track")
    if (tk.key.size != 16 && tk.key.size != 24 && tk.key.size != 32) {
        throw ClassicException("classic: $trackName key: invalid AES key size ${tk.key.size}")
    }
    if (tk.iv.size != 16) throw ClassicException("classic: $trackName IV must be 16 bytes, got ${tk.iv.size}")
    decryptedStarts.add(tr.trakStart)
    return StreamSampleCipher(trackName, trackName == "video", tk.key.copyOf(), tk.iv.copyOf())
}

internal fun normalizeOuterMoovHeader(moov: ByteArray): ByteArray {
    if (moov.size < 8 || amLatin1String(moov, 4, 4) != "moov") {
        throw ClassicException("classic: invalid moov box header")
    }
    val sz = moov.be32(0)
    if (sz != 0u && sz != 1u && sz.toLong() == moov.size.toLong()) return moov
    var hdrLen = 8
    if (sz == 1u) {
        if (moov.size < 16) throw ClassicException("classic: truncated 64-bit moov header")
        hdrLen = 16
    }
    val payload = moov.copyOfRange(hdrLen, moov.size)
    val total = 8uL + payload.size.toULong()
    if (total > 0xFFFFFFFFuL) throw ClassicException("classic: moov size $total exceeds 32-bit header limit")
    val out = ByteArray(8 + payload.size)
    out.putBe32(0, total.toUInt())
    for (i in 0 until 4) out[4 + i] = "moov"[i].code.toByte()
    payload.copyInto(out, 8)
    return out
}

private fun validateSampleSpans(spans: List<SampleSpan>, fileSize: Long) {
    for ((i, sp) in spans.withIndex()) {
        if (sp.offset < 0 || sp.size < 0 || sp.offset > fileSize || sp.size > fileSize - sp.offset) {
            throw ClassicException("sample $i [${sp.offset},+${sp.size}) out of container bounds (size=$fileSize)")
        }
    }
}

/** Probes ftyp/moov from src, prepares Classic keys, builds standalone fMP4 init segments and a PTS-aligned segment index. */
fun openFMP4Segmenter(
    src: RangeSource, fileSize: Long, keysByTrack: Map<String, TrackKey>, opts: FMP4Options = FMP4Options(),
): FMP4Segmenter {
    val layout = locateClassicHeaders(src, fileSize, opts.initialProbeBytes, opts.maxMoovBytes)
    val tracks = listClassicTracks(layout.moovBytes)
    var videoRaw: ClassicTrack? = null
    var audioRaw: ClassicTrack? = null
    for (tr in tracks) {
        when (tr.handler) {
            "vide" -> if (videoRaw == null) videoRaw = tr
            "soun" -> if (audioRaw == null) audioRaw = tr
        }
    }
    if (videoRaw == null) throw ClassicException("classic: fmp4 segmenter requires a video track")
    val decryptedStarts = HashSet<Int>()
    val videoCipher = buildTrackCipher(layout.moovBytes, videoRaw, "video", keysByTrack, decryptedStarts)
    val audioCipher = if (audioRaw != null) buildTrackCipher(layout.moovBytes, audioRaw, "audio", keysByTrack, decryptedStarts) else null

    val moovPatched = layout.moovBytes.copyOf()
    if (decryptedStarts.isNotEmpty()) patchClassicCodecBoxes(moovPatched, null, decryptedStarts)
    val moovForDecode = normalizeOuterMoovHeader(moovPatched)
    val (mvhdParsed, parsedTraks) = try {
        parseMp4Moov(moovForDecode)
    } catch (e: ClassicException) {
        throw ClassicException("classic: decode patched moov: ${e.message}")
    }
    var videoTrak: ParsedTrak? = null
    var audioTrak: ParsedTrak? = null
    for (tr in parsedTraks) {
        when (tr.handler) {
            "vide" -> if (videoTrak == null) videoTrak = tr
            "soun" -> if (audioTrak == null) audioTrak = tr
        }
    }
    if (videoTrak == null) throw ClassicException("classic: decoded moov missing video track")

    // Attach raw bytes for sample-entry children so init generation can copy them verbatim.
    attachChildBytes(moovForDecode, parsedTraks)

    val videoSpans = try {
        extractTrackSamplesBounded(moovPatched, videoRaw.stbl, fileSize.toULong())
    } catch (e: ClassicException) {
        throw ClassicException("classic: video sample table: ${e.message}")
    }
    try { validateSampleSpans(videoSpans, fileSize) } catch (e: ClassicException) {
        throw ClassicException("classic: video sample bounds: ${e.message}")
    }
    val (videoPlan, width, height) = try {
        buildFMP4TrackPlan(videoTrak, videoSpans, videoCipher, true, mvhdParsed.timescale)
    } catch (e: ClassicException) {
        throw ClassicException("classic: build video fmp4 plan: ${e.message}")
    }

    var audioPlan: Fmp4TrackPlan? = null
    if (audioTrak != null && audioRaw != null) {
        val audioSpans = try {
            extractTrackSamplesBounded(moovPatched, audioRaw.stbl, fileSize.toULong())
        } catch (e: ClassicException) {
            throw ClassicException("classic: audio sample table: ${e.message}")
        }
        if (audioSpans.isNotEmpty()) {
            try { validateSampleSpans(audioSpans, fileSize) } catch (e: ClassicException) {
                throw ClassicException("classic: audio sample bounds: ${e.message}")
            }
            val built = try {
                buildFMP4TrackPlan(audioTrak, audioSpans, audioCipher, false, mvhdParsed.timescale)
            } catch (e: ClassicException) {
                throw ClassicException("classic: build audio fmp4 plan: ${e.message}")
            }
            audioPlan = built.first
        }
    }

    val targetDur = if (opts.targetSegmentDurNanos <= 0L) DEFAULT_FMP4_TARGET_SEGMENT_NANOS else opts.targetSegmentDurNanos
    val maxSegBytes = if (opts.maxSegmentBytes <= 0L) DEFAULT_FMP4_MAX_SEGMENT_BYTES else opts.maxSegmentBytes
    val segments = buildFMP4SegmentIndex(videoPlan, audioPlan, targetDur)
    if (segments.isEmpty()) throw ClassicException("classic: video track contains no samples")
    var dur = ticksToDurationNanos(videoPlan.presDur, videoPlan.timescale)
    if (audioPlan != null) {
        val ad = ticksToDurationNanos(audioPlan.presDur, audioPlan.timescale)
        if (ad > dur) dur = ad
    }
    return FMP4Segmenter(src, fileSize, maxSegBytes, dur, width, height, videoPlan, audioPlan, segments)
}

private fun attachChildBytes(moov: ByteArray, traks: List<ParsedTrak>) {
    // ParsedSampleEntry has no stored raw moov reference in its public shape; we retain bytes here.
    for (tr in traks) {
        for (e in tr.entries) {
            val bytes = HashMap<RawBox, ByteArray>()
            for (c in e.children) bytes[c] = moov.copyOfRange(c.start, c.end)
            RawBoxBytes.attach(e, bytes)
            // Stash full raw entry bytes in a child-less helper map keyed via a synthetic RawBox entry.
            RawBoxBytes.attachRawEntry(e, moov.copyOfRange(e.source.start, e.source.end))
        }
    }
}
